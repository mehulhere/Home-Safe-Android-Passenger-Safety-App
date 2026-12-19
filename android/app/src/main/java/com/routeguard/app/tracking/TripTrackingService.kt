package com.routeguard.app.tracking

import android.Manifest
import android.app.Service
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.IBinder
import android.os.SystemClock
import android.util.Log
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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import java.util.UUID

class TripTrackingService : LifecycleService() {
    private val container by lazy { (application as RouteGuardApplication).container }
    private lateinit var locationClient: FusedLocationProviderClient
    private lateinit var alertController: SafetyAlertController
    private lateinit var evidenceController: IncidentEvidenceController
    private val startupMutex = Mutex()
    private var activeTrip: ActiveTripEntity? = null
    private var stateMachine: SafetyStateMachine? = null
    private var motionDetector = VehicleMotionDetector()
    private var gpsHealthMonitor = GpsHealthMonitor()
    private var latestFix: LocationFix? = null
    private var tickerJob: Job? = null
    private var alarmRepeaterJob: Job? = null
    private var fastLocationMode = false
    private var lastPublishedState: SafetyState? = null
    private var lastPublishedFix: LocationFix? = null
    private var lastPublishedGpsLoss: Boolean? = null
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
            onCameraForegroundRequired = ::promoteToCameraForeground,
            onFailure = { recordTrackingFailure("Camera evidence could not start or continue", it) },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ActionCallNow -> startOrRestoreTrip { SafetyAlertController.openDialer(this, it.emergencyNumber) }
            ActionSendAlertNow -> startOrRestoreTrip(::sendManualAlert)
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

    private fun startOrRestoreTrip(onTripLoaded: ((ActiveTripEntity) -> Unit)? = null) {
        lifecycleScope.launch {
            startupMutex.withLock {
                val trip = activeTrip ?: container.database.dao().getActiveTrip()
                if (trip == null) {
                    stopSelf()
                    return@withLock
                }
                // The tracking-failure notification must work even when GPS cannot be restarted.
                onTripLoaded?.invoke(trip)
                if (activeTrip != null) return@withLock
                try {
                    check(ContextCompat.checkSelfPermission(this@TripTrackingService, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                        "Precise location permission is missing"
                    }
                    val route = RouteGeometry.decodePolyline(trip.encodedPolyline)
                    require(route.isNotEmpty()) { "The saved route is empty" }
                    stateMachine = SafetyStateMachine(route)
                    startLocationForeground(trip)
                } catch (error: RuntimeException) {
                    reportStartupFailure(trip, error)
                    return@withLock
                }
                activeTrip = trip
                getSystemService(NotificationManager::class.java).cancel(TrackingFailureNotificationId)
                gpsHealthMonitor.start(SystemClock.elapsedRealtime())
                requestLocationUpdates()
                startTicker()
            }
        }
    }

    private suspend fun reportStartupFailure(trip: ActiveTripEntity, error: RuntimeException) {
        Log.w(Tag, "Trip tracking could not start", error)
        try {
            container.database.dao().updateTripState(
                trip.id, "TrackingFailure", trip.latestLatitude, trip.latestLongitude, trip.latestSpeedMetresPerSecond,
            )
            val notification = alertController.notification("Trip tracking unavailable", false, trip.emergencyNumber)
            getSystemService(NotificationManager::class.java).notify(TrackingFailureNotificationId, notification)
        } finally {
            stopSelf()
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
            handleLocationFailure(SecurityException("Precise location permission is missing"))
            return
        }
        fastLocationMode = fast
        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            if (fast) 1_000L else 3_500L,
        )
            .setMinUpdateIntervalMillis(if (fast) 750L else 2_000L)
            .setWaitForAccurateLocation(false)
            .build()
        locationClient.removeLocationUpdates(locationCallback)
        try {
            locationClient.requestLocationUpdates(request, locationCallback, mainLooper)
                .addOnFailureListener(::handleLocationFailure)
        } catch (error: SecurityException) {
            handleLocationFailure(error)
        }
    }

