package com.routeguard.app.tracking

import android.Manifest
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import androidx.work.Constraints
import androidx.work.Data
import androidx.work.ExistingWorkPolicy
import androidx.work.NetworkType
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkManager
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.alerts.SafetyAlertController
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.GpsHealthEvent
import com.routeguard.app.core.GpsHealthMonitor
import com.routeguard.app.core.LocationFix
import com.routeguard.app.core.MotionEvent
import com.routeguard.app.core.RouteGeometry
import com.routeguard.app.core.SafetyEffect
import com.routeguard.app.core.SafetySnapshot
import com.routeguard.app.core.SafetyState
import com.routeguard.app.core.SafetyStateMachine
import com.routeguard.app.core.VehicleMotionDetector
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.SafetyEventEntity
import com.routeguard.app.evidence.IncidentEvidenceController
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.isActive
import kotlinx.coroutines.launch
import java.util.UUID

class TripTrackingService : LifecycleService() {
    private val container by lazy { (application as RouteGuardApplication).container }
    private lateinit var locationClient: FusedLocationProviderClient
    private lateinit var alertController: SafetyAlertController
    private lateinit var evidenceController: IncidentEvidenceController
    private var activeTrip: ActiveTripEntity? = null
    private var stateMachine: SafetyStateMachine? = null
    private var motionDetector = VehicleMotionDetector()
    private var gpsHealthMonitor = GpsHealthMonitor()
    private var latestFix: LocationFix? = null
    private var tickerJob: Job? = null
    private var alarmRepeaterJob: Job? = null
    private var fastLocationMode = false
    private var lastPublishedState: SafetyState? = null
    private var lastHeartbeatAtMillis = 0L

    private val locationCallback = object : LocationCallback() {
        override fun onLocationResult(result: LocationResult) {
            result.locations.forEach(::onLocation)
        }
    }

    override fun onCreate() {
        super.onCreate()
        locationClient = LocationServices.getFusedLocationProviderClient(this)
        alertController = SafetyAlertController(this)
        evidenceController = IncidentEvidenceController(
            context = this,
            dao = container.database.dao(),
            api = container.api,
            onCameraForegroundRequired = ::promoteToCameraForeground,
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ActionCallNow -> startOrRestoreTrip { alertController.openDialer(it.emergencyNumber) }
            ActionSendAlertNow -> startOrRestoreTrip { sendManualAlert() }
            ActionStopConfirmed -> startOrRestoreTrip { stopProtectedTrip() }
            else -> startOrRestoreTrip()
        }
        return Service.START_STICKY
    }

    override fun onBind(intent: Intent): IBinder? = super.onBind(intent)

    override fun onDestroy() {
        tickerJob?.cancel()
        alarmRepeaterJob?.cancel()
        locationClient.removeLocationUpdates(locationCallback)
        evidenceController.stop()
        alertController.release()
        super.onDestroy()
    }

    private fun startOrRestoreTrip(afterReady: ((ActiveTripEntity) -> Unit)? = null) {
        activeTrip?.let {
            afterReady?.invoke(it)
            return
        }
        lifecycleScope.launch {
            val trip = container.database.dao().getActiveTrip()
            if (trip == null) {
                stopSelf()
                return@launch
            }
            activeTrip = trip
            stateMachine = SafetyStateMachine(RouteGeometry.decodePolyline(trip.encodedPolyline))
            gpsHealthMonitor.start(SystemClock.elapsedRealtime())
            startLocationForeground(trip)
            requestLocationUpdates()
            startTicker()
            afterReady?.invoke(trip)
        }
    }

    private fun startLocationForeground(trip: ActiveTripEntity) {
        val notification = alertController.notification(
            state = "Monitoring route to ${trip.destinationLabel}",
            alarm = false,
            emergencyNumber = trip.emergencyNumber,
        )
        ServiceCompat.startForeground(
            this,
            NotificationId,
            notification,
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
        )
    }

    private fun promoteToCameraForeground() {
        val trip = activeTrip ?: return
        val notification = alertController.notification(
            state = "Deviation confirmed. Camera evidence is active.",
            alarm = true,
            emergencyNumber = trip.emergencyNumber,
        )
        val types = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else 0
        ServiceCompat.startForeground(this, NotificationId, notification, types)
    }

