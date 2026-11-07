package com.routeguard.app.tracking

import android.content.Context
import android.os.BatteryManager
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.network.TripEventRequest
import java.time.Instant

class EventUploadWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    override suspend fun doWork(): Result {
        val eventId = inputData.getString(EventIdKey) ?: return Result.failure()
        val container = (applicationContext as RouteGuardApplication).container
        val dao = container.database.dao()
        val event = dao.getEvent(eventId) ?: return Result.success()
        if (event.uploaded) return Result.success()
        val trip = dao.getTrip(event.tripId) ?: return Result.failure()
        val serverTripId = trip.serverTripId ?: return Result.retry()
        return runCatching {
            val response = container.api.sendEvent(
                serverTripId,
                TripEventRequest(
                    clientEventId = event.id,
                    type = event.type,
                    occurredAt = Instant.ofEpochMilli(event.occurredAtEpochMillis).toString(),
                    latitude = event.latitude,
                    longitude = event.longitude,
                    accuracyMetres = event.accuracyMetres,
                    speedMetresPerSecond = event.speedMetresPerSecond,
                    batteryPercent = batteryPercent(),
                ),
            )
            check(response.isSuccessful) { "Event upload failed with HTTP ${response.code()}" }
            dao.markEventUploaded(event.id)
            Result.success()
        }.getOrElse {
            if (runAttemptCount >= 8) Result.failure() else Result.retry()
        }
    }

    private fun batteryPercent(): Double? {
        val manager = applicationContext.getSystemService(BatteryManager::class.java)
        val value = manager.getIntProperty(BatteryManager.BATTERY_PROPERTY_CAPACITY)
        return value.takeIf { it in 0..100 }?.toDouble()
    }

    companion object {
        const val EventIdKey = "event_id"
    }
}
