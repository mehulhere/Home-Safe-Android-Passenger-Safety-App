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
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.routeguard.app.core.LocationFix
import com.routeguard.app.data.EvidenceEntity
import com.routeguard.app.data.RouteGuardDao
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.ByteArrayOutputStream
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
    private var latestFix: LocationFix? = null
    @Volatile
    private var emergencyMode = false
    private var stopped = false
    private var cameraProvider: ProcessCameraProvider? = null
    private var imageAnalysis: ImageAnalysis? = null
    private val mainExecutor = ContextCompat.getMainExecutor(context)
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val captureJobs = SupervisorJob()
    private val scope = CoroutineScope(captureJobs + Dispatchers.IO)
    private var detector: PersonDetector? = null
    private val cipher = EvidenceCipher()
    private val capturePolicy = EvidenceCapturePolicy()

    fun updateLocation(fix: LocationFix) {
        latestFix = fix
    }

    fun start(tripId: String) {
        if (stopped || activeTripId != null) return
        activeTripId = tripId
        try {
            onCameraForegroundRequired()
            bindCamera()
        } catch (error: RuntimeException) {
            stop()
            onFailure(error)
        }
    }

    fun setEmergencyMode(enabled: Boolean) {
        emergencyMode = enabled
    }

    fun stop() {
        if (stopped) return
        stopped = true
        activeTripId = null
        imageAnalysis?.let { analysis ->
            analysis.clearAnalyzer()
            cameraProvider?.unbind(analysis)
        }
        analysisExecutor.execute {
            detector?.close()
            detector = null
        }
        analysisExecutor.shutdown()
        captureJobs.complete()
    }

    private fun bindCamera() {
        val owner = context as LifecycleOwner
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            if (!stopped) {
                try {
                    val provider = future.get()
                    cameraProvider = provider
                    val analysis = ImageAnalysis.Builder()
                        .setTargetResolution(Size(640, 480))
                        .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                        .build()
                    imageAnalysis = analysis
                    analysis.setAnalyzer(analysisExecutor, ::analyze)
                    provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
                } catch (error: Exception) {
                    stop()
                    onFailure(error)
                }
            }
        }, mainExecutor)
    }

    private fun analyze(image: ImageProxy) {
        try {
            val now = android.os.SystemClock.elapsedRealtime()
            if (activeTripId == null || !capturePolicy.shouldAnalyze(now, emergencyMode)) return
            val bitmap = image.toBitmap().rotate(image.imageInfo.rotationDegrees)
            val personDetector = detector ?: PersonDetector(context).also { detector = it }
            val confidence = personDetector.highestPersonConfidence(bitmap) ?: return
            queueEvidence(bitmap, confidence.toDouble())
        } catch (error: RuntimeException) {
            failCapture(error)
        } finally {
            image.close()
        }
    }

    private fun queueEvidence(bitmap: Bitmap, confidence: Double) {
        val tripId = activeTripId ?: return
        val fix = latestFix ?: return
        val capturedAt = System.currentTimeMillis()
        scope.launch {
            try {
                val bytes = ByteArrayOutputStream().use { stream ->
                    check(bitmap.compress(Bitmap.CompressFormat.JPEG, 72, stream)) { "Evidence JPEG encoding failed" }
                    stream.toByteArray()
                }
                val id = UUID.randomUUID().toString()
                val file = File(context.filesDir, "evidence/$tripId/$id.rge")
                cipher.encrypt(bytes, file)
                dao.saveEvidence(
                    EvidenceEntity(
                        id = id,
                        tripId = tripId,
                        encryptedFilePath = file.absolutePath,
                        capturedAtEpochMillis = capturedAt,
                        latitude = fix.point.latitude,
                        longitude = fix.point.longitude,
                        personConfidence = confidence,
                        byteSize = bytes.size,
                        uploadState = "pending",
                        serverEvidenceId = null,
                        lastError = null,
                    ),
                )
                val request = OneTimeWorkRequestBuilder<EvidenceUploadWorker>()
                    .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                    .setInputData(Data.Builder().putString(EvidenceUploadWorker.EvidenceIdKey, id).build())
                    .build()
                WorkManager.getInstance(context).enqueueUniqueWork(
                    "evidence-$id",
                    ExistingWorkPolicy.KEEP,
                    request,
                )
            } catch (error: CancellationException) {
                throw error
            } catch (error: Exception) {
                failCapture(error)
            }
        }
    }

    private fun failCapture(error: Exception) {
        mainExecutor.execute {
            if (!stopped) {
                stop()
                onFailure(error)
            }
        }
    }

    private fun Bitmap.rotate(degrees: Int): Bitmap {
        if (degrees == 0) return this
        return Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
    }
}
