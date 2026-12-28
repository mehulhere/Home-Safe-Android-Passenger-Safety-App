package com.routeguard.app.field

import java.util.TreeMap
import kotlin.math.*
import kotlinx.serialization.Serializable

internal data class ShadowVelocity(val eastMps: Double, val northMps: Double, val elapsedMs: Long)

@Serializable
internal data class ShadowSolution(
    val elapsedMs: Long,
    val receivedMs: Long,
    val dopplerSignals: Int,
    val phaseSignals: Int,
    val doppler: List<Double>?,
    val phase: List<Double>?,
    val status: String,
) {
    fun agreed(): ShadowVelocity? {
        if (doppler == null || phase == null || status != "agree") return null
        return ShadowVelocity((doppler[0] + phase[0]) / 2, (doppler[1] + phase[1]) / 2, elapsedMs)
    }
}

/** GPS L1 broadcast-only solution. Keep the two estimates separate until the agreement check.
 * Both velocities are centred on the interval between adjacent raw measurement epochs.
 */
internal class ShadowGnss(private val start: Long) {
    private val orbit = ShadowOrbit()
    private val anchors = TreeMap<Long, FieldReading>()
    private var altitude: Pair<Long, Double>? = null
    private data class Signal(
        val position: DoubleArray, val clock: Double, val rate: Double, val sigma: Double,
        val adr: Double?, val flags: Int, val adrSigma: Double?,
    )
    private var previous = emptyMap<Int, Signal>()
    private var lastTime = -1L
    private var lastClock = -1

    fun anchor(fix: FieldReading) {
        if (fix.accuracyMetres !in 0.0..50.0 || fix.measuredMs < 0) return
        anchors.putIfAbsent(fix.measuredMs, fix)
        // Bound storage even when raw epochs never arrive.
        if (anchors.size > 768) anchors.pollFirstEntry()
    }

