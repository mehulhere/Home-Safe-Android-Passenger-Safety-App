package com.routeguard.app.field

import android.location.Location
import androidx.core.location.LocationCompat
import com.routeguard.app.core.AutomaticContactPolicy
import com.routeguard.app.core.SafetySnapshot
import com.routeguard.app.core.SafetyEffect
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.GpsHealthEvent
import com.routeguard.app.core.GpsHealthMonitor
import com.routeguard.app.core.LocationFix
import com.routeguard.app.core.SafetyState
import com.routeguard.app.core.SafetyStateMachine
import kotlinx.serialization.Serializable

@Serializable
internal data class FieldReading(
    val measuredMs: Long,
    val receivedMs: Long,
    val latitude: Double,
    val longitude: Double,
    val accuracyMetres: Double,
    val speedMetresPerSecond: Double?,
    val mock: Boolean,
    val bearingDegrees: Double? = null,
    val bearingAccuracyDegrees: Double? = null,
    val speedAccuracyMps: Double? = null,
    val provider: String? = null,
    val measuredNs: Long? = null,
    val receivedNs: Long? = null,
    val epochMs: Long? = null,
    val altitudeMetres: Double? = null,
    val verticalAccuracyMetres: Double? = null,
) {
    fun fix() = LocationFix(
        GeoPoint(latitude, longitude), measuredMs, accuracyMetres, speedMetresPerSecond, receivedMs - measuredMs,
    )
}

internal fun Location.fieldReading(startNs: Long, receivedNs: Long): FieldReading? {
    // Never persist a cached position from before consent. Keep inaccurate/stale fixes for replay.
    if (!hasAccuracy() || elapsedRealtimeNanos !in startNs..receivedNs ||
        latitude !in -90.0..90.0 || longitude !in -180.0..180.0 ||
        !accuracy.isFinite() || (hasSpeed() && !speed.isFinite())
    ) return null
    return FieldReading(
        (elapsedRealtimeNanos - startNs) / 1_000_000, (receivedNs - startNs) / 1_000_000,
        latitude, longitude, accuracy.toDouble(), if (hasSpeed()) speed.toDouble() else null,
        LocationCompat.isMock(this),
        if (hasBearing() && bearing.isFinite()) bearing.toDouble() else null,
        if (hasBearingAccuracy() && bearingAccuracyDegrees.isFinite()) bearingAccuracyDegrees.toDouble() else null,
        if (hasSpeedAccuracy() && speedAccuracyMetersPerSecond.isFinite()) speedAccuracyMetersPerSecond.toDouble() else null,
        provider, elapsedRealtimeNanos - startNs, receivedNs - startNs, time,
        altitude.takeIf { hasAltitude() && it.isFinite() },
        verticalAccuracyMeters.toDouble().takeIf { hasVerticalAccuracy() && it.isFinite() },
    )
}

@Serializable
internal data class FieldTrace(
    val durationMs: Long,
    val readings: List<FieldReading>,
    val schemaVersion: Int = 1,
)

@Serializable
internal data class FieldReport(
    val durationMs: Long,
    val samples: Int,
    val accepted: Int,
    val mock: Boolean,
    val outages: Int,
    val suspicions: Int,
    val alarmMs: Long?,
    val maxDistanceMetres: Double?,
    val earlyMs: Long? = null,
    val emergencyMs: Long? = null,
    val contactEligibleMs: Long? = null,
    val trialEarlyMs: Long? = null,
    val trialEmergencyMs: Long? = null,
)

@Serializable
internal data class FieldDecision(
    val elapsedMs: Long,
    val accepted: Boolean?,
    val state: String,
    val distanceMetres: Double?,
    val corridorMetres: Double?,
    val alongMetres: Double?,
    val lateralMetres: Double?,
    val ambiguous: Boolean,
    val travelEvidence: String,
    val detectorEffects: List<String>,
    val supportingFixes: Int,
    val contactEligible: Boolean,
    val eligibleStage: String?,
    val corridorMarginMetres: Double?,
    val distanceInAccuracyRadii: Double?,
    val suspicionAgeMs: Long?,
)

