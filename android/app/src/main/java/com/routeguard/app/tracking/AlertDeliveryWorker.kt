package com.routeguard.app.tracking

import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import androidx.core.app.NotificationCompat
import androidx.work.CoroutineWorker
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import androidx.work.WorkerParameters
import androidx.work.await
import androidx.work.workDataOf
import com.routeguard.app.MainActivity
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.alerts.NotificationChannels
import com.routeguard.app.core.LocationFix
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.ManualSosStatusEntity
import com.routeguard.app.network.enqueueNetworkWork
import com.routeguard.app.network.networkWorkRequest
import com.routeguard.app.repository.alertIdempotencyKey
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

class AlertDeliveryWorker(
    appContext: Context,
    parameters: WorkerParameters,
) : CoroutineWorker(appContext, parameters) {
    private val container by lazy { (applicationContext as RouteGuardApplication).container }

    override suspend fun doWork(): Result {
        val tripId = inputData.getString(TripIdKey) ?: return Result.failure()
        val stage = inputData.getString(StageKey) ?: return Result.failure()
        val manual = inputData.getBoolean(ManualKey, false)
        val requestId = inputData.getString(SosRequestIdKey)
        val trip = container.database.dao().getTrip(tripId) ?: return Result.failure()
        return if (inputData.getBoolean(StatusCheckKey, false)) checkStatus(trip, stage, manual, requestId)
        else submitAlert(trip, stage, manual, requestId)
    }

    private suspend fun submitAlert(trip: ActiveTripEntity, stage: String, manual: Boolean, requestId: String?): Result {
        val latitude = inputData.getDouble(LatitudeKey, Double.NaN).takeIf(Double::isFinite)
        val longitude = inputData.getDouble(LongitudeKey, Double.NaN).takeIf(Double::isFinite)
        val accepted = try {
            check(manual || (latitude != null && longitude != null)) { "Missing incident location" }
            container.repository.sendAlert(
                trip, stage, latitude, longitude, inputData.getLong(OccurredAtKey, System.currentTimeMillis()),
                manual, inputData.getLong(LocationAtKey, 0L).takeIf { it > 0 }, requestId,
            )
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            if (runAttemptCount < MaxSubmitRetries) return Result.retry()
            publishStatus(trip.id, stage, manual, requestId, DeliveryStatus.Unconfirmed)
            return Result.failure()
        }
        if (!accepted) {
            publishStatus(trip.id, stage, manual, requestId, DeliveryStatus.Skipped)
            return Result.success()
        }
        publishStatus(trip.id, stage, manual, requestId, DeliveryStatus.Queued)
        // New SOS requests already have their status check chained in WorkManager.
        if (requestId == null) enqueueStatusCheck(applicationContext, trip.id, stage, manual)
        return Result.success()
    }

    private suspend fun checkStatus(trip: ActiveTripEntity, stage: String, manual: Boolean, requestId: String?): Result {
        val serverTripId = trip.serverTripId ?: return Result.failure()
        val response = try {
            container.api.alertStatus(serverTripId, alertIdempotencyKey(trip.id, stage, manual, requestId))
        } catch (error: Exception) {
            if (error is CancellationException) throw error
            null
        }
        val status = when {
            response?.code() in setOf(404, 405, 501) -> DeliveryStatus.Unsupported
            response?.body()?.status == "sent" -> DeliveryStatus.Sent
            response?.body()?.status == "failed" -> DeliveryStatus.Failed
            runAttemptCount < MaxStatusRetries -> return Result.retry()
            else -> DeliveryStatus.Unconfirmed
        }
        publishStatus(trip.id, stage, manual, requestId, status)
        return Result.success()
    }

    private suspend fun publishStatus(
        tripId: String, stage: String, manual: Boolean, requestId: String?, status: DeliveryStatus,
    ) {
        val dao = container.database.dao()
        if (requestId == null) dao.setAlertStatus(tripId, alertFlag(stage, manual), status.name)
        else dao.setManualSosStatus(ManualSosStatusEntity(requestId, tripId, status.name))
        val notifications = applicationContext.getSystemService(NotificationManager::class.java)
        val notificationTag = workName(tripId, stage, manual, requestId)
        if (status == DeliveryStatus.Failed || status == DeliveryStatus.Unconfirmed) {
            val openApp = PendingIntent.getActivity(
                applicationContext, 0, Intent(applicationContext, MainActivity::class.java),
                PendingIntent.FLAG_IMMUTABLE or PendingIntent.FLAG_UPDATE_CURRENT,
            )
            notifications.notify(
                notificationTag, DeliveryFailureNotificationId,
                NotificationCompat.Builder(applicationContext, NotificationChannels.AlarmChannelId)
                    .setSmallIcon(android.R.drawable.ic_dialog_alert)
                    .setContentTitle(
                        if (status == DeliveryStatus.Failed) "Home Safe alert delivery failed"
                        else "Home Safe alert delivery unconfirmed",
                    )
                    .setContentText("Call for help if needed.")
                    .setContentIntent(openApp)
                    .setAutoCancel(true)
                    .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
                    .build(),
            )
        } else {
            notifications.cancel(notificationTag, DeliveryFailureNotificationId)
        }
    }

    private enum class DeliveryStatus { Pending, Queued, Sent, Failed, Unconfirmed, Unsupported, Skipped }

    companion object {
        const val TripIdKey = "trip_id"
        const val StageKey = "stage"
        const val LatitudeKey = "latitude"
        const val LongitudeKey = "longitude"
        const val ManualKey = "manual"
        const val OccurredAtKey = "occurred_at"
        private const val LocationAtKey = "location_at"
        internal const val SosRequestIdKey = "sos_request_id"
        internal const val StatusCheckKey = "check_status"
        private const val DeliveryFailureNotificationId = 7003
        private const val MaxSubmitRetries = 8
        private const val MaxStatusRetries = 5
        private val manualSosMutex = Mutex()

        internal fun workName(tripId: String, stage: String, manual: Boolean, requestId: String? = null) =
            "alert-$tripId-$stage" + if (manual) "-manual" + (requestId?.let { "-$it" } ?: "") else "-automatic"

        internal fun alertFlag(stage: String, manual: Boolean) = when {
            manual -> 1
            stage == "early_warning" -> 2
            else -> 4
        }

        internal fun enqueueStatusCheck(context: Context, tripId: String, stage: String, manual: Boolean) {
            context.enqueueNetworkWork<AlertDeliveryWorker>(
                "${workName(tripId, stage, manual)}-status",
                workDataOf(TripIdKey to tripId, StageKey to stage, ManualKey to manual, StatusCheckKey to true),
            )
        }

        internal fun enqueue(
            context: Context,
            tripId: String,
            stage: String,
            latitude: Double?,
            longitude: Double?,
            locationAtMillis: Long? = null,
        ) {
            val input = submissionInput(tripId, stage, latitude, longitude, false, locationAtMillis, null)
            context.enqueueNetworkWork<AlertDeliveryWorker>(workName(tripId, stage, false), input)
        }

        internal suspend fun enqueueManualSos(
            context: Context,
            tripId: String,
            requestId: String,
            repeatConfirmed: Boolean,
            latestFix: LocationFix? = null,
        ): Boolean = manualSosMutex.withLock {
            val application = context.applicationContext as RouteGuardApplication
            val dao = application.container.database.dao()
            val trip = dao.getActiveTrip()?.takeIf { it.id == tripId } ?: return@withLock false
            if ((trip.manualSosActive && !repeatConfirmed) || dao.hasManualSosStatus(requestId)) return@withLock false

            val stage = "emergency"
            val submission = submissionInput(
                tripId, stage, latestFix?.point?.latitude ?: trip.latestLatitude,
                latestFix?.point?.longitude ?: trip.latestLongitude, true,
                latestFix?.recordedAtEpochMillis ?: trip.latestFixAtEpochMillis, requestId,
            )
            val status = workDataOf(
                TripIdKey to tripId, StageKey to stage, ManualKey to true, SosRequestIdKey to requestId, StatusCheckKey to true,
            )
            WorkManager.getInstance(application)
                .beginUniqueWork(workName(tripId, stage, true, requestId), ExistingWorkPolicy.KEEP, networkWorkRequest<AlertDeliveryWorker>(submission))
                .then(networkWorkRequest<AlertDeliveryWorker>(status))
                .enqueue().await()
            dao.setManualSosStatus(ManualSosStatusEntity(requestId, tripId, DeliveryStatus.Pending.name))
            true
        }

        private fun submissionInput(
            tripId: String,
            stage: String,
            latitude: Double?,
            longitude: Double?,
            manual: Boolean,
            locationAtMillis: Long?,
            requestId: String?,
        ): Data {
            val input = Data.Builder()
                .putString(TripIdKey, tripId)
                .putString(StageKey, stage)
                .putBoolean(ManualKey, manual)
                .putLong(OccurredAtKey, System.currentTimeMillis())
            requestId?.let { input.putString(SosRequestIdKey, it) }
            if (latitude != null && longitude != null) {
                input.putDouble(LatitudeKey, latitude).putDouble(LongitudeKey, longitude)
                locationAtMillis?.let { input.putLong(LocationAtKey, it) }
            }
            return input.build()
        }
    }
}