    fun observe(s: ShadowSample): ShadowSolution? {
        s.navigation?.let { orbit.ingest(it, s.elapsedNs) }
        if (s.kind == "gps" && s.altitudeMetres != null && s.altitudeMetres in -500.0..9000.0 &&
            (s.verticalAccuracyMetres ?: 100.0) <= 50) altitude = s.elapsedNs to s.altitudeMetres
        val clock = s.clock ?: return null
        val now = (s.elapsedNs - start) / 1_000_000
        val received = (s.receivedNs - start) / 1_000_000
        val dt = (s.elapsedNs - lastTime) / 1e9
        val continuous = lastClock == clock.discontinuity && dt in .75..1.25
        val prior = if (continuous) previous else emptyMap()
        previous = emptyMap()
        lastTime = s.elapsedNs
        lastClock = clock.discontinuity
        val fix = anchors.floorEntry(now)?.value
        fun unavailable(reason: String) = ShadowSolution(now, received, 0, 0, null, null, reason)
        if (clock.elapsedNs == null || (clock.elapsedUncertaintyNs ?: 0.0) > 50e6) return unavailable("epoch_time")
        if (fix == null || now - fix.measuredMs !in 0..5_000) return unavailable("anchor")
        val lon = Math.toRadians(fix.longitude)
        val lat = Math.toRadians(fix.latitude)
        val h = altitude?.takeIf { s.elapsedNs - it.first in 0..10_000_000_000L }?.second ?: 0.0
        val n = 6378137.0 / sqrt(1 - .00669437999 * sin(lat).pow(2))
        val rx = doubleArrayOf((n+h)*cos(lat)*cos(lon), (n+h)*cos(lat)*sin(lon), (n*.99330562001+h)*sin(lat))
        val east = doubleArrayOf(-sin(lon), cos(lon), 0.0)
        val north = doubleArrayOf(-sin(lat)*cos(lon), -sin(lat)*sin(lon), cos(lat))
        val up = doubleArrayOf(cos(lat)*cos(lon), cos(lat)*sin(lon), sin(lat))
        fun distance(pos: DoubleArray) = sqrt((0..2).sumOf { (rx[it] - pos[it]).pow(2) })
        val next = mutableMapOf<Int, Signal>()
        val doppler = mutableListOf<VelocityRow>()
        val phase = mutableListOf<VelocityRow>()
        for (m in s.measurements) {
            if (m.constellation != 1 || m.svid in next || (m.cn0DbHz ?: 0.0) < 20 ||
                abs((m.carrierFrequencyHz ?: 0.0) - 1575.42e6) > 1e6 ||
                m.state and 1 == 0 || m.state and (8 or 16384) == 0 ||
                m.receivedSvTimeUncertaintyNs !in 0..1_000 || m.receivedSvTimeNs !in 0 until 604800000000000L
            ) continue
            val sigma = m.rateUncertaintyMps ?: continue
            val rate = m.rateMps ?: continue
            if (sigma <= 0 || sigma > 1 || abs(rate) > 5_000) continue
            val svTime = m.receivedSvTimeNs / 1e9
            val initial = orbit.state(m.svid, svTime, s.elapsedNs) ?: continue
            val sat = orbit.state(m.svid, svTime - initial.clockM / 299792458.0, s.elapsedNs) ?: continue
            val angle = 7.2921151467e-5 * distance(sat.ecef) / 299792458.0
            fun rotate(x: DoubleArray) = doubleArrayOf(x[0] + angle*x[1], x[1] - angle*x[0], x[2])
            val pos = rotate(sat.ecef)
            val range = distance(pos)
            val los = DoubleArray(3) { (rx[it] - pos[it]) / range }
            fun project(v: DoubleArray) = (0..2).sumOf { v[it] * los[it] }
            if (project(up) > -sin(Math.toRadians(10.0))) continue
            val valid = m.adrState and 7 == 1 && (m.adrUncertaintyMetres ?: 1.0) in 1e-8..0.2
            val current = Signal(pos, sat.clockM, rate + sat.driftMps + project(rotate(sat.velocity)), sigma,
                if (valid) m.adrMetres else null, m.adrState, m.adrUncertaintyMetres)
            next[m.svid] = current
            val old = prior[m.svid] ?: continue
            val row = doubleArrayOf(project(east), project(north), project(up), 1.0)
            doppler += VelocityRow(row, (current.rate + old.rate)/2, max(sigma, old.sigma))
            if (old.adr == null || current.adr == null || (old.flags xor current.flags) and 24 != 0) continue
            val change = current.adr - old.adr + current.clock - old.clock - (range - distance(old.position))
            phase += VelocityRow(row, change/dt, hypot(checkNotNull(old.adrSigma), checkNotNull(current.adrSigma))/dt)
        }
        previous = next
        val d = solveVelocity(doppler, .30)
        val p = solveVelocity(phase, .08)
        val reason = when {
            next.isEmpty() -> "no_usable_broadcast_signals"
            !continuous -> "clock_or_gap"
            d == null -> "doppler_unavailable"
            p == null -> "phase_unavailable"
            hypot(d[0] - p[0], d[1] - p[1]) > .8 -> "disagree"
            else -> "agree"
        }
        return ShadowSolution(if (continuous) now - (dt * 500).roundToLong() else now, received,
            doppler.size, phase.size, d, p, reason)
    }
}

internal data class VelocityRow(val direction: DoubleArray, val value: Double, val sigma: Double)

/** Four unknowns (east, north, up, common clock drift). Reject singular or inconsistent geometry. */
internal fun solveVelocity(rows: List<VelocityRow>, scale: Double): List<Double>? {
    if (rows.size < 5) return null
    val residual = DoubleArray(rows.size)
    val fit = DoubleArray(4)
    repeat(4) {
        val a = Array(4) { DoubleArray(5) }
        for ((index, row) in rows.withIndex()) {
            val weight = min(1.0, scale / max(1e-6, abs(residual[index]))) / max(scale / 3, row.sigma).pow(2)
            for (i in 0..3) {
                for (j in 0..3) a[i][j] += weight * row.direction[i] * row.direction[j]
                a[i][4] += weight * row.direction[i] * row.value
            }
        }
        val total = a[3][3]
        for (i in 0..3) {
            val pivot = (i..3).maxBy { abs(a[it][i]) }
            val row = a[pivot]
            if (abs(row[i]) < total * 1e-4) return null
            a[pivot] = a[i]
            a[i] = row
            val divisor = row[i]
            for (j in i..4) row[j] /= divisor
            for (k in 0..3) if (k != i) {
                val factor = a[k][i]
                for (j in i..4) a[k][j] -= factor * row[j]
            }
        }
        for (i in 0..3) fit[i] = a[i][4]
        rows.forEachIndexed { k, row -> residual[k] = row.value - (0..3).sumOf { row.direction[it] * fit[it] } }
    }
    if (fit.any { !it.isFinite() } || hypot(fit[0], fit[1]) > 100 || abs(fit[2]) > 25 ||
        residual.count { abs(it) <= 3 * scale } < max(5, (rows.size * .75).roundToInt())) return null
    return fit.take(3)
}
