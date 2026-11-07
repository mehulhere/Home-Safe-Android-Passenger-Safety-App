package com.routeguard.app.evidence

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.network.EvidencePresignRequest
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody
import java.io.File
import java.time.Instant

class EvidenceUploadWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val evidenceId = inputData.getString(EvidenceIdKey) ?: return Result.failure()
        val container = (applicationContext as RouteGuardApplication).container
        val dao = container.database.dao()
        val evidence = dao.getEvidence(evidenceId) ?: return Result.success()
        val trip = dao.getTrip(evidence.tripId) ?: return Result.failure()
        val serverTripId = trip.serverTripId ?: return Result.retry()
        return runCatching {
            dao.updateEvidence(evidence.copy(uploadState = "uploading", lastError = null))
            val plainBytes = EvidenceCipher().decrypt(File(evidence.encryptedFilePath))
            val presign = container.api.presignEvidence(
                serverTripId,
                EvidencePresignRequest(
                    clientEvidenceId = evidence.id,
                    capturedAt = Instant.ofEpochMilli(evidence.capturedAtEpochMillis).toString(),
                    contentType = "image/jpeg",
                    byteSize = plainBytes.size,
                    personConfidence = evidence.personConfidence,
                    latitude = evidence.latitude,
                    longitude = evidence.longitude,
                ),
            )
            val response = container.api.uploadEvidence(
                presign.uploadUrl,
                "image/jpeg",
                plainBytes.toRequestBody("image/jpeg".toMediaType()),
            )
            check(response.isSuccessful) { "Evidence upload failed with HTTP ${response.code()}" }
            dao.updateEvidence(
                evidence.copy(
                    uploadState = "uploaded",
                    serverEvidenceId = presign.evidenceId,
                    lastError = null,
                ),
            )
            Result.success()
        }.getOrElse { error ->
            dao.updateEvidence(evidence.copy(uploadState = "failed", lastError = error.message))
            if (runAttemptCount >= 8) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val EvidenceIdKey = "evidence_id"
    }
}

