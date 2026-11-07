package com.routeguard.app.core

import kotlin.math.max

data class GeoPoint(
    val latitude: Double,
    val longitude: Double,
)

data class LocationFix(
    val point: GeoPoint,
    val elapsedRealtimeMillis: Long,
    val accuracyMetres: Double,
    val speedMetresPerSecond: Double?,
    val ageMillis: Long,
)

enum class SafetyState {
    ArmedOnRoute,
    SuspectedDeviation,
    ConfirmedDeviationAlarm,
    FinalWarning,
    FinalStopVerification,
    EmergencyEscalation,
    StoppedAfterAlarm,
}

enum class SafetyEffect {
    StartAlarm,
    StartEvidenceCapture,
    SpeakStopRequest,
    StrongVibration,
    SendEarlyWarning,
    SpeakFinalWarning,
    AnnounceVehicleStopped,
    SendEmergencyAlert,
    AnnounceCallingEmergency,
    OpenEmergencyDialer,
}

data class SafetySnapshot(
    val state: SafetyState,
    val effects: Set<SafetyEffect> = emptySet(),
    val distanceFromRouteMetres: Double? = null,
    val corridorMetres: Double? = null,
    val latestFix: LocationFix? = null,
    val deviationStartedAtMillis: Long? = null,
    val alarmStartedAtMillis: Long? = null,
    val stoppedDurationMillis: Long = 0,
)

internal data class StopWindow(
    val startedAtMillis: Long,
    val latestAtMillis: Long,
) {
    val durationMillis: Long get() = max(0, latestAtMillis - startedAtMillis)
}