internal fun SafetySnapshot.decision(ms: Long, accepted: Boolean?, policy: AutomaticContactPolicy): FieldDecision {
    // A rejected callback still carries the previous trusted snapshot. Do not attribute
    // that old position or its confidence measurements to the rejected reading.
    val distance = distanceFromRouteMetres.takeUnless { accepted == false }
    val accuracy = latestFix?.accuracyMetres?.takeIf { it > 0.0 }
    val corridor = corridorMetres.takeUnless { accepted == false }
    return FieldDecision(
        ms, accepted, state.name, distance, corridor, alongMetres.takeIf { distance != null },
        lateralMetres.takeIf { distance != null }, distance != null && ambiguous,
        if (accepted == false) "Rejected" else travelEvidence.name,
        effects.map { it.name }, policy.supportingFixes, policy.eligible, policy.stage(state),
        if (distance != null && corridor != null) distance - corridor else null,
        if (distance != null && accuracy != null) (distance / accuracy).takeIf { it.isFinite() } else null,
        if (distance != null && latestFix != null && deviationStartedAtMillis != null)
            latestFix.elapsedRealtimeMillis - deviationStartedAtMillis else null,
    )
}

/** Replay only pure detector decisions. No effect is dispatched, including after confirmation. */
internal fun FieldTrace.replay(reference: List<GeoPoint>? = null, decision: (FieldDecision) -> Unit = {}, keepPoint: (GeoPoint) -> Unit = {}): FieldReport {
    require(schemaVersion == 1)
    if (readings.isEmpty()) return FieldReport(durationMs, 0, 0, false, 0, 0, null, null)
    // The reference has no expected route. Reuse the detector's fix eligibility/jump checks only.
    val detector = SafetyStateMachine(reference ?: listOf(readings.first().fix().point))
    val health = GpsHealthMonitor().apply { start(0) }
    var accepted = 0
    var outages = 0
    var suspicions = 0
    var maxDistance: Double? = null
    val trial = AutomaticContactPolicy()
    var early: Long? = null
    var emergency: Long? = null
    var qualified: Long? = null
    var trialEarly: Long? = null
    var trialEmergency: Long? = null
    fun emit(s: SafetySnapshot, time: Long, accepted: Boolean?) {
        if (reference == null) return
        if (SafetyEffect.SendEarlyWarning in s.effects && early == null) early = time
        if (SafetyEffect.SendEmergencyAlert in s.effects && emergency == null) emergency = time
        if (trial.eligible && qualified == null) qualified = time
        when (trial.stage(s.state)) {
            "early_warning" -> if (trialEarly == null) trialEarly = time
            "emergency" -> if (trialEmergency == null) trialEmergency = time
        }
        if (accepted != null || s.effects.isNotEmpty()) decision(s.decision(time, accepted, trial))
    }
    var tick = 1_000L
    fun advanceTo(time: Long) {
        while (tick <= time) {
            if (health.check(tick) == GpsHealthEvent.SignalLost) outages++
            val speed = detector.snapshot.latestFix?.speedMetresPerSecond ?: 0.0
            emit(detector.tick(tick, moving = !health.signalLost && speed >= 5.0 / 3.6), tick, null)
            tick += 1_000
        }
    }
    for (reading in readings) {
        advanceTo(reading.receivedMs)
        val fix = reading.fix()
        val previous = detector.snapshot
        val snapshot = detector.accept(fix)
        if (snapshot.latestFix === fix) trial.observe(snapshot)
        emit(snapshot, reading.receivedMs, snapshot.latestFix === fix)
        if (snapshot.latestFix !== fix) continue
        accepted++
        health.onAcceptedFix(fix.elapsedRealtimeMillis)
        keepPoint(fix.point)
        if (reference == null) continue
        if (snapshot.state == SafetyState.SuspectedDeviation &&
            previous.deviationStartedAtMillis != snapshot.deviationStartedAtMillis
        ) {
            suspicions++
        }
        snapshot.distanceFromRouteMetres?.let { maxDistance = maxOf(maxDistance ?: 0.0, it) }
    }
    advanceTo(durationMs)
    return FieldReport(
        durationMs, readings.size, accepted, readings.any { it.mock }, outages, suspicions,
        detector.snapshot.alarmStartedAtMillis.takeIf { reference != null }, maxDistance,
        early, emergency, qualified, trialEarly, trialEmergency,
    )
}
