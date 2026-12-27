package com.routeguard.app.field

import android.content.Context
import android.location.Location
import android.os.SystemClock
import com.routeguard.app.core.LocationFix
import com.routeguard.app.core.RouteGeometry
import com.routeguard.app.core.SafetySnapshot
import com.routeguard.app.core.SafetyEffect
import com.routeguard.app.core.TravelEvidence
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch

/**
 * One RAM-only consumer for a protected trip. This never opens the recording archive, observes
 * simulated alarm clocks, or owns any safety action. Dropped input disables this supplement
 * instead of allowing an incomplete feature history to make a live decision.
 */
internal class LiveFusion(
    context: Context,
    scope: CoroutineScope,
    plan: String,
    private val confirmed: (LocationFix) -> Unit,
) : AutoCloseable {
    private val startNs = SystemClock.elapsedRealtimeNanos()
    private sealed interface Input
    private data class Sensor(val sample: ShadowSample) : Input
    private data class Fix(val reading: FieldReading, val snapshot: SafetySnapshot) : Input
    private val events = Channel<Input>(512)
    @Volatile private var stopped = false
    @Volatile private var denseUntil = 0L

    private val worker = scope.launch(Dispatchers.Default) {
        try {
            val models = context.assets.open("shadow/witness.bin").use { ShadowModels.load(it) }
            val route = RouteGeometry.decodePolyline(plan)
            val length = route.zipWithNext().sumOf { (a, b) -> RouteGeometry.haversineMetres(a, b) }
            val evaluator = FusionEvaluator(models)
            // Loading an optional comparison model must never disable the live evaluator.
            var review = if (route.size > 1) ParallelReview(route) { window ->
                context.assets.open("shadow/rolling.bin").use { RollingMotion.load(it) }.margin(window)
            } else null
            val yaw = ShadowYaw()
            val gnss = ShadowGnss(startNs)
            var previousNs: Long? = null
            var lastGyroNs = -1L
            ShadowSensors(context) { sample ->
                if (sample.kind != "status" && events.trySend(Sensor(sample)).isFailure) {
                    stopped = true
                    events.cancel()
                }
            }.use { sensors ->
                if (!sensors.start(liveOnly = true)) return@launch
                for (event in events) {
                    if (stopped) break
                    when (event) {
                        is Sensor -> {
                            val sample = event.sample
                            yaw.observe(sample)
                            if (sample.kind == "gyro") lastGyroNs = sample.elapsedNs
                            val solution = gnss.observe(sample) ?: continue
                            val velocity = solution.agreed()
                            if (velocity == null) {
                                evaluator.invalidateSatellite()
                                continue
                            }
                            evaluator.velocity(velocity)
                            review?.velocity(velocity)
                            // The model needs near-1 Hz observations. Only request a burst on
                            // receivers that actually produce a pair of usable velocity estimates.
                            if (lastGyroNs >= 0 && sample.receivedNs - lastGyroNs in 0..500_000_000L) {
                                denseUntil = sample.receivedNs / 1_000_000 + 30_000
                            }
                        }
                        is Fix -> {
                            val r = event.reading
                            val snapshot = event.snapshot
                            val fix = snapshot.latestFix ?: continue
                            val along = snapshot.alongMetres ?: continue
                            val measured = startNs + r.measuredMs * 1_000_000
                            val received = startNs + r.receivedMs * 1_000_000
                            val angle = previousNs?.let { yaw.between(it, measured, received) }
                            previousNs = measured
                            gnss.anchor(r)
                            val frame = evaluator.evaluate(r, true, snapshot.lateralMetres, snapshot.ambiguous,
                                angle, length - along)
                            if (!snapshot.state.isIncident && frame.corroborated && angle != null) {
                                scope.launch(Dispatchers.Main) { if (!stopped) confirmed(fix) }
                            }
                            // No review result feeds the incident state machine or its timer.
                            try {
                                review?.fix(r, angle, SafetyEffect.StartAlarm in snapshot.effects &&
                                    snapshot.travelEvidence == TravelEvidence.Parallel,
                                    snapshot.state.isIncident && (frame.corroborated ||
                                        snapshot.travelEvidence == TravelEvidence.Backtracking))
                            } catch (_: Exception) {
                                review = null
                            }
                            if (snapshot.state.isIncident && review?.finished != false) break
                        }
                    }
                }
            }
        } catch (cancelled: CancellationException) {
            throw cancelled
        } catch (_: Exception) {
            // Asset, sensor and calculation failures leave the original GPS detector running.
        } finally {
            stopped = true
            events.cancel()
        }
    }

    fun wantsFastFixes() = !stopped && SystemClock.elapsedRealtime() < denseUntil

    fun accept(location: Location, receivedNs: Long, snapshot: SafetySnapshot) {
        if (stopped) return
        val reading = location.fieldReading(startNs, receivedNs) ?: return
        if (events.trySend(Fix(reading, snapshot)).isFailure) close()
    }

    override fun close() {
        stopped = true
        events.cancel()
        worker.cancel()
    }
}
