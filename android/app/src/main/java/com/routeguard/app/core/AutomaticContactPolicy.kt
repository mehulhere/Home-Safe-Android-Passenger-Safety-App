package com.routeguard.app.core

import kotlin.math.abs

/** Trial rule applied only to automatic contact requests. The detector and its clock stay independent. */
class AutomaticContactPolicy(restoredEvidence: Boolean = false) {
    var eligible = restoredEvidence
        private set
    var supportingFixes = 0
        private set
    private var first: LocationFix? = null
    private var lastAt: Long? = null
    private var kind: TravelEvidence? = null

    // Only call on new accepted measurements. A stale callback, tick or service restart is not evidence.
    fun observe(snapshot: SafetySnapshot) {
        if (eligible) return
        val fix = snapshot.latestFix ?: return
        val alarm = snapshot.alarmStartedAtMillis ?: return
        val now = fix.elapsedRealtimeMillis
        if (now <= alarm || lastAt?.let { now <= it } == true) return
        val gap = lastAt?.let { now - it > 5_000 } == true
        lastAt = now
        val evidence = when {
            snapshot.state == SafetyState.StoppedAfterAlarm || fix.ageMillis > 3_000 ||
                fix.accuracyMetres > 25 || (fix.speedMetresPerSecond ?: Double.MAX_VALUE) < 5.0 / 3.6 -> null
            (snapshot.distanceFromRouteMetres ?: 0.0) >= maxOf(60.0, 3 * fix.accuracyMetres) -> TravelEvidence.None
            snapshot.ambiguous -> null
            snapshot.travelEvidence == TravelEvidence.Backtracking -> TravelEvidence.Backtracking
            snapshot.travelEvidence == TravelEvidence.Parallel &&
                abs(snapshot.lateralMetres ?: 0.0) >= maxOf(17.0, 1.6 * fix.accuracyMetres) -> TravelEvidence.Parallel
            else -> null
        }
        if (gap || evidence == null || evidence != kind) {
            supportingFixes = 0
            first = null
        }
        kind = evidence
        if (evidence == null) return
        val anchor = first ?: fix.also { first = it }
        supportingFixes++
        if (supportingFixes >= 3 && now - anchor.elapsedRealtimeMillis >= 5_000 &&
            RouteGeometry.haversineMetres(anchor.point, fix.point) >= maxOf(12.0, fix.accuracyMetres)
        ) eligible = true
    }

    /** Late proof releases only the current stage. Manual SOS never passes through this rule. */
    fun stage(state: SafetyState): String? = if (!eligible) null else when (state) {
        SafetyState.FinalWarning, SafetyState.FinalStopVerification -> "early_warning"
        SafetyState.EmergencyEscalation -> "emergency"
        else -> null
    }
}
