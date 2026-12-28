package com.routeguard.app.evidence

import android.content.Context
import android.graphics.Bitmap
import android.graphics.Matrix
import android.util.Size
import androidx.camera.core.CameraSelector
import androidx.camera.core.ImageAnalysis
import androidx.camera.core.ImageProxy
import androidx.camera.lifecycle.ProcessCameraProvider
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleOwner
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.data.EvidenceEntity
import com.routeguard.app.data.RouteGuardDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.withContext
import kotlinx.coroutines.launch
import java.io.File
import java.util.UUID
import java.util.concurrent.Executors

class IncidentEvidenceController(
    private val context: Context,
    private val dao: RouteGuardDao,
    private val onCameraForegroundRequired: () -> Unit,
    private val onFailure: (Exception) -> Unit,
) {
    @Volatile
    private var activeTripId: String? = null
    @Volatile
    private var latestPoint: GeoPoint? = null
    @Volatile
    private var emergencyMode = false
    private var stopped = false
    @Volatile
    private var captureGeneration = 0
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageAnalysis: ImageAnalysis? = null
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val captureJobs = SupervisorJob()
    private val scope = CoroutineScope(captureJobs + Dispatchers.IO)
    private var detector: PersonDetector? = null
    private val cipher = EvidenceCipher()
    private val capturePolicy = EvidenceCapturePolicy()

    fun updateLocation(point: GeoPoint) {
        latestPoint = point
    }

    fun start(tripId: String) {
        if (stopped || activeTripId != null) return
        val generation = ++captureGeneration
        activeTripId = tripId
        try {
            onCameraForegroundRequired()
            bindCamera(generation)
        } catch (error: RuntimeException) {
            resetCapture(generation, error)
        }
    }

    fun setEmergencyMode(enabled: Boolean) {
        emergencyMode = enabled
    }

    fun stop() {
        if (stopped) return
        stopped = true
        releaseCapture()
        analysisExecutor.shutdown()
        captureJobs.complete()
    }

    private fun releaseCapture() {
        activeTripId = null
        imageAnalysis?.let { analysis ->
            analysis.clearAnalyzer()
            cameraProvider?.unbind(analysis)
        }
        imageAnalysis = null
        cameraProvider = null
        analysisExecutor.execute {
            detector?.close()
            detector = null
        }
    }

    private fun bindCamera(generation: Int) {
        val owner = context as LifecycleOwner
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (!stopped && generation == captureGeneration) {
                try {
                    val provider = future.get()
                    cameraProvider = provider
                    val analysis = ImageAnalysis.Builder()
                        .setTargetResolution(Size(640, 480))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    imageAnalysis = analysis
                    analysis.setAnalyzer(analysisExecutor) { image -> analyze(image, generation) }
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                } catch (error: Exception) {
                    resetCapture(generation, error)
                }
            }
        }, mainExecutor)
    }

    private fun analyze(image: ImageProxy, generation: Int) {
        try {
            val now = android.os.SystemClock.elapsedRealtime()
            if (generation != captureGeneration || activeTripId == null || !capturePolicy.shouldAnalyze(now, emergencyMode)) return
            val capturedAt = System.currentTimeMillis()
            val point = latestPoint
            val bitmap = image.toBitmap().rotate(image.imageInfo.rotationDegrees)
            val personDetector = detector ?: PersonDetector(context).also { detector = it }
            val photo = personDetector.capture(bitmap) ?: return
            if (point != null && generation == captureGeneration) queueEvidence(photo, generation, capturedAt, point)
        } catch (error: RuntimeException) {
            mainExecutor.execute { resetCapture(generation, error) }
        } finally {
            image.close()
        }
    }

    private fun queueEvidence(photo: PersonPhoto, generation: Int, capturedAt: Long, point: GeoPoint) {
        val tripId = activeTripId ?: return
        scope.launch {
            try {
                val id = UUID.randomUUID().toString()
                val file = File(context.filesDir, "evidence/$tripId/$id.rge")
                cipher.encrypt(photo.bytes, file)
                dao.saveEvidenceFileMetadata(
                    EvidenceEntity(
                        id = id,
                        tripId = tripId,
                        encryptedFilePath = file.absolutePath,
                        capturedAtEpochMillis = capturedAt,
                        latitude = point.latitude,
                        longitude = point.longitude,
                        personConfidence = photo.confidence,
                        byteSize = photo.bytes.size,
                        uploadState = "pending",
                        serverEvidenceId = null,
                        lastError = null,
                    ),
                )
                EvidenceUploadWorker.enqueue(context, id)
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                mainExecutor.execute { resetCapture(generation, error) }
            }
        }
    }

    private fun resetCapture(generation: Int, error: Exception) {
        if (stopped || generation != captureGeneration) return
        captureGeneration++
        releaseCapture()
        onFailure(error)
    }

    private fun Bitmap.rotate(degrees: Int): Bitmap {
        if (degrees == 0) return this
        return Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
    }
}

internal suspend fun RouteGuardDao.saveEvidenceFileMetadata(row: EvidenceEntity) {
    try {
        saveEvidence(row)
    } catch (failure: Exception) {
        // A cancelled caller can observe failure after Room committed. Keep the file if uncertain.
        withContext(NonCancellable) {
            try {
                if (getEvidence(row.id) == null) File(row.encryptedFilePath).delete()
            } catch (cleanup: Exception) {
                failure.addSuppressed(cleanup)
            }
        }
        throw failure
    }
}