    private fun handleLocationFailure(error: Exception) {
        val trip = activeTrip ?: return
        activeTrip = null
        tickerJob?.cancel()
        lifecycleScope.launch { reportStartupFailure(trip, IllegalStateException("Location updates unavailable", error)) }
    }

    private fun onLocation(location: Location) {
        if (!location.hasAccuracy()) return
        val measuredAtMillis = location.elapsedRealtimeNanos / 1_000_000L
        val ageMillis = (SystemClock.elapsedRealtime() - measuredAtMillis).coerceAtLeast(0)
        val fix = LocationFix(
            point = GeoPoint(location.latitude, location.longitude),
            elapsedRealtimeMillis = measuredAtMillis,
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
                recordTrackingFailure("No reliable GPS fix for 10 seconds")
            }
            GpsHealthEvent.SignalRestored -> alertController.announceGpsSignalRestored()
        }
    }

    private fun applySnapshot(snapshot: SafetySnapshot) {
        val trip = activeTrip ?: return
        val fix = snapshot.latestFix ?: latestFix
        val stateChanged = lastPublishedState != snapshot.state
        if (stateChanged || lastPublishedFix !== fix) {
            lastPublishedFix = fix
            // A restored trip may already have a trusted location while its first new fix is pending.
            lifecycleScope.launch {
                container.database.dao().updateTripState(
                    trip.id,
                    snapshot.state.name,
                    fix?.point?.latitude ?: trip.latestLatitude,
                    fix?.point?.longitude ?: trip.latestLongitude,
                    if (fix == null) trip.latestSpeedMetresPerSecond else fix.speedMetresPerSecond,
                )
            }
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
                SafetyEffect.AnnounceCallingEmergency -> alertController.speak("Opening the emergency dialer. Confirm the call on your phone.")
                SafetyEffect.OpenEmergencyDialer -> SafetyAlertController.openDialer(this, trip.emergencyNumber)
            }
        }
        if (snapshot.state == SafetyState.SuspectedDeviation && !fastLocationMode) requestLocationUpdates(fast = true)
        if (snapshot.state == SafetyState.ArmedOnRoute && fastLocationMode) requestLocationUpdates(fast = false)
        if (stateChanged || lastPublishedGpsLoss != gpsHealthMonitor.signalLost) {
            lastPublishedState = snapshot.state
            lastPublishedGpsLoss = gpsHealthMonitor.signalLost
            updateNotification(snapshot)
        }
        if (snapshot.effects.isNotEmpty()) {
            snapshot.latestFix?.let { recordEvent(snapshot.state.name, it) }
        }
    }

    private fun startEvidenceCapture(trip: ActiveTripEntity) {
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            evidenceController.start(trip.id)
        } else {
            recordTrackingFailure("Camera permission is missing; evidence capture could not start")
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
        AlertDeliveryWorker.enqueue(this, trip.id, stage, fix.point.latitude, fix.point.longitude)
    }

    private fun sendManualAlert(trip: ActiveTripEntity) {
        val point = latestFix?.point
        AlertDeliveryWorker.enqueue(
            this, trip.id, "emergency", point?.latitude ?: trip.latestLatitude,
            point?.longitude ?: trip.latestLongitude, manual = true,
        )
    }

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

    private fun recordTrackingFailure(message: String, error: Exception? = null) {
        Log.w(Tag, message, error)
        if (stateMachine?.snapshot?.state in IncidentStates) {
            latestFix?.let { recordEvent("TrackingFailure", it) }
        }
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
        val manager = getSystemService(NotificationManager::class.java)
        manager.notify(NotificationId, notification)
    }

    companion object {
        const val ActionStart = "com.routeguard.app.action.START"
        const val ActionCallNow = "com.routeguard.app.action.CALL_NOW"
        const val ActionSendAlertNow = "com.routeguard.app.action.SEND_ALERT_NOW"
        private const val Tag = "TripTrackingService"
        private const val NotificationId = 7001
        internal const val TrackingFailureNotificationId = 7002
        private val IncidentStates = setOf(
            SafetyState.ConfirmedDeviationAlarm, SafetyState.FinalWarning, SafetyState.FinalStopVerification,
            SafetyState.EmergencyEscalation, SafetyState.StoppedAfterAlarm,
        )
    }
}
