package com.routeguard.app.core

/**
 * Preserve a separate sparse route history when fusion requests dense callbacks. The live
 * machine alone owns incident state. A secondary alarm must refer to its current trusted fix.
 */
internal class IndependentGps(private val route: List<GeoPoint>) {
    private var sparse = SafetyStateMachine(route)
    val suspecting get() = sparse.snapshot.state == SafetyState.SuspectedDeviation
    private var next = Long.MIN_VALUE

    fun observe(live: SafetyStateMachine, fix: LocationFix, now: Long): SafetySnapshot {
        val primary = live.snapshot
        if (primary.state.isIncident || primary.latestFix !== fix) return primary
        val time = fix.elapsedRealtimeMillis
        if (sparse.snapshot.state == SafetyState.ArmedOnRoute && next != Long.MIN_VALUE && time < next - 150L) return primary
        val other = sparse.accept(fix)
        if (other.latestFix !== fix) return primary
        // Align to a rolling three-second cadence with a small tolerance for callback jitter.
        if (next == Long.MIN_VALUE || time - next > 750) next = time + 3_000L
        else if (time >= next - 150L) next += 3_000L
        if (!other.state.isIncident) return primary
        val result = live.confirmFusion(fix, now)
        // Never carry a rejected, stale or ambiguous alarm into an unrelated later fix.
        if (result == null) reset()
        return result ?: primary
    }

    fun reset() {
        sparse = SafetyStateMachine(route)
        next = Long.MIN_VALUE
    }
}
