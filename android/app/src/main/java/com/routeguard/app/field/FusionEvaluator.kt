package com.routeguard.app.field

import kotlin.math.abs
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sign

/** A single measurement's evidence, before either live or simulated incident clocks.
 * No alarm timestamps participate in the decision. Two past successes on different
 * measurements must never be interpreted as simultaneous support.
 */
internal data class FusionEvidence(
    val accepted: Boolean,
    val supported: Boolean,
    val verified: Boolean,
    val matched: Boolean,
    val margin: Double?,
    val review: ShadowReview?,
    val witness: ShadowMotion?,
    val count: Int,
    val evidence: Double,
    val satelliteSupport: Long?,
    val missing: List<String>,
    val freshVelocity: Boolean,
) {
    val motionSupported get() = matched && margin != null && margin >= 3.0
    val corroborated get() = accepted && supported && verified && motionSupported &&
        review != null && review.verdict != "reject" && freshVelocity
}

/** One instance per stream. No reference to an alert service, persistence or contact policy. */
internal class FusionEvaluator(private val models: ShadowModels? = null) {
    private val samples = ArrayDeque<ShadowFix>()
    private val velocities = ArrayDeque<ShadowVelocity>()
    private var satelliteSupport: Long? = null
    private var satelliteSide = 0.0
    private var side = 0.0
    private var since = 0L
    private var count = 0
    private var evidence = 0.0
    /** Only screened, independent, phase and Doppler corroborated velocities enter this buffer. */
    fun velocity(value: ShadowVelocity) {
        if (value.elapsedMs < 0 || value.elapsedMs <= (velocities.lastOrNull()?.elapsedMs ?: -1) ||
            !value.eastMps.isFinite() || !value.northMps.isFinite()
        ) return
        velocities.addLast(value)
        while (velocities.size > 256 || value.elapsedMs - velocities.first().elapsedMs > 25_000) {
            velocities.removeFirst()
        }
    }

    fun invalidateSatellite() {
        velocities.clear()
        satelliteSupport = null
    }

    fun evaluate(
        reading: FieldReading,
        eligible: Boolean,
        lateral: Double?,
        ambiguous: Boolean,
        yawRadians: Double?,
        remainingMetres: Double?,
    ): FusionEvidence {
        val t = reading.measuredMs
        val previous = samples.lastOrNull()
        val accepted = eligible && lateral != null && lateral.isFinite() &&
            t > (previous?.time ?: -1) && reading.receivedMs - t in 0..10_000
        val missing = mutableListOf("alternate_road", "receiver_risk", "exact_joint_review", "exact_conservative_review", "prior_map_veto")
        var witness: ShadowMotion? = null
        var margins: ShadowMargins? = null
        var supported = false
        var verified = false
        if (accepted) {
            val gap = previous == null || t - previous.time > 5_000
            if (gap) {
                samples.clear()
                count = 0
                evidence = 0.0
                satelliteSupport = null
            }
            val current = ShadowFix(
                reading, checkNotNull(lateral), yawRadians?.takeIf { !gap && it.isFinite() }, remainingMetres,
            )
            samples.addLast(current)
            while (samples.size > 21 || t - samples.first().time > 20_400) samples.removeFirst()
            val d = abs(current.lateral)
            val acc = reading.accuracyMetres
            val good = acc > 0 && acc <= 20 && (current.speed ?: 0.0) >= 1.4 &&
                (remainingMetres == null || remainingMetres > 15) && !ambiguous
            if (good && d >= maxOf(8.0, 1.15 * acc)) {
                if (count == 0 || side != sign(current.lateral)) {
                    satelliteSupport = null
                    since = t
                    side = sign(current.lateral)
                    count = 0
                    evidence = 0.0
                }
                count++
                // The alternate-road bonus is unavailable on a single selected polyline.
                evidence = minOf(25.0, 0.94 * evidence + minOf(2.5, d / maxOf(6.0, acc) - 0.35))
                supported = t - since >= 10_000 && count >= 4 && evidence >= 8 && d >= maxOf(12.0, 1.6 * acc)
            } else {
                count = 0
                evidence = 0.0
                satelliteSupport = null
            }
            witness = shadowMotion(samples)
            margins = witness.features?.let { models?.margins(it) }
            if (count > 0 && satelliteCheck(current)) {
                satelliteSupport = t
                satelliteSide = side
            }
            verified = satelliteSupport?.let { t - it in 0..15_000 && satelliteSide == side } == true
            if (remainingMetres == null) missing.add("route_end")
            if (ambiguous) missing.add("unambiguous_projection")
            if (!witness.regular) missing.add("regular_cadence")
            if (witness.match == null) missing.add("rotation_coverage")
            if (witness.features == null) missing.add("motion_window")
            if (models == null) missing.add("motion_model")
        } else missing.add("accepted_projection")
        if (velocities.none { t - it.elapsedMs in 0..4_000 }) missing.add("raw_velocity")
        val margin = margins?.motion
        val review = witness?.quiet?.let { margins?.review(it) }
        val matched = (witness?.match ?: 0.0) > 0.12
        return FusionEvidence(accepted, supported, verified, matched, margin, review, witness, count,
            evidence, satelliteSupport, missing, velocities.any { t - it.elapsedMs in 0..2_000 })
    }

