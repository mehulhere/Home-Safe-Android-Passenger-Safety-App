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
    val recordedAtEpochMillis: Long? = null,
)

enum class SafetyState {
    ArmedOnRoute,
    SuspectedDeviation,
    ConfirmedDeviationAlarm,
    FinalWarning,
    FinalStopVerification,
    EmergencyEscalation,
    StoppedAfterAlarm;

    val isIncident: Boolean get() = this != ArmedOnRoute && this != SuspectedDeviation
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

enum class TravelEvidence { None, Backtracking, Parallel }

data class SafetySnapshot(
    val state: SafetyState,
    val effects: Set<SafetyEffect> = emptySet(),
    val distanceFromRouteMetres: Double? = null,
    val corridorMetres: Double? = null,
    val latestFix: LocationFix? = null,
    val deviationStartedAtMillis: Long? = null,
    val alarmStartedAtMillis: Long? = null,
    val stoppedDurationMillis: Long = 0,
    val alongMetres: Double? = null,
    val lateralMetres: Double? = null,
    val ambiguous: Boolean = false,
    val travelEvidence: TravelEvidence = TravelEvidence.None,
)

internal data class StopWindow(
    val startedAtMillis: Long,
    val latestAtMillis: Long,
) {
    val durationMillis: Long get() = max(0, latestAtMillis - startedAtMillis)
}

