package com.routeguard.app.tracking

import android.Manifest
import android.app.Service
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.location.Location
import android.os.Build
import android.os.SystemClock
import android.provider.Settings
import android.util.Log
import androidx.core.app.ServiceCompat
import androidx.core.content.ContextCompat
import androidx.lifecycle.LifecycleService
import androidx.lifecycle.lifecycleScope
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.alerts.SafetyAlertController
import com.routeguard.app.core.AutomaticContactPolicy
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.GpsHealthEvent
import com.routeguard.app.core.GpsHealthMonitor
import com.routeguard.app.core.IndependentGps
import com.routeguard.app.core.LocationFix
import com.routeguard.app.core.MotionEvent
import com.routeguard.app.core.RouteGeometry
import com.routeguard.app.core.SafetyEffect
import com.routeguard.app.core.SafetySnapshot
import com.routeguard.app.core.SafetyState
import com.routeguard.app.core.SafetyStateMachine
import com.routeguard.app.core.TravelEvidence
import com.routeguard.app.core.VehicleMotionDetector
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.SafetyEventEntity
import com.routeguard.app.data.requiresSosConfirmation
import com.routeguard.app.evidence.IncidentEvidenceController
import com.routeguard.app.field.TripRecording
import com.routeguard.app.field.LiveFusion
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Job
import kotlinx.coroutines.CoroutineStart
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
    private val statePersistenceMutex = Mutex()
    private val bootCount by lazy { Settings.Global.getInt(contentResolver, Settings.Global.BOOT_COUNT, -1) }
    private var activeTrip: ActiveTripEntity? = null
    private var contacts = AutomaticContactPolicy()
    private val requestedStages = mutableSetOf<String>()
    private var stateMachine: SafetyStateMachine? = null
    private var independentGps: IndependentGps? = null
    private var fusion: LiveFusion? = null
    private var reviewUntil = 0L
    private var fusionCandidate: LocationFix? = null
    private val motionDetector = VehicleMotionDetector()
    private val gpsHealthMonitor = GpsHealthMonitor()
    private var latestFix: LocationFix? = null
    private var tickerJob: Job? = null
    private var alarmRepeaterJob: Job? = null
    private var fastLocationMode = false
    private var locationRequestGeneration = 0
    private var nextLocationRetryAtMillis: Long? = null
    private var alarmStartedAtEpochMillis: Long? = null
    private var manualSosActive = false
    private var openSosControls = false
    private var lastPublishedState: SafetyState? = null
    private var lastPublishedFix: LocationFix? = null
    private var lastPublishedGpsLoss: Boolean? = null
    private var lastPublishedContactEvidence = false
    private var lastPublishedRecording = ""
    private var lastHeartbeatAtMillis: Long? = null
    private var nextCameraRetryAtMillis = 0L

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
            onFailure = {
                nextCameraRetryAtMillis = SystemClock.elapsedRealtime() + RetryDelayMillis
                recordTrackingFailure("Camera evidence could not start or continue", it)
            },
        )
    }

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        super.onStartCommand(intent, flags, startId)
        when (intent?.action) {
            ActionCallNow -> startOrRestoreTrip { SafetyAlertController.openDialer(this, it.emergencyNumber) }
            ActionSendAlertNow -> {
                val tripId = intent.getStringExtra(ExtraSosTripId)
                val requestId = intent.getStringExtra(ExtraSosRequestId) ?: UUID.randomUUID().toString()
                val repeatConfirmed = intent.getBooleanExtra(ExtraSosRepeatConfirmed, false)
                startOrRestoreTrip { trip ->
                    if (tripId == null || trip.id == tripId) sendManualAlert(trip, requestId, repeatConfirmed)
                }
            }
            else -> startOrRestoreTrip()
        }
        return Service.START_STICKY
    }

    override fun onDestroy() {
        locationRequestGeneration++
        stopFusion()
        TripRecording.finish()
        tickerJob?.cancel()
        alarmRepeaterJob?.cancel()
        locationClient.removeLocationUpdates(locationCallback)
        evidenceController.stop()
        alertController.release()
        super.onDestroy()
    }

    private fun startOrRestoreTrip(onTripLoaded: (suspend (ActiveTripEntity) -> Unit)? = null) {
        lifecycleScope.launch {
            startupMutex.withLock {
                val trip = activeTrip ?: container.database.dao().getActiveTrip()
                if (trip == null) {
                    stopSelf()
                    return@withLock
                }
                if (activeTrip == null) {
                    manualSosActive = trip.manualSosActive
                    openSosControls = trip.requiresSosConfirmation
                }
                // A manual SOS still works when the location service cannot start.
                onTripLoaded?.invoke(trip)
                if (activeTrip != null) return@withLock
                val now = SystemClock.elapsedRealtime()
                val savedIncident = SafetyState.entries.firstOrNull { it.name == trip.state && it.isIncident }
                val wallNow = System.currentTimeMillis()
                val fixAge = wallNow - (trip.latestFixAtEpochMillis ?: trip.startedAtEpochMillis)
                gpsHealthMonitor.start(now - fixAge.coerceIn(0L, MaximumCurrentFixAgeMillis))
                if (trip.gpsDegraded) gpsHealthMonitor.markLost()
                val recoveredGps = if (fixAge < 0 || (trip.latestLatitude != null && trip.latestFixAtEpochMillis == null)) {
                    gpsHealthMonitor.markLost()
                } else gpsHealthMonitor.check(now)
                try {
                    check(ContextCompat.checkSelfPermission(this@TripTrackingService, Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED) {
                        "Precise location permission is missing"
                    }
                    val route = RouteGeometry.decodePolyline(trip.encodedPolyline)
                    require(route.isNotEmpty()) { "The saved route is empty" }
                    val machine = SafetyStateMachine(route)
                    stateMachine = machine
                    if (savedIncident == null) independentGps = IndependentGps(route)
                    contacts = AutomaticContactPolicy(trip.automaticContactEvidence)
                    if (savedIncident != null) {
                        val alarmAt = trip.alarmStartedAtElapsedMillis?.takeIf {
                            bootCount >= 0 && trip.alarmBootCount == bootCount && it <= now
                        } ?: trip.alarmStartedAtEpochMillis?.let { now - (wallNow - it).coerceAtLeast(0) }
                        val lastPoint = trip.latestLatitude?.let { latitude ->
                            trip.latestLongitude?.let { longitude -> GeoPoint(latitude, longitude) }
                        }
                        lastPoint?.let(evidenceController::updateLocation)
                        val restored = machine.restoreIncident(savedIncident, alarmAt, now, lastPoint)
                        alarmStartedAtEpochMillis = restored.alarmStartedAtMillis?.let { wallNow - (now - it) }
                    }
                    startLocationForeground(trip, machine.snapshot)
                } catch (error: RuntimeException) {
                    reportStartupFailure(trip, error)
                    return@withLock
                }
                activeTrip = trip
                TripRecording.start(this@TripTrackingService, SystemClock.elapsedRealtimeNanos(), plan = trip.encodedPolyline)
                getSystemService(NotificationManager::class.java).cancel(TrackingFailureNotificationId)
                val machine = checkNotNull(stateMachine)
                if (savedIncident == null) {
                    fusion = LiveFusion(applicationContext, lifecycleScope, trip.encodedPolyline, ::onFusionConfirmed)
                }
                handleGpsHealthEvent(recoveredGps)
                restoreQueuedAlertChecks(trip)
                if (savedIncident != null) restoreIncidentEffects(trip, savedIncident, now)
                else applySnapshot(machine.snapshot)
                if (locationRequestGeneration == 0) requestLocationUpdates(shouldUseFastLocation(machine.snapshot))
                startTicker()
                if (!manualSosActive) observeManualSharing(trip)
            }
        }
    }

    private suspend fun reportStartupFailure(trip: ActiveTripEntity, error: RuntimeException) {
        Log.w(Tag, "Trip tracking could not start", error)
        try {
            val dao = container.database.dao()
            dao.markTrackingUnavailable(trip.id)
            val notification = alertController.notification(
                "Trip tracking unavailable", false, trip.emergencyNumber, trip.id, openSosControls, trip.serverTripId != null,
                title = "Home Safe protection unavailable",
            )
            getSystemService(NotificationManager::class.java).notify(TrackingFailureNotificationId, notification)
        } finally {
            stopSelf()
        }
    }

    private fun startLocationForeground(trip: ActiveTripEntity, snapshot: SafetySnapshot) {
        ServiceCompat.startForeground(
            this,
            NotificationId,
            trackingNotification(trip, snapshot.state),
            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0,
        )
    }

    private fun promoteToCameraForeground() {
        val trip = activeTrip ?: return
        val state = stateMachine?.snapshot?.state ?: return
        val types = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.R) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION or ServiceInfo.FOREGROUND_SERVICE_TYPE_CAMERA
        } else if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
            ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION
        } else 0
        ServiceCompat.startForeground(this, NotificationId, trackingNotification(trip, state), types)
    }

    private fun requestLocationUpdates(fast: Boolean) {
        nextLocationRetryAtMillis = null
        fastLocationMode = fast
        val generation = ++locationRequestGeneration
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            handleLocationFailure(SecurityException("Precise location permission is missing"))
            return
        }
        val request = LocationRequest.Builder(
            Priority.PRIORITY_HIGH_ACCURACY,
            if (fast) 1_000L else 3_500L,
        )
            .setMinUpdateIntervalMillis(if (fast) 750L else 2_000L)
            .setWaitForAccurateLocation(false)
            .build()
        try {
            locationClient.removeLocationUpdates(locationCallback)
            locationClient.requestLocationUpdates(request, locationCallback, mainLooper)
                .addOnFailureListener { if (generation == locationRequestGeneration) handleLocationFailure(it) }
        } catch (error: RuntimeException) {
            handleLocationFailure(error)
        }
    }

    private fun handleLocationFailure(error: Exception) {
        val trip = activeTrip ?: return
        Log.w(Tag, "Location subscription unavailable", error)
        nextLocationRetryAtMillis = SystemClock.elapsedRealtime() + RetryDelayMillis
        handleGpsHealthEvent(gpsHealthMonitor.markLost())
        stateMachine?.snapshot?.let { updateNotification(trip, it.state) }
    }

    private fun stopFusion() {
        fusionCandidate = null
        fusion?.close()
        fusion = null
    }

    // Main-thread handoff. A rejected or newer callback, a GPS outage, teardown or an existing
    // incident invalidates pending results. Apply the same effects and escalation timeline once.
    private fun onFusionConfirmed(fix: LocationFix) {
        if (fusion == null || fusionCandidate !== fix || gpsHealthMonitor.signalLost || activeTrip == null) return
        val now = SystemClock.elapsedRealtime()
        val confirmed = stateMachine?.confirmFusion(fix, now) ?: return
        applySnapshot(confirmed)
        TripRecording.tick(confirmed, now, contacts)
    }

    private fun onLocation(location: Location) {
        fusionCandidate = null
        if (!location.hasAccuracy()) return
        val measuredAtNanos = location.elapsedRealtimeNanos
        val nowNanos = SystemClock.elapsedRealtimeNanos()
        if (measuredAtNanos <= 0 || measuredAtNanos > nowNanos) return
        val measuredAtMillis = measuredAtNanos / 1_000_000L
        val ageMillis = (nowNanos - measuredAtNanos) / 1_000_000L
        val fix = LocationFix(
            point = GeoPoint(location.latitude, location.longitude),
            elapsedRealtimeMillis = measuredAtMillis,
            accuracyMetres = location.accuracy.toDouble(),
            speedMetresPerSecond = if (location.hasSpeed()) location.speed.toDouble() else null,
            ageMillis = ageMillis,
            recordedAtEpochMillis = System.currentTimeMillis() - ageMillis,
        )
        val machine = stateMachine ?: return
        val primary = machine.accept(fix)
        val snapshot = if (gpsHealthMonitor.signalLost || primary.state.isIncident) primary
            else independentGps?.observe(machine, fix, nowNanos / 1_000_000L) ?: primary
        if (snapshot.latestFix !== fix) {
            TripRecording.protectedFix(location, nowNanos, snapshot, false, contacts)
            applySnapshot(snapshot)
            return
        }
        contacts.observe(snapshot)
        TripRecording.protectedFix(location, nowNanos, snapshot, true, contacts)
        latestFix = fix
        evidenceController.updateLocation(fix.point)
        val gpsEvent = gpsHealthMonitor.onAcceptedFix(fix.elapsedRealtimeMillis)
        when (motionDetector.accept(fix.elapsedRealtimeMillis, fix.speedMetresPerSecond)) {
            MotionEvent.Stopped -> if (snapshot.state == SafetyState.ArmedOnRoute) alertController.announceStopped()
            MotionEvent.Moving,
            MotionEvent.None,
            -> Unit
        }
        applySnapshot(snapshot)
        handleGpsHealthEvent(gpsEvent)
        if (!gpsHealthMonitor.signalLost) {
            if (!snapshot.state.isIncident) fusionCandidate = fix
            fusion?.accept(location, nowNanos, snapshot)
        }
        if ((snapshot.state.isIncident || manualSosActive) &&
            (lastHeartbeatAtMillis?.let { fix.elapsedRealtimeMillis - it >= 5_000L } ?: true)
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
                stateMachine?.tick(now, moving)?.let {
                    applySnapshot(it)
                    TripRecording.tick(it, now, contacts)
                }
                handleGpsHealthEvent(gpsEvent)
                val snapshot = stateMachine?.snapshot ?: continue
                if (nextLocationRetryAtMillis?.let { now >= it } == true) {
                    requestLocationUpdates(shouldUseFastLocation(snapshot))
                }
                if (snapshot.state.isIncident && now >= nextCameraRetryAtMillis) {
                    activeTrip?.let(::startEvidenceCapture)
                }
            }
        }
    }

    private fun handleGpsHealthEvent(event: GpsHealthEvent) {
        val trip = activeTrip ?: return
        when (event) {
            GpsHealthEvent.None -> Unit
            GpsHealthEvent.SignalLost -> {
                fusionCandidate = null
                independentGps?.reset()
                alertController.announceGpsSignalLost(stateMachine?.snapshot?.state?.isIncident == true)
                recordTrackingFailure("Reliable GPS is unavailable")
            }
            GpsHealthEvent.SignalRestored -> alertController.announceGpsSignalRestored()
        }
        if (event != GpsHealthEvent.None) {
            lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
                statePersistenceMutex.withLock {
                    container.database.dao().setGpsDegraded(trip.id, event == GpsHealthEvent.SignalLost)
                }
            }
        }
    }

    private fun applySnapshot(snapshot: SafetySnapshot) {
        if (snapshot.state.isIncident) {
            independentGps = null
            fusionCandidate = null
            if (SafetyEffect.StartAlarm in snapshot.effects && snapshot.travelEvidence == TravelEvidence.Parallel) {
                // The incident is already live. Only the silent observer can use subsequent samples.
                reviewUntil = (snapshot.alarmStartedAtMillis ?: 0L) + 121_000L
            }
            if (SystemClock.elapsedRealtime() >= reviewUntil) stopFusion()
        }
        val trip = activeTrip ?: return
        val fix = snapshot.latestFix ?: latestFix
        val stateChanged = lastPublishedState != snapshot.state
        if (stateChanged || lastPublishedFix !== fix) {
            lastPublishedFix = fix
            val alarmAt = snapshot.alarmStartedAtMillis
            val alarmEpoch = alarmStartedAtEpochMillis ?: alarmAt?.let {
                (System.currentTimeMillis() - (SystemClock.elapsedRealtime() - it)).also { epoch ->
                    alarmStartedAtEpochMillis = epoch
                }
            }
            lifecycleScope.launch(start = CoroutineStart.UNDISPATCHED) {
                statePersistenceMutex.withLock {
                    container.database.dao().updateTripState(
                        trip.id,
                        snapshot.state.name,
                        fix?.point?.latitude ?: trip.latestLatitude,
                        fix?.point?.longitude ?: trip.latestLongitude,
                        if (fix == null) trip.latestSpeedMetresPerSecond else fix.speedMetresPerSecond,
                        fix?.recordedAtEpochMillis ?: trip.latestFixAtEpochMillis,
                        alarmAt, alarmEpoch, bootCount.takeIf { it >= 0 && alarmAt != null }, contacts.eligible,
                    )
                }
            }
        }
        snapshot.effects.forEach { effect ->
            when (effect) {
                SafetyEffect.StartAlarm -> startAlarmRepeater()
                SafetyEffect.StartEvidenceCapture -> startEvidenceCapture(trip)
                SafetyEffect.SpeakStopRequest -> alertController.speak("Please stop the car. Stop the car.")
                SafetyEffect.StrongVibration -> Unit
                SafetyEffect.SendEarlyWarning -> Unit // Dispatch is independently gated below.
                SafetyEffect.SpeakFinalWarning -> speakFinalWarning()
                SafetyEffect.AnnounceVehicleStopped -> {
                    alertController.stopAlarm()
                    alertController.announceStopped()
                }
                SafetyEffect.SendEmergencyAlert -> {
                    evidenceController.setEmergencyMode(true)
                }
                SafetyEffect.AnnounceCallingEmergency -> alertController.speak("Opening the emergency dialer. Confirm the call on your phone.")
                SafetyEffect.OpenEmergencyDialer -> SafetyAlertController.openDialer(this, trip.emergencyNumber)
            }
        }
        contacts.stage(snapshot.state)?.let { stage ->
            if (requestedStages.add(stage)) sendAutomaticAlert(stage)
        }
        val fast = shouldUseFastLocation(snapshot)
        if (nextLocationRetryAtMillis == null && fast != fastLocationMode) requestLocationUpdates(fast)
        val trackingChanged = stateChanged || lastPublishedGpsLoss != gpsHealthMonitor.signalLost ||
            lastPublishedContactEvidence != contacts.eligible
        val recording = recordingSuffix()
        if (trackingChanged || lastPublishedRecording != recording) {
            lastPublishedContactEvidence = contacts.eligible
            lastPublishedState = snapshot.state
            lastPublishedGpsLoss = gpsHealthMonitor.signalLost
            updateNotification(trip, snapshot.state, recording, recordingOnly = !trackingChanged)
        }
        if (snapshot.effects.isNotEmpty()) {
            snapshot.latestFix?.let { recordEvent(snapshot.state.name, it) }
        }
    }

    private fun shouldUseFastLocation(snapshot: SafetySnapshot): Boolean =
        manualSosActive || snapshot.state != SafetyState.ArmedOnRoute || fusion?.wantsFastFixes() == true ||
            independentGps?.suspecting == true

    private fun restoreIncidentEffects(trip: ActiveTripEntity, savedState: SafetyState, now: Long) {
        val machine = checkNotNull(stateMachine)
        val snapshot = machine.tick(now, moving = false)
        evidenceController.setEmergencyMode(snapshot.state == SafetyState.EmergencyEscalation)
        startEvidenceCapture(trip)
        if (snapshot.state != SafetyState.StoppedAfterAlarm) startAlarmRepeater()
        when (savedState) {
            SafetyState.ConfirmedDeviationAlarm -> {
                if (snapshot.state == savedState) alertController.speak("Please stop the car. Stop the car.")
            }
            SafetyState.FinalWarning, SafetyState.FinalStopVerification, SafetyState.EmergencyEscalation -> {
                if (snapshot.state == SafetyState.FinalWarning) {
                    speakFinalWarning()
                }
            }
            else -> Unit
        }
        applySnapshot(snapshot)
    }

    private fun restoreQueuedAlertChecks(trip: ActiveTripEntity) {
        restoreQueuedAlertCheck(trip, "emergency", manual = true)
        restoreQueuedAlertCheck(trip, "early_warning", manual = false)
        restoreQueuedAlertCheck(trip, "emergency", manual = false)
    }

    private fun restoreQueuedAlertCheck(trip: ActiveTripEntity, stage: String, manual: Boolean) {
        if (trip.queuedAlerts and AlertDeliveryWorker.alertFlag(stage, manual) != 0) {
            AlertDeliveryWorker.enqueueStatusCheck(this, trip.id, stage, manual)
        }
    }

    private fun speakFinalWarning() = alertController.speak(
        "Please stop the car now. The emergency dialer will open if the vehicle keeps moving.",
    )

    private fun startEvidenceCapture(trip: ActiveTripEntity) {
        if (trip.serverTripId == null) return
        if (ContextCompat.checkSelfPermission(this, Manifest.permission.CAMERA) == PackageManager.PERMISSION_GRANTED) {
            evidenceController.start(trip.id)
        } else {
            nextCameraRetryAtMillis = SystemClock.elapsedRealtime() + RetryDelayMillis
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
        if (trip.serverTripId == null) return
        val fix = latestFix
        lifecycleScope.launch {
            val savedTrip = statePersistenceMutex.withLock { container.database.dao().getTrip(trip.id) } ?: return@launch
            if (savedTrip.endedAtEpochMillis != null || contacts.stage(stateMachine?.snapshot?.state ?: return@launch) != stage) {
                requestedStages.remove(stage)
                return@launch
            }
            val flag = AlertDeliveryWorker.alertFlag(stage, manual = false)
            if ((savedTrip.submittedAlerts or savedTrip.unconfirmedAlerts) and flag != 0) return@launch
            requestedStages.awaitAutomaticEnqueue(stage) {
                AlertDeliveryWorker.enqueue(
                    this@TripTrackingService, trip.id, stage, fix?.point?.latitude ?: savedTrip.latestLatitude,
                    fix?.point?.longitude ?: savedTrip.latestLongitude,
                    locationAtMillis = fix?.recordedAtEpochMillis ?: savedTrip.latestFixAtEpochMillis,
                )
            }
        }
    }

    private fun observeManualSharing(trip: ActiveTripEntity) {
        lifecycleScope.launch {
            val activated = try {
                container.database.dao().observeActiveTrip().awaitManualSharing(trip)
            } catch (error: CancellationException) {
                throw error
            } catch (_: Exception) {
                Log.w(Tag, "Could not observe SOS sharing")
                return@launch
            }
            if (!activated) return@launch
            // Let a local send finish its existing first-fix handling before reconciling.
            startupMutex.withLock {
                if (manualSosActive || activeTrip?.id != trip.id) return@withLock
                manualSosActive = true
                openSosControls = true
                refreshSosNotification(trip)
            }
        }
    }

    private fun refreshSosNotification(trip: ActiveTripEntity) {
        try {
            stateMachine?.snapshot?.let { updateNotification(trip, it.state, recordingOnly = true) }
        } catch (error: CancellationException) {
            throw error
        } catch (_: RuntimeException) {
            Log.w(Tag, "Could not refresh SOS notification controls")
        }
    }

    private suspend fun sendManualAlert(trip: ActiveTripEntity, requestId: String, repeatConfirmed: Boolean) {
        if (trip.serverTripId == null) return
        val fix = latestFix
        val accepted = AlertDeliveryWorker.enqueueManualSos(this, trip.id, requestId, repeatConfirmed, fix)
        // A rejected or duplicate request must go through the controls without starting sharing.
        val refreshControls = !openSosControls
        openSosControls = true
        if (!accepted) {
            if (refreshControls && activeTrip != null) refreshSosNotification(trip)
            return
        }
        if (manualSosActive) return
        manualSosActive = true
        if (fix != null && lastHeartbeatAtMillis != fix.elapsedRealtimeMillis &&
            SystemClock.elapsedRealtime() - fix.elapsedRealtimeMillis <= MaximumCurrentFixAgeMillis
        ) {
            lastHeartbeatAtMillis = fix.elapsedRealtimeMillis
            recordEvent("LocationHeartbeat", fix)
        }
        stateMachine?.snapshot?.let {
            applySnapshot(it.copy(effects = emptySet()))
            if (activeTrip != null) updateNotification(trip, it.state)
        }
    }

    private fun recordEvent(type: String, fix: LocationFix) {
        val trip = activeTrip ?: return
        if (trip.serverTripId == null) return
        val event = SafetyEventEntity(
            id = UUID.randomUUID().toString(),
            tripId = trip.id,
            type = type,
            occurredAtEpochMillis = fix.recordedAtEpochMillis
                ?: (System.currentTimeMillis() - (SystemClock.elapsedRealtime() - fix.elapsedRealtimeMillis)),
            latitude = fix.point.latitude,
            longitude = fix.point.longitude,
            accuracyMetres = fix.accuracyMetres,
            speedMetresPerSecond = fix.speedMetresPerSecond,
            uploaded = false,
        )
        lifecycleScope.launch {
            container.database.dao().saveEvent(event)
            try {
                EventUploadWorker.enqueue(this@TripTrackingService, event.id)
            } catch (cancelled: CancellationException) {
                throw cancelled
            } catch (error: Exception) {
                Log.w(Tag, "Event stored for upload on next startup", error)
            }
        }
    }

    private fun recordTrackingFailure(message: String, error: Exception? = null) {
        Log.w(Tag, message, error)
        if (stateMachine?.snapshot?.state?.isIncident == true || manualSosActive) {
            latestFix?.let { recordEvent("TrackingFailure", it) }
        }
    }

    private fun updateNotification(
        trip: ActiveTripEntity,
        state: SafetyState,
        recording: String = recordingSuffix(),
        recordingOnly: Boolean = false,
    ) {
        val notification = trackingNotification(trip, state, recording, recordingOnly)
        getSystemService(NotificationManager::class.java).notify(NotificationId, notification)
        lastPublishedRecording = recording
    }

    private fun recordingSuffix() = when {
        !TripRecording.active -> ""
        TripRecording.error != null -> " · Recording issue"
        else -> " · Recording"
    }

    private fun trackingNotification(
        trip: ActiveTripEntity,
        state: SafetyState,
        recording: String = recordingSuffix(),
        recordingOnly: Boolean = false,
    ): android.app.Notification {
        val stateText = when (state) {
            SafetyState.ArmedOnRoute -> if (manualSosActive) "SOS location sharing active" else "Monitoring route to ${trip.destinationLabel}"
            SafetyState.SuspectedDeviation -> "Checking a possible route deviation"
            SafetyState.ConfirmedDeviationAlarm -> "Off route: asking driver to stop"
            SafetyState.FinalWarning -> "Final warning: asking driver to stop now"
            SafetyState.FinalStopVerification -> "Checking whether the vehicle stopped"
            SafetyState.EmergencyEscalation -> "Emergency escalation active"
            SafetyState.StoppedAfterAlarm -> "Vehicle stopped after alarm"
        }
        return alertController.notification(
            state = buildString {
                if (gpsHealthMonitor.signalLost) append("GPS signal lost. ")
                append(stateText)
                if (trip.serverTripId == null) append(" · SMS unavailable")
                else if (state.isIncident && !contacts.eligible) append(" · Automatic messages held")
                append(recording)
            },
            alarm = state.isIncident,
            recordingOnly = recordingOnly,
            emergencyNumber = trip.emergencyNumber,
            tripId = trip.id,
            manualSosActive = openSosControls,
            contactAlerts = trip.serverTripId != null,
        )
    }

    companion object {
        const val ActionStart = "com.routeguard.app.action.START"
        const val ActionCallNow = "com.routeguard.app.action.CALL_NOW"
        const val ActionSendAlertNow = "com.routeguard.app.action.SEND_ALERT_NOW"
        internal const val ExtraSosTripId = "sos_trip_id"
        internal const val ExtraSosRequestId = "sos_request_id"
        internal const val ExtraSosRepeatConfirmed = "sos_repeat_confirmed"
        private const val Tag = "TripTrackingService"
        private const val NotificationId = 7001
        internal const val TrackingFailureNotificationId = 7002
        private const val RetryDelayMillis = 5_000L
        private const val MaximumCurrentFixAgeMillis = 10_000L
    }
}
