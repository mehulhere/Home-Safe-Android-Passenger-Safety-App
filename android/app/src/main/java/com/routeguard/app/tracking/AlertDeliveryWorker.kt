package com.routeguard.app.tracking

import android.content.Context
import androidx.work.Constraints
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import com.routeguard.app.RouteGuardApplication
import kotlinx.coroutines.CancellationException

class AlertDeliveryWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val tripId = inputData.getString(TripIdKey) ?: return Result.failure()
        val stage = inputData.getString(StageKey) ?: return Result.failure()
        val latitude = inputData.getDouble(LatitudeKey, Double.NaN).takeIf(Double::isFinite)
        val longitude = inputData.getDouble(LongitudeKey, Double.NaN).takeIf(Double::isFinite)
        val manual = inputData.getBoolean(ManualKey, false)
        if (!manual && (latitude == null || longitude == null)) return Result.failure()
        val container = (applicationContext as RouteGuardApplication).container
        val trip = container.database.dao().getTrip(tripId) ?: return Result.failure()
        return runCatching {
            container.repository.sendAlert(
                trip, stage, latitude, longitude, inputData.getLong(OccurredAtKey, System.currentTimeMillis()), manual,
            )
            Result.success()
        }.getOrElse { error ->
            if (error is CancellationException) throw error
            if (runAttemptCount >= 8) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val TripIdKey = "trip_id"
        const val StageKey = "stage"
        const val LatitudeKey = "latitude"
        const val LongitudeKey = "longitude"
        const val ManualKey = "manual"
        const val OccurredAtKey = "occurred_at"

        internal fun enqueue(
            context: Context,
            tripId: String,
            stage: String,
            latitude: Double?,
            longitude: Double?,
            manual: Boolean = false,
        ) {
            val input = Data.Builder()
                .putString(TripIdKey, tripId)
                .putString(StageKey, stage)
                .putBoolean(ManualKey, manual)
                .putLong(OccurredAtKey, System.currentTimeMillis())
            if (latitude != null && longitude != null) {
                input.putDouble(LatitudeKey, latitude).putDouble(LongitudeKey, longitude)
            }
            val work = OneTimeWorkRequestBuilder<AlertDeliveryWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(input.build())
                .build()
            WorkManager.getInstance(context).enqueueUniqueWork("alert-$tripId-$stage", ExistingWorkPolicy.KEEP, work)
        }
    }
}
