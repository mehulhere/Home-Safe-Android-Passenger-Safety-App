package com.routeguard.app.core

import kotlin.math.abs
import kotlin.math.max

/** Independent evidence for deviations that can remain inside the ordinary route corridor. */
internal class RouteProgress {
    private data class Sample(val fix: LocationFix, val projection: RouteProjection)

    private val history = ArrayDeque<Sample>(WindowSize + LeadIn)
    private var lastFixAt: Long? = null
    private var stoppedLateral: Double? = null
    private var biasAtRest: Double? = null

    var evidence = TravelEvidence.None
        private set

    fun observe(fix: LocationFix, projection: RouteProjection): Boolean {
        val previousTime = lastFixAt
        lastFixAt = fix.elapsedRealtimeMillis
        if (previousTime != null && fix.elapsedRealtimeMillis - previousTime !in 1..MaximumGapMillis) {
            history.clear()
            stoppedLateral = null
            biasAtRest = null
        }
        observeStationaryBias(fix, projection)
        if (fix.accuracyMetres > MaximumDirectionAccuracy ||
            (fix.speedMetresPerSecond != null && fix.speedMetresPerSecond < StopSpeedMetresPerSecond) ||
            projection.distance > MaximumOffsetMetres
        ) {
            history.clear()
            evidence = TravelEvidence.None
            return false
        }

        val latest = history.lastOrNull()
        if (latest != null && fix.elapsedRealtimeMillis - latest.fix.elapsedRealtimeMillis < SampleSpacingMillis) {
            // Recheck existing contact evidence with this endpoint replacing the last sample.
            // A burst must neither add detector samples nor start a new confirmation.
            if (evidence != TravelEvidence.None) {
                val check = RouteProgress()
                check.history.addAll(history.dropLast(1))
                if (check.sample(fix, projection) != evidence) evidence = TravelEvidence.None
            }
            return false
        }
        evidence = sample(fix, projection)
        return evidence != TravelEvidence.None
    }

    private fun sample(fix: LocationFix, projection: RouteProjection): TravelEvidence {
        val previous = history.lastOrNull()
        if (previous != null) {
            val travel = RouteGeometry.haversineMetres(previous.fix.point, fix.point)
            val change = abs(projection.along - previous.projection.along)
            // At crossings the nearest segment can jump to a distant part of the same itinerary.
            if (change > 2 * travel + 30.0) history.clear()
        }
        if (history.size == WindowSize + LeadIn) history.removeFirst()
        history.addLast(Sample(fix, projection))
        return when {
            backtracking() -> TravelEvidence.Backtracking
            parallelTravel() -> TravelEvidence.Parallel
            else -> TravelEvidence.None
        }
    }

    private fun backtracking(): Boolean {
        val latest = history.last()
        var reverseSteps = 0
        var retreatMetres = 0.0
        var worstAccuracy = latest.fix.accuracyMetres
        for (i in history.lastIndex downTo 1) {
            val current = history[i].projection
            val earlier = history[i - 1]
            // On an out-and-back road the opposite direction can also be part of the plan.
            if (current.ambiguous || earlier.projection.ambiguous) return false
            worstAccuracy = max(worstAccuracy, earlier.fix.accuracyMetres)
            val retreat = earlier.projection.along - current.along
            if (retreat < -max(MaximumForwardJitterMetres, worstAccuracy)) return false
            if (retreat > MinimumStepMetres) reverseSteps++
            // One bad along-road fix must not supply most of the required movement.
            retreatMetres += retreat.coerceAtMost(MinimumRetreatMetres / 3)
            // A long retreat can be distinguished even when the GPS radius exceeds a lane.
            val noisy = worstAccuracy > MaximumSideAccuracy
            val duration = latest.fix.elapsedRealtimeMillis - earlier.fix.elapsedRealtimeMillis
            if (reverseSteps >= (if (noisy) 6 else MinimumReverseSteps) &&
                duration >= (if (noisy) 20_000L else MinimumReverseMillis) &&
                retreatMetres >= max(MinimumRetreatMetres, worstAccuracy * 7)
            ) return true
        }
        return false
    }