    /** revisit.cpp's 2 s lag and 4/7/10 s integration windows, with real elapsed times. */
    private fun satelliteCheck(current: ShadowFix): Boolean {
        if (velocities.size < 2) return false
        val end = near(current.time - 2_000) ?: return false
        if (end.lateral * current.lateral <= 0 || end.fix.accuracyMetres !in 0.0..10.0 ||
            (end.remaining != null && end.remaining <= 30)
        ) return false
        for (length in listOf(4_000, 7_000, 10_000)) {
            val start = near(end.time - length) ?: continue
            val rise = abs(end.lateral) - abs(start.lateral)
            if (abs(start.lateral) >= 6 || start.fix.accuracyMetres !in 0.0..10.0 ||
                rise < maxOf(8.0, 1.5 * maxOf(start.fix.accuracyMetres, end.fix.accuracyMetres))
            ) continue
            val displacement = integrate(start.time, end.time, current.time) ?: continue
            val a = start.fix
            val b = end.fix
            val east = Math.toRadians(Math.IEEEremainder(b.longitude - a.longitude, 360.0)) *
                6_371_000 * cos(Math.toRadians((a.latitude + b.latitude) / 2))
            val north = Math.toRadians(b.latitude - a.latitude) * 6_371_000
            if (hypot(east - displacement.first, north - displacement.second) < minOf(2.5, 0.2 * rise)) return true
        }
        return false
    }

    private fun near(time: Long) = samples.minByOrNull { abs(it.time - time) }?.takeIf { abs(it.time - time) <= 750 }

    // Require both endpoints to be bracketed and all intervening measurements to be present.
    private fun integrate(start: Long, end: Long, now: Long): Pair<Double, Double>? {
        var east = 0.0
        var north = 0.0
        var covered = 0L
        for (i in 1 until velocities.size) {
            val a = velocities[i - 1]
            val b = velocities[i]
            val from = maxOf(start, a.elapsedMs)
            val to = minOf(end, b.elapsedMs)
            if (to <= from) continue
            val dt = b.elapsedMs - a.elapsedMs
            if (dt > 1_500 || b.elapsedMs > now ||
                hypot(a.eastMps, a.northMps) < 1.4 || hypot(b.eastMps, b.northMps) < 1.4
            ) return null
            val fraction = ((from - a.elapsedMs) + (to - from) * 0.5) / dt
            val seconds = (to - from) / 1_000.0
            east += seconds * (a.eastMps + (b.eastMps - a.eastMps) * fraction)
            north += seconds * (a.northMps + (b.northMps - a.northMps) * fraction)
            covered += to - from
        }
        return if (covered == end - start) east to north else null
    }
}
