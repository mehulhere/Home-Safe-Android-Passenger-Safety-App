package com.routeguard.app.evidence

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.network.EvidencePresignRequest
import com.routeguard.app.network.enqueueNetworkWork
import java.io.File
import java.time.Instant
import kotlinx.coroutines.CancellationException
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.RequestBody.Companion.toRequestBody

class EvidenceUploadWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val evidenceId = inputData.getString(EvidenceIdKey) ?: return Result.failure()
        val container = (applicationContext as RouteGuardApplication).container
        val dao = container.database.dao()
        val evidence = dao.getEvidence(evidenceId) ?: return Result.success()
        if (dao.setEvidenceStatus(evidenceId, "uploading") == 0) return Result.success()
        return try {
            val serverTripId = checkNotNull(dao.getTrip(evidence.tripId)?.serverTripId)
            val plainBytes = EvidenceCipher().decrypt(File(evidence.encryptedFilePath))
            check(plainBytes.size == evidence.byteSize)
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
            dao.setEvidenceStatus(evidenceId, "uploaded", presign.evidenceId)
            Result.success()
        } catch (cancelled: CancellationException) {
            // WorkManager can interrupt a PUT when connectivity changes. Keep it recoverable.
            throw cancelled
        } catch (error: Exception) {
            val exhausted = runAttemptCount >= 8
            // HTTP exception messages may contain the signed storage URL.
            dao.setEvidenceStatus(evidenceId, if (exhausted) "exhausted" else "failed", error = error.javaClass.simpleName)
            if (exhausted) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val EvidenceIdKey = "evidence_id"

        internal suspend fun enqueue(context: Context, id: String) {
            context.enqueueNetworkWork<EvidenceUploadWorker>("evidence-$id", workDataOf(EvidenceIdKey to id)).await()
        }
    }
}

