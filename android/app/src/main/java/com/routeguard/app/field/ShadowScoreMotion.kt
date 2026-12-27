package com.routeguard.app.field

import kotlin.math.abs
import kotlin.math.atan2
import kotlin.math.cos
import kotlin.math.hypot
import kotlin.math.sin

internal data class ShadowFix(
    val fix: FieldReading,
    val lateral: Double,
    val yaw: Double?, // signed world-up rotation since the previous accepted fix, in radians
    val remaining: Double?,
) {
    val time = fix.measuredMs
    val speed = fix.speedMetresPerSecond
    // Compass bearings increase clockwise. The witness uses counterclockwise angles.
    val course = fix.bearingDegrees?.let { -Math.toRadians(it) }
}

internal data class ShadowMotion(
    val match: Double?,
    val quiet: Double?,
    val gyroCount: Int,
    val fourSecondPairs: Int,
    val regular: Boolean,
    val features: FloatArray?,
)

/** Causal, trailing motion features, in the order of witness.py's four 19-column blocks.
 * No fork time, actual branch, development labels or post-decision samples are available.
 */
internal fun shadowMotion(samples: List<ShadowFix>): ShadowMotion {
    val last = samples.last().time
    val regular = samples.indices.all { i ->
        abs(last - samples[i].time - (samples.lastIndex - i) * 1_000L) <= 400 &&
            (i == 0 || samples[i].time - samples[i - 1].time in 600..1_400)
    }
    var gyroCount = 0
    var coveredMs = 0L
    for (i in 1..samples.lastIndex) {
        val s = samples[i]
        if (s.yaw != null && s.fix.accuracyMetres <= 25 && (s.speed ?: 0.0) >= 2 &&
            (s.remaining == null || s.remaining > 15)
        ) {
            gyroCount++
            coveredMs += s.time - samples[i - 1].time
        }
    }
    val x = FloatArray(76)
    var match = 0.0
    var quiet = 0.0
    for ((block, seconds) in listOf(2, 4, 7, 10).withIndex()) {
        val f = DoubleArray(19)
        var maxCourse = -1.0
        var maxRise = Double.NEGATIVE_INFINITY
        for (end in 1..samples.lastIndex) {
            val b = samples[end]
            // At sparse service cadence use measured duration only for the rotation
            // comparison. Never repeat a fix to manufacture 1 Hz model inputs.
            val start = if (regular) end - seconds else {
                val target = b.time - seconds * 1_000L
                (0 until end).minByOrNull { abs(samples[it].time - target) }
                    ?.takeIf { abs(samples[it].time - target) <= 750 } ?: continue
            }
            if (start < 0) continue
            val a = samples[start]
            if ((a.speed ?: 0.0) <= 2 || (b.speed ?: 0.0) <= 2 || a.course == null || b.course == null) continue
            if ((start + 1..end).any { samples[it].yaw == null }) continue
            val course = wrap(b.course - a.course)
            var yaw = 0.0
            var dx = 0.0
            var dy = 0.0
            for (i in start + 1..end) {
                val p = samples[i]
                yaw += checkNotNull(p.yaw)
                if (!regular) continue
                // Trapezoidal integral of the velocity difference. The initial
                // difference is zero because heading is anchored at the first fix.
                val v = (p.speed ?: continue) * (if (i == end) 0.5 else 1.0)
                val measured = p.course ?: continue
                dx += v * (cos(a.course + yaw) - cos(measured))
                dy += v * (sin(a.course + yaw) - sin(measured))
            }
            yaw = wrap(yaw)
            val amplitude = abs(course)
            val turn = abs(yaw)
            val error = abs(wrap(course - yaw))
            val agreement = minOf(amplitude, turn) * maxOf(0.0, 1 - error / 0.12)
            val unmatched = amplitude * maxOf(0.0, 1 - turn / 0.06)
            val diff = hypot(dx, dy)
            f[0]++
            f[1] = maxOf(f[1], amplitude)
            f[2] = maxOf(f[2], turn)
            f[3] = maxOf(f[3], error)
            f[4] += error
            f[5] = maxOf(f[5], agreement)
            f[6] = maxOf(f[6], unmatched)
            f[7] = maxOf(f[7], diff)
            f[8] += diff
            if (amplitude > maxCourse) {
                maxCourse = amplitude
                f[9] = error
                f[10] = yaw * kotlin.math.sign(course)
                f[11] = diff
            }
            val rise = abs(b.lateral) - abs(a.lateral)
            if (rise > maxRise) {
                maxRise = rise
                f[12] = rise
                f[13] = diff
                f[14] = error
                f[15] = turn
            }
            f[16] += agreement
            if (amplitude > 0.10 && error < 0.055) f[17]++
            if (amplitude > 0.12 && turn < 0.045) f[18]++
        }
        match = maxOf(match, f[5])
        quiet = maxOf(quiet, f[6])
        for (i in listOf(4, 8, 16, 17, 18)) f[i] /= maxOf(1.0, f[0])
        f.forEachIndexed { i, value -> x[19 * block + i] = value.toFloat() }
    }
    val fourSecondPairs = x[19].toInt()
    val available = fourSecondPairs >= 4 && (if (regular) gyroCount >= 8 else coveredMs >= 8_000)
    val complete = regular && available && samples.size == 21 && samples.all { it.course != null && it.speed != null }
    return ShadowMotion(
        match.takeIf { available }, quiet.takeIf { available }, gyroCount, fourSecondPairs, regular,
        x.takeIf { complete && x.all { value -> value.isFinite() } },
    )
}

private fun wrap(angle: Double) = atan2(sin(angle), cos(angle))