    // A position shift observed between stopped fixes is weak evidence of a lane change.
    // Remember only the conflicting offset, never stopped fixes as evidence of movement.
    private fun observeStationaryBias(fix: LocationFix, projection: RouteProjection) {
        val lateral = projection.lateral
        val prior = stoppedLateral
        val stopped = fix.speedMetresPerSecond?.let { it < StopSpeedMetresPerSecond } == true
        stoppedLateral = if (stopped && !projection.ambiguous && fix.accuracyMetres <= MaximumDirectionAccuracy) lateral else null
        if (projection.ambiguous || projection.distance > MaximumOffsetMetres ||
            fix.accuracyMetres > MaximumDirectionAccuracy || abs(lateral) > MaximumBiasRadii * fix.accuracyMetres
        ) {
            biasAtRest = null
            return
        }
        if (stopped && prior != null && abs(prior) <= NearCentreMetres &&
            abs(lateral - prior) > MinimumSideJumpMetres
        ) biasAtRest = lateral
        val bias = biasAtRest ?: return
        if (abs(lateral - bias) > MaximumBiasSpreadMetres) biasAtRest = null
    }

    private fun parallelTravel(): Boolean {
        if (history.size < WindowSize) return false
        // Let a full moving history provide independent confirmation.
        if (biasAtRest != null) {
            if (history.size < WindowSize + LeadIn) return false
            biasAtRest = null
        }
        val start = history.size - WindowSize
        val latest = history.last().projection
        if (abs(latest.lateral) < MinimumSideMetres ||
            latest.along - history[start].projection.along < MinimumProgressMetres ||
            latest.along - history[history.lastIndex - 4].projection.along < MinimumRecentProgressMetres
        ) return false

        // Require a consistent side of the road, even through bends. Cap each contribution so
        // a few severe position errors cannot dominate the mean. Noisy fixes need a wider margin.
        val side = if (latest.lateral > 0) 1 else -1
        if ((start until history.size).any { history[it].fix.accuracyMetres > MaximumSideAccuracy }) {
            return sustainedSideChange(side)
        }
        var sameSide = 0
        var offset = 0.0
        var accuracy = 0.0
        for (i in start until history.size) {
            val sample = history[i]
            val lateral = side * sample.projection.lateral
            if (lateral >= MinimumSideMetres) sameSide++
            offset += lateral.coerceIn(-OffsetCapMetres, OffsetCapMetres)
            accuracy += sample.fix.accuracyMetres
        }
        if (sameSide < MinimumSideReadings) return false
        if (isLikelySidewaysBias(side)) return false
        val mean = offset / WindowSize
        if (mean >= 17.0) return true
        // A smaller offset needs a change from the vehicle's earlier lane position.
        if (start < LeadIn || mean < max(MinimumMeanOffsetMetres, accuracy / WindowSize + RoadMarginMetres)) {
            return false
        }
        var prior = 0.0
        for (i in 0 until start) {
            if (history[i].fix.accuracyMetres > MaximumSideAccuracy) return false
            prior += side * history[i].projection.lateral
        }
        return mean - prior / start >= 13.0
    }

    // Under moderate uncertainty a steady offset alone is weak evidence. Compare
    // stable positions before and after a lateral move on one unambiguous leg.
    private fun sustainedSideChange(side: Int): Boolean {
        if (history.size < WindowSize + LeadIn) return false
        val latest = history.last().projection
        val start = history.size - MinimumSideReadings
        if (latest.along - history[start].projection.along < MinimumProgressMetres) return false

        var before = 0.0
        var after = 0.0
        var radius = 0.0
        for (i in history.indices) {
            val sample = history[i]
            if (sample.projection.ambiguous || sample.fix.accuracyMetres > MaximumShiftAccuracy) return false
            val offset = side * sample.projection.lateral
            if (i < BaselineReadings) before += offset
            if (i >= start) {
                if (offset < MinimumSideMetres) return false
                after += offset.coerceAtMost(OffsetCapMetres)
                radius += sample.fix.accuracyMetres
            }
        }
        before /= BaselineReadings
        after /= MinimumSideReadings
        radius /= MinimumSideReadings
        if (abs(before) > NearCentreMetres || after < max(MinimumShiftMetres, radius + RoadMarginMetres) ||
            after - before < max(MinimumShiftMetres, radius)
        ) return false
        // A step between two plateaus is also consistent with a receiver bias.
        // Require an intermediate position in the middle half of the transition.
        val delta = after - before
        var sawTransition = false
        for (i in history.indices) {
            val offset = side * history[i].projection.lateral
            val centre = when {
                i < BaselineReadings -> before
                i >= start -> after
                else -> {
                    if (offset - before in delta * 0.25..delta * 0.75) sawTransition = true
                    continue
                }
            }
            if (abs(offset - centre) > NearCentreMetres) return false
        }
        // Check each phase separately. Stable readings after the shift must not
        // hide a conflict or missing speed while the position was changing.
        return sawTransition &&
            consistentProgress(0, BaselineReadings - 1) &&
            consistentProgress(BaselineReadings - 1, start) &&
            consistentProgress(start, history.lastIndex)
    }