    private fun requestLocationUpdates(fast: Boolean = false) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            lifecycleScope.launch { recordTrackingFailure("Precise location permission is missing") }
            stopSelf()
            return
        }
        fastLocationMode = fast
        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            if (fast) 1_000L else 3_500L,
        )
            .setMinUpdateIntervalMillis(if (fast) 750L else 2_000L)
            .setMinUpdateDistanceMeters(if (fast) 1f else 5f)
            .setWaitForAccurateLocation(false)
            .build()
        locationClient.removeLocationUpdates(locationCallback)
        locationClient.requestLocationUpdates(request, locationCallback, mainLooper)
    }

    private fun onLocation(location: Location) {
        val ageMillis = ((SystemClock.elapsedRealtimeNanos() - location.elapsedRealtimeNanos) / 1_000_000L).coerceAtLeast(0)
        val fix = LocationFix(
            point = GeoPoint(location.latitude, location.longitude),
            elapsedRealtimeMillis = SystemClock.elapsedRealtime(),
            accuracyMetres = location.accuracy.toDouble(),
            speedMetresPerSecond = if (location.hasSpeed()) location.speed.toDouble() else null,
            ageMillis = ageMillis,
        )
        val snapshot = stateMachine?.accept(fix) ?: return
        if (snapshot.latestFix !== fix) {
            applySnapshot(snapshot)
            return
        }
        latestFix = fix
        evidenceController.updateLocation(fix)
        val gpsEvent = gpsHealthMonitor.onAcceptedFix(fix.elapsedRealtimeMillis)
        when (motionDetector.accept(fix.elapsedRealtimeMillis, fix.speedMetresPerSecond)) {
            MotionEvent.Stopped -> if (snapshot.state == SafetyState.ArmedOnRoute) alertController.announceStopped()
            MotionEvent.Moving,
            MotionEvent.None,
            -> Unit
        }
        applySnapshot(snapshot)
        handleGpsHealthEvent(gpsEvent)
        val state = snapshot.state
        if (state !in setOf(SafetyState.ArmedOnRoute, SafetyState.SuspectedDeviation) &&
            fix.elapsedRealtimeMillis - lastHeartbeatAtMillis >= 5_000L
        ) {
            lastHeartbeatAtMillis = fix.elapsedRealtimeMillis
            recordEvent("LocationHeartbeat", fix)
        }
    }

    private fun startTicker() {
        tickerJob?.cancel()
        tickerJob = lifecycleScope.launch {
            while (isActive) {
                delay(1_000)
                val now = SystemClock.elapsedRealtime()
                val gpsEvent = gpsHealthMonitor.check(now)
                val moving = !gpsHealthMonitor.signalLost &&
                    (latestFix?.speedMetresPerSecond ?: 0.0) >= 5.0 / 3.6
                stateMachine?.tick(now, moving)?.let(::applySnapshot)
                handleGpsHealthEvent(gpsEvent)
            }
        }
    }

    private fun handleGpsHealthEvent(event: GpsHealthEvent) {
        when (event) {
            GpsHealthEvent.None -> Unit
            GpsHealthEvent.SignalLost -> {
                alertController.announceGpsSignalLost()
                lifecycleScope.launch { recordTrackingFailure("No reliable GPS fix for 10 seconds") }
            }
            GpsHealthEvent.SignalRestored -> alertController.announceGpsSignalRestored()
        }
    }

    private fun applySnapshot(snapshot: SafetySnapshot) {
        val trip = activeTrip ?: return
        val fix = snapshot.latestFix ?: latestFix
        lifecycleScope.launch {
            container.database.dao().updateTripState(
                trip.id,
                snapshot.state.name,
                fix?.point?.latitude,
                fix?.point?.longitude,
                fix?.speedMetresPerSecond,
            )
        }
        snapshot.effects.forEach { effect ->
            when (effect) {
                SafetyEffect.StartAlarm -> startAlarmRepeater()
                SafetyEffect.StartEvidenceCapture -> startEvidenceCapture(trip)
                SafetyEffect.SpeakStopRequest -> alertController.speak("Please stop the car. Stop the car.")
                SafetyEffect.StrongVibration -> Unit
                SafetyEffect.SendEarlyWarning -> sendAutomaticAlert("early_warning")
                SafetyEffect.SpeakFinalWarning -> alertController.speak(
                    "Please stop the car within 10 seconds or I will call emergency services and inform my emergency contacts.",
                )
                SafetyEffect.AnnounceVehicleStopped -> {
                    alertController.stopAlarm()
                    alertController.announceStopped()
                }
                SafetyEffect.SendEmergencyAlert -> {
                    evidenceController.setEmergencyMode(true)
                    sendAutomaticAlert("emergency")
                }
                SafetyEffect.AnnounceCallingEmergency -> alertController.speak("Calling emergency services")
                SafetyEffect.OpenEmergencyDialer -> alertController.openDialer(trip.emergencyNumber)
            }
        }
        if (snapshot.state == SafetyState.SuspectedDeviation && !fastLocationMode) requestLocationUpdates(fast = true)
        if (snapshot.state == SafetyState.ArmedOnRoute && fastLocationMode) requestLocationUpdates(fast = false)
        lastPublishedState = snapshot.state
        updateNotification(snapshot)
        if (snapshot.effects.isNotEmpty()) {
            snapshot.latestFix?.let { recordEvent(snapshot.state.name, it) }
        }
    }

    private fun startEvidenceCapture(trip: ActiveTripEntity) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            evidenceController.start(trip.id)
        } else {
            lifecycleScope.launch { recordTrackingFailure("Camera permission is missing; evidence capture could not start") }
        }
    }

    private fun startAlarmRepeater() {
        alertController.startAlarm()
        alarmRepeaterJob?.cancel()
        alarmRepeaterJob = lifecycleScope.launch {
            while (isActive) {
                delay(5_000)
                val currentState = stateMachine?.snapshot?.state
                if (currentState == SafetyState.StoppedAfterAlarm) break
                alertController.repeatAlarmTone()
                if (currentState == SafetyState.ConfirmedDeviationAlarm) {
                    alertController.speak("Please stop the car. Stop the car.")
                }
            }
        }
    }

    private fun sendAutomaticAlert(stage: String) {
        val trip = activeTrip ?: return
        val fix = latestFix ?: return
        val work = OneTimeWorkRequestBuilder<AlertDeliveryWorker>()
            .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
            .setInputData(
                Data.Builder()
                    .putString(AlertDeliveryWorker.TripIdKey, trip.id)
                    .putString(AlertDeliveryWorker.StageKey, stage)
                    .putDouble(AlertDeliveryWorker.LatitudeKey, fix.point.latitude)
                    .putDouble(AlertDeliveryWorker.LongitudeKey, fix.point.longitude)
                    .build(),
            )
            .build()
        WorkManager.getInstance(this).enqueueUniqueWork(
            "alert-${trip.id}-$stage",
            ExistingWorkPolicy.KEEP,
            work,
        )
    }

    private fun sendManualAlert() = sendAutomaticAlert("emergency")

    private fun recordEvent(type: String, fix: LocationFix) {
        val trip = activeTrip ?: return
        val event = SafetyEventEntity(
            id = UUID.randomUUID().toString(),
            tripId = trip.id,
            type = type,
            occurredAtEpochMillis = System.currentTimeMillis(),
            latitude = fix.point.latitude,
            longitude = fix.point.longitude,
            accuracyMetres = fix.accuracyMetres,
            speedMetresPerSecond = fix.speedMetresPerSecond,
            uploaded = false,
        )
        lifecycleScope.launch {
            val dao = container.database.dao()
            dao.saveEvent(event)
            val work = OneTimeWorkRequestBuilder<EventUploadWorker>()
                .setConstraints(Constraints.Builder().setRequiredNetworkType(NetworkType.CONNECTED).build())
                .setInputData(Data.Builder().putString(EventUploadWorker.EventIdKey, event.id).build())
                .build()
            WorkManager.getInstance(this@TripTrackingService).enqueueUniqueWork(
                "event-${event.id}",
                ExistingWorkPolicy.KEEP,
                work,
            )
        }
    }

    private suspend fun recordTrackingFailure(message: String) {
        val trip = activeTrip ?: return
        val fix = latestFix ?: return
        container.database.dao().saveEvent(
            SafetyEventEntity(
                id = UUID.randomUUID().toString(),
                tripId = trip.id,
                type = "TrackingFailure:$message",
                occurredAtEpochMillis = System.currentTimeMillis(),
                latitude = fix.point.latitude,
                longitude = fix.point.longitude,
                accuracyMetres = fix.accuracyMetres,
                speedMetresPerSecond = fix.speedMetresPerSecond,
                uploaded = false,
            ),
        )
    }

    private fun updateNotification(snapshot: SafetySnapshot) {
        val trip = activeTrip ?: return
        val alarm = snapshot.state != SafetyState.ArmedOnRoute && snapshot.state != SafetyState.SuspectedDeviation
        val stateText = if (gpsHealthMonitor.signalLost && !alarm) {
            "GPS signal lost. Route monitoring is temporarily degraded."
        } else {
            when (snapshot.state) {
                SafetyState.ArmedOnRoute -> "Monitoring route to ${trip.destinationLabel}"
                SafetyState.SuspectedDeviation -> "Checking a possible route deviation"
                SafetyState.ConfirmedDeviationAlarm -> "Off route: asking driver to stop"
                SafetyState.FinalWarning -> "Driver has 10 seconds to stop"
                SafetyState.FinalStopVerification -> "Checking whether the vehicle stopped"
                SafetyState.EmergencyEscalation -> "Emergency escalation active"
                SafetyState.StoppedAfterAlarm -> "Vehicle stopped after alarm"
            }
        }
        val notification = alertController.notification(
            state = stateText,
            alarm = alarm,
            emergencyNumber = trip.emergencyNumber,
        )
        val manager = getSystemService(android.app.NotificationManager::class.java)
        manager.notify(NotificationId, notification)
    }

    private fun stopProtectedTrip() {
        val trip = activeTrip ?: return
        lifecycleScope.launch {
            container.repository.endTrip(trip.id)
            alertController.stopAlarm()
            evidenceController.stop()
            stopSelf()
        }
    }

    companion object {
        const val ActionStart = "com.routeguard.app.action.START"
        const val ActionCallNow = "com.routeguard.app.action.CALL_NOW"
        const val ActionSendAlertNow = "com.routeguard.app.action.SEND_ALERT_NOW"
        const val ActionStopConfirmed = "com.routeguard.app.action.STOP_CONFIRMED"
        private const val NotificationId = 7001
    }
}
