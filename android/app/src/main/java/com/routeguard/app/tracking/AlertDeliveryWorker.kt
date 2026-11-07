package com.routeguard.app.tracking

import android.content.Context
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.routeguard.app.RouteGuardApplication

class AlertDeliveryWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val tripId = inputData.getString(TripIdKey) ?: return Result.failure()
        val stage = inputData.getString(StageKey) ?: return Result.failure()
        val latitude = inputData.getDouble(LatitudeKey, Double.NaN)
        val longitude = inputData.getDouble(LongitudeKey, Double.NaN)
        if (!latitude.isFinite() || !longitude.isFinite()) return Result.failure()
        val container = (applicationContext as RouteGuardApplication).container
        val trip = container.database.dao().getTrip(tripId) ?: return Result.failure()
        return runCatching {
            container.repository.sendAlert(trip, stage, latitude, longitude)
            Result.success()
        }.getOrElse {
            if (runAttemptCount >= 8) Result.failure() else Result.retry()
        }
    }

    companion object {
        const val TripIdKey = "trip_id"
        const val StageKey = "stage"
        const val LatitudeKey = "latitude"
        const val LongitudeKey = "longitude"
    }
}