    private fun consistentProgress(first: Int, last: Int): Boolean {
        var checks = 0
        var error = 0.0
        var drift = 0.0
        for (i in first + 1..last) {
            val a = history[i - 1]
            val b = history[i]
            val seconds = (b.fix.elapsedRealtimeMillis - a.fix.elapsedRealtimeMillis) / 1_000.0
            val change = abs(b.projection.lateral - a.projection.lateral)
            if (change > minOf(MinimumSideJumpMetres, MinimumSideJumpMps * seconds)) return false
            val from = a.fix.speedMetresPerSecond ?: continue
            val to = b.fix.speedMetresPerSecond ?: continue
            val residual = b.projection.along - a.projection.along - (from + to) * 0.5 * seconds
            val mismatch = abs(residual) / seconds
            if (mismatch > MaximumSpeedErrorMps) return false
            drift += residual
            error += mismatch
            checks++
        }
        // Require two-thirds speed coverage and limit both scatter and systematic drift.
        return checks * 3 >= 2 * (last - first) &&
            error <= MaximumMeanSpeedErrorMps * checks && abs(drift) <= RoadMarginMetres
    }

    // One sideways jump followed by a near-fixed offset can be a GPS bias.
    // Require a full run of tightly clustered readings before discounting it.
    // As the jump leaves this bounded history the usual fallback still applies.
    private fun isLikelySidewaysBias(side: Int): Boolean {
        val latest = side * history.last().projection.lateral
        for (i in history.lastIndex downTo 1) {
            val current = history[i]
            val offset = side * current.projection.lateral
            val radius = current.fix.accuracyMetres
            if (
                abs(offset - latest) > minOf(MaximumBiasSpreadMetres, radius / 3) ||
                offset > MaximumBiasRadii * radius
            ) return false
            val previous = history[i - 1]
            val prior = side * previous.projection.lateral
            if (abs(prior) > NearCentreMetres) continue
            val seconds = (current.fix.elapsedRealtimeMillis - previous.fix.elapsedRealtimeMillis) / 1_000.0
            return history.size - i >= MinimumSideReadings &&
                offset - prior > max(MinimumSideJumpMetres, MinimumSideJumpMps * seconds)
        }
        return false
    }

    private companion object {
        const val MinimumShiftMetres = 15.0
        const val MaximumSpeedErrorMps = 2.0
        const val MaximumMeanSpeedErrorMps = 0.5
        const val MaximumShiftAccuracy = 20.0
        const val BaselineReadings = 5
        const val NearCentreMetres = 6.0
        const val MinimumSideJumpMetres = 12.0
        const val MinimumSideJumpMps = 3.5
        const val MaximumBiasSpreadMetres = 3.0
        const val MaximumBiasRadii = 2.25
        const val MaximumGapMillis = 5_000L
        const val SampleSpacingMillis = 2_500L
        const val MaximumDirectionAccuracy = 30.0
        const val MaximumSideAccuracy = 13.0
        const val StopSpeedMetresPerSecond = 5.0 / 3.6
        const val MaximumOffsetMetres = 40.0
        const val MaximumForwardJitterMetres = 12.0
        const val MinimumStepMetres = 3.0
        const val MinimumReverseSteps = 4
        const val MinimumReverseMillis = 12_000L
        const val MinimumRetreatMetres = 90.0
        const val WindowSize = 14
        const val LeadIn = 7
        const val MinimumProgressMetres = 120.0
        const val MinimumRecentProgressMetres = 30.0
        const val MinimumSideMetres = 8.0
        const val MinimumSideReadings = 11
        const val OffsetCapMetres = 24.0
        const val MinimumMeanOffsetMetres = 13.5
        const val RoadMarginMetres = 3.0
    }
}
