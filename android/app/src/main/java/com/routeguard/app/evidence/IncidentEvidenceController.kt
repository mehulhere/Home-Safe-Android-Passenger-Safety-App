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
import com.routeguard.app.network.RouteGuardApi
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
    private val api: RouteGuardApi,
    private val onCameraForegroundRequired: () -> Unit,
) {
    private var activeTripId: String? = null
    private var latestFix: LocationFix? = null
    private var emergencyMode = false
    private var cameraProvider: ProcessCameraProvider? = null
    private val analysisExecutor = Executors.newSingleThreadExecutor()
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
    private var detector: PersonDetector? = null
    private val cipher = EvidenceCipher()
    private val capturePolicy = EvidenceCapturePolicy()

    fun updateLocation(fix: LocationFix) {
        latestFix = fix
    }

    fun start(tripId: String) {
        if (activeTripId != null) return
        activeTripId = tripId
        onCameraForegroundRequired()
        bindCamera()
    }

    fun setEmergencyMode(enabled: Boolean) {
        emergencyMode = enabled
    }

    fun stop() {
        activeTripId = null
        cameraProvider?.unbindAll()
        detector?.close()
        detector = null
        analysisExecutor.shutdown()
    }

    private fun bindCamera() {
        val owner = context as? LifecycleOwner ?: return
        val future = ProcessCameraProvider.getInstance(context)
        future.addListener({
            val provider = future.get()
            cameraProvider = provider
            val analysis = ImageAnalysis.Builder()
                .setTargetResolution(Size(640, 480))
                .setBackpressureStrategy(ImageAnalysis.STRATEGY_KEEP_ONLY_LATEST)
                .build()
            analysis.setAnalyzer(analysisExecutor, ::analyze)
            provider.unbindAll()
            provider.bindToLifecycle(owner, CameraSelector.DEFAULT_BACK_CAMERA, analysis)
        }, ContextCompat.getMainExecutor(context))
    }

    private fun analyze(image: ImageProxy) {
        val now = android.os.SystemClock.elapsedRealtime()
        if (!capturePolicy.shouldAnalyze(now, emergencyMode)) {
            image.close()
            return
        }
        try {
            val bitmap = image.toBitmap().rotate(image.imageInfo.rotationDegrees)
            val personDetector = detector ?: PersonDetector(context).also { detector = it }
            val confidence = personDetector.highestPersonConfidence(bitmap) ?: return
            queueEvidence(bitmap, confidence.toDouble())
        } finally {
            image.close()
        }
    }

    private fun queueEvidence(bitmap: Bitmap, confidence: Double) {
        val tripId = activeTripId ?: return
        val fix = latestFix ?: return
        scope.launch {
            val bytes = ByteArrayOutputStream().use { stream ->
                bitmap.compress(Bitmap.CompressFormat.JPEG, 72, stream)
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
                    capturedAtEpochMillis = System.currentTimeMillis(),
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
        }
    }

    private fun Bitmap.rotate(degrees: Int): Bitmap {
        if (degrees == 0) return this
        return Bitmap.createBitmap(this, 0, 0, width, height, Matrix().apply { postRotate(degrees.toFloat()) }, true)
    }
}
