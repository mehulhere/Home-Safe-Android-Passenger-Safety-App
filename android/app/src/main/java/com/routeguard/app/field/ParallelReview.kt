package com.routeguard.app.field

import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.RouteIndex
import kotlin.math.*
import kotlinx.serialization.Serializable

/** A counterfactual assessment only. It owns no incident, UI, network or alert callbacks. */
@Serializable
internal data class ReviewEvent(
    val measuredMs: Long,
    val verdict: String,
    val margin: Double? = null,
    val evidence: String? = null,
    val version: String = "rolling-track-120-v1",
)

internal class ParallelReview(
    private val route: List<GeoPoint>,
    private val score: (Array<DoubleArray>) -> Double,
) {
    private val index = RouteIndex(route)
    private data class Row(
        val time: Long, val lateral: Double, val along: Double, val heading: Double,
        val transverse: Double, val yaw: Double, val accuracy: Double, val point: GeoPoint,
        var sat: Double = Double.NaN,
        var satelliteTime: Long? = null,
    ) {
        fun features() = doubleArrayOf(lateral, transverse, yaw, accuracy, sat)
    }
    private val rows = ArrayDeque<Row>()
    private val velocities = ArrayDeque<ShadowVelocity>()
    private var anchor: GeoPoint? = null
    private var previous: ShadowVelocity? = null
    private var peak = 0.0
    private var invalid = false
    private var start: Long? = null
    private var proposal: Row? = null
    private var onRoute = 0
    private var checked = false
    var finished = false
        private set

    fun velocity(v: ShadowVelocity) {
        if (finished || v.elapsedMs <= (velocities.lastOrNull()?.elapsedMs ?: -1L)) return
        velocities.addLast(v)
        if (velocities.size > 12) velocities.removeFirst()
    }

    private fun advance(row: Row): Boolean {
        val v = velocities.minByOrNull { abs(it.elapsedMs - row.time) } ?: return false
        if (abs(v.elapsedMs - row.time) > 550 || v.elapsedMs <= (previous?.elapsedMs ?: -1L)) return false
        row.satelliteTime = v.elapsedMs
        row.sat = cos(row.heading) * v.northMps - sin(row.heading) * v.eastMps
        val prior = previous
        if (prior == null) {
            if (row.time - checkNotNull(start) > 10_000 || row.accuracy > 10) return false
            val p = index.nearest(row.point, row.accuracy)
            if (p.ambiguous || p.distance > 6) return false
            val a = route[p.segment]
            val b = route[p.segment + 1]
            anchor = GeoPoint(a.latitude + (b.latitude-a.latitude)*p.fraction,
                a.longitude + Math.IEEEremainder(b.longitude-a.longitude, 360.0)*p.fraction)
        } else {
            val dt = (v.elapsedMs - prior.elapsedMs) / 1000.0
            if (dt !in 0.5..3.25) invalid = true
            val a = checkNotNull(anchor)
            val scale = cos(Math.toRadians(a.latitude))
            if (abs(scale) < .001) { invalid = true; return false }
            anchor = GeoPoint(a.latitude + Math.toDegrees((v.northMps+prior.northMps)*dt/12_742_000),
                Math.IEEEremainder(a.longitude + Math.toDegrees((v.eastMps+prior.eastMps)*dt/(12_742_000*scale)), 360.0))
        }
        previous = v
        val track = index.nearest(checkNotNull(anchor), 3.0)
        peak = max(peak, track.distance)
        return !invalid && peak <= 6 && !track.ambiguous &&
            abs(track.lateral-row.lateral) >= 12 && abs(track.along-row.along) <= 10
    }

    private fun complete(time: Long, verdict: String, reason: String, margin: Double? = null): ReviewEvent {
        finished = true
        return ReviewEvent(time, verdict, margin, reason)
    }

    fun fix(r: FieldReading, yaw: Double?, parallelAlarm: Boolean, competingAlarm: Boolean = false): ReviewEvent? {
        if (finished) return null
        val t = r.measuredMs
        if (start == null) start = t
        val active = proposal
        if (competingAlarm) return complete(t, "keep", "independent_evidence")
        if (route.size < 2 || r.speedMetresPerSecond == null || r.bearingDegrees == null ||
            r.receivedMs - t !in 0..3000 || r.accuracyMetres !in 0.0..20.0) {
            rows.clear()
            return if (parallelAlarm || active != null) complete(t, "keep", "missing_fix") else null
        }
        val point = GeoPoint(r.latitude, r.longitude)
        val p = index.nearest(point, r.accuracyMetres)
        val prev = rows.lastOrNull()
        if (p.ambiguous || (prev != null && t-prev.time !in 700..1300)) {
            rows.clear()
            if (parallelAlarm || active != null) return complete(t, "keep", "gap_or_ambiguity")
            if (p.ambiguous) return null
        }
        val a = route[max(0,p.segment-1)]
        val b = route[min(route.lastIndex,p.segment+2)]
        val heading = atan2(b.latitude-a.latitude, Math.IEEEremainder(b.longitude-a.longitude,360.0)*cos(Math.toRadians(point.latitude)))
        val row = Row(t,p.lateral,p.along,heading,
            r.speedMetresPerSecond * sin(Math.toRadians(90-r.bearingDegrees)-heading),
            if (yaw == null || rows.isEmpty()) Double.NaN else Math.IEEEremainder(yaw-heading+rows.last().heading,2*PI),
            r.accuracyMetres,point)
        rows.addLast(row)
        if (rows.size > 61) rows.removeFirst()
        val corroborated = rows.size >= 3 && advance(rows[rows.lastIndex-2])
        if (active == null) {
            if (!parallelAlarm) return null
            if (rows.size != 61 || t-rows.first().time !in 58_000..62_000 || abs(p.lateral) >= 30)
                return complete(t, "keep", "history")
            val margin = score(Array(61) { rows[it].features() })
            if (!margin.isFinite()) return complete(t, "keep", "model")
            if (!corroborated || margin <= RollingMotion.THRESHOLD)
                return complete(t, "keep", if (!corroborated) "track" else "motion", margin)
            proposal = row
            return ReviewEvent(t, "review", margin, "position_conflict")
        }
        val elapsed = t-active.time
        if (elapsed >= 120_000) return complete(t, "keep", "deadline")
        if (abs(row.lateral) >= 30 || abs(row.lateral) >= abs(active.lateral)+8 ||
            row.lateral * sign(active.lateral) < -8 || (!checked && abs(row.lateral-active.lateral) >= 8))
            return complete(t, "keep", "changed_position")
        onRoute = if (p.distance <= 8) onRoute + 1 else 0
        if (!checked && elapsed >= 9_500) {
            val followUp = rows.dropWhile { it !== active }
            if (followUp.size >= 11) {
                if (!fresh(followUp)) return complete(t, "keep", "fresh_evidence")
                checked = true
            }
        }
        if (!checked && elapsed >= 11_000) return complete(t, "keep", "irregular_timing")
        return if (checked && onRoute >= 3) complete(t, "would_clear", "returned") else null
    }

    private fun fresh(samples: List<Row>): Boolean {
        var yaw = 0.0
        var displacement = 0.0
        for ((i,row) in samples.withIndex()) {
            if (abs(row.lateral-samples.first().lateral)>4 || row.accuracy>10 || abs(row.transverse)>1.5) return false
            if (i == 0) continue
            yaw += row.yaw
            if (!yaw.isFinite() || abs(yaw)>Math.toRadians(6.0)) return false
            // Velocity matching trails the latest fix by two rows.
            if (i <= samples.lastIndex - 2) {
                val prior = samples[i-1]
                val time = row.satelliteTime ?: return false
                val dt = (time - (prior.satelliteTime ?: return false)) / 1000.0
                displacement += .5*(row.sat+prior.sat)*dt
                if (!displacement.isFinite() || abs(displacement)>2) return false
            }
        }
        return true
    }
}
