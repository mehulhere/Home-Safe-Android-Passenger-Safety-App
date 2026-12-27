package com.routeguard.app.field

import com.routeguard.app.core.AutomaticContactPolicy
import com.routeguard.app.core.SafetySnapshot
import com.routeguard.app.core.SafetyState
import com.routeguard.app.core.TravelEvidence
import kotlinx.serialization.Serializable

@Serializable
internal data class ShadowOutcome(
    val alarmMs: Long?,
    val earlyMs: Long?,
    val emergencyMs: Long?,
)

@Serializable
internal data class ShadowDecision(
    val elapsedMs: Long,
    val measuredMs: Long,
    val gps: ShadowOutcome,
    val rotation: ShadowOutcome,
    val motion: ShadowOutcome,
    val satellite: ShadowOutcome,
    val conservative: ShadowOutcome,
    val review: ShadowReview?,
    val sameSideFixes: Int,
    val evidence: Double,
    val gyroSamples: Int,
    val fourSecondPairs: Int,
    val regularCadence: Boolean,
    val rotationMatch: Double?,
    val quietTurn: Double?,
    val motionMargin: Double?,
    val satelliteSupportMs: Long?,
    val unavailable: List<String>,
    val version: String = "shared-drift-bounded-9fold-v2",
)

/**
 * Independent comparisons, not a replacement for an incident decision. GPS measures
 * the ten-second support screen alone. Other arms add one requirement each. There is
 * no alternate-road geometry or retrospective receiver risk on the phone, so neither
 * the joint / protect classifier nor the prior map veto can give exact margins.
 * The bounded arm declines only satellite additions proven negative over all completions.
 */
internal class ShadowScorer(models: ShadowModels? = null) {
    private val evaluator = FusionEvaluator(models)
    private val gps = CandidateClock()
    private val rotation = CandidateClock()
    private val motion = CandidateClock()
    private val satelliteClock = CandidateClock()
    private val conservative = CandidateClock()

    fun velocity(value: ShadowVelocity) = evaluator.velocity(value)

    fun score(
        reading: FieldReading,
        decision: FieldDecision,
        yawRadians: Double? = null,
        remainingMetres: Double? = null,
        satellite: ShadowVelocity? = null,
    ): ShadowDecision {
        satellite?.let(::velocity)
        val t = reading.measuredMs
        val frame = evaluator.evaluate(reading, decision.accepted == true, decision.lateralMetres,
            decision.ambiguous, yawRadians, remainingMetres)
        val (accepted, supported, verified, matched, margin, review, witness, count,
            evidence, satelliteSupport, missing) = frame
        fun result(clock: CandidateClock, gate: Boolean) =
            clock.observe(reading, decision, accepted, supported && gate)
        return ShadowDecision(
            reading.receivedMs, t, result(gps, true), result(rotation, matched),
            // Field variant of the positive review. This is one margin, not the two-score rule.
            result(motion, frame.motionSupported), result(satelliteClock, verified),
            result(conservative, verified && review?.verdict != "reject"), review,
            count, evidence, witness?.gyroCount ?: 0, witness?.fourSecondPairs ?: 0, witness?.regular == true,
            witness?.match, witness?.quiet, margin, satelliteSupport, missing,
        )
    }
}

/** Contact timing proxy on recorded callbacks, without any dispatch or stop-state inference. */
private class CandidateClock {
    private val contacts = AutomaticContactPolicy()
    private var alarm: Long? = null
    private var early: Long? = null
    private var emergency: Long? = null

    fun observe(fix: FieldReading, decision: FieldDecision, accepted: Boolean, trigger: Boolean): ShadowOutcome {
        val now = fix.receivedMs
        if (trigger && alarm == null) alarm = now
        val started = alarm
        if (started != null && accepted) {
            contacts.observe(
                SafetySnapshot(
                    state = SafetyState.ConfirmedDeviationAlarm,
                    latestFix = fix.fix(), alarmStartedAtMillis = started,
                    distanceFromRouteMetres = decision.distanceMetres, lateralMetres = decision.lateralMetres,
                    ambiguous = decision.ambiguous,
                    travelEvidence = TravelEvidence.entries.firstOrNull { it.name == decision.travelEvidence }
                        ?: TravelEvidence.None,
                ),
            )
            if (contacts.eligible) {
                val elapsed = now - started
                if (elapsed in 10_000 until 25_000 && early == null) early = now
                if (elapsed >= 25_000 && emergency == null) emergency = now
            }
        }
        return ShadowOutcome(alarm, early, emergency)
    }
}
