package com.routeguard.app.field

import android.content.Context
import android.os.PowerManager
import android.os.SystemClock
import com.routeguard.app.core.AutomaticContactPolicy
import com.routeguard.app.core.RouteGeometry
import com.routeguard.app.core.SafetyStateMachine
import java.io.BufferedWriter
import java.io.File
import java.util.concurrent.ArrayBlockingQueue
import java.util.concurrent.atomic.AtomicBoolean
import java.util.concurrent.atomic.AtomicLong
import kotlin.math.sqrt
import kotlinx.serialization.Serializable
import kotlinx.serialization.json.Json

@Serializable
internal data class ShadowSummary(
    val startElapsedNs: Long,
    val version: String = "motion-gnss-1",
    val status: String = "incomplete",
    val counts: Map<String, Long> = emptyMap(),
    val dropped: Long = 0,
    val comparisons: Int = 0,
    val passiveComparisons: Int = 0,
    val passiveMargins: Int = 0,
    val withYaw: Int = 0,
    val withMargin: Int = 0,
    val velocityPairs: Int = 0,
    val gpsAlarmMs: Long? = null,
    val rotationAlarmMs: Long? = null,
    val motionAlarmMs: Long? = null,
    val satelliteAlarmMs: Long? = null,
    val conservativeAlarmMs: Long? = null,
    val modelsLoaded: Boolean = false,
    val parallelReview: ReviewEvent? = null,
    val streamGaps: Map<String, Long> = emptyMap(),
)

/** A revocation closes the intake synchronously, even if a previous trip is still being sealed. */
internal class ShadowGate(val startNs: Long) {
    @Volatile var open = true
        private set
    private var cpu: PowerManager.WakeLock? = null

    // The writer can finish registering sensors after the passenger has already opted out.
    @Synchronized fun keepDriveAwake(context: Context) {
        if (!open || cpu != null) return
        val remaining = FieldRecorderService.LimitMs - (SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000L
        if (remaining <= 0) return
        try {
            val power = context.getSystemService(PowerManager::class.java) ?: return
            cpu = power.newWakeLock(PowerManager.PARTIAL_WAKE_LOCK, "HomeSafe:HighFidelity").apply {
                setReferenceCounted(false)
                acquire(remaining)
            }
        } catch (_: RuntimeException) {
            // Continue best-effort GPS and sensor recording if the device denies the lock.
        }
    }

    @Synchronized fun stop() {
        open = false
        cpu?.let { runCatching { if (it.isHeld) it.release() } }
        cpu = null
    }

    fun accepts(sample: ShadowSample) = open && sample.elapsedNs in startNs..sample.receivedNs
}

/** Project gyro onto gravity. Integrate only contiguous samples available at the fix callback. */
internal class ShadowYaw {
    private data class Rate(val ns: Long, val receivedNs: Long, val rate: Double)
    private val rates = ArrayDeque<Rate>()
    private var gravity: ShadowSample? = null
    private var accel: ShadowSample? = null

    fun observe(s: ShadowSample) {
        if (s.values.size < 3) return
        when (s.kind) {
            "gravity" -> gravity = s
            "accelerometer" -> accel = s
            "gyro" -> {
                fun recent(g: ShadowSample?) = g != null && s.elapsedNs - g.elapsedNs in 0L..150_000_000L
                val up = gravity?.takeIf(::recent) ?: accel?.takeIf(::recent) ?: return
                val length = sqrt((0..2).sumOf { up.values[it] * up.values[it] })
                if (length !in 8.0..11.5) return
                val rate = (0..2).sumOf { up.values[it] * s.values[it] } / length
                if (!rate.isFinite() || s.elapsedNs <= (rates.lastOrNull()?.ns ?: -1L)) return
                rates.addLast(Rate(s.elapsedNs, maxOf(s.receivedNs, up.receivedNs), rate))
                while (rates.size > 1500 || rates.first().ns < s.elapsedNs - 25_000_000_000L) rates.removeFirst()
            }
        }
    }

    fun between(start: Long, end: Long, received: Long): Double? {
        if (end <= start) return null
        var last = start
        var angle = 0.0
        var previous: Double? = null
        for (r in rates) {
            if (r.ns < start || r.receivedNs > received) continue
            if (r.ns > end) break
            if (r.ns - last > 120_000_000L) return null
            angle += ((previous ?: r.rate) + r.rate) * .5 * (r.ns - last) / 1e9
            previous = r.rate
            last = r.ns
        }
        if (previous == null || end - last > 120_000_000L) return null
        return angle + previous * (end - last) / 1e9
    }
}

/** The only cross-thread operation is offer(). All computation and file access use the recording writer. */
internal class ShadowSession(
    private val archive: FieldArchive,
    private val id: String,
    val gate: ShadowGate,
    private val silent: Boolean,
    private val schedule: () -> Unit,
) {
    private val queue = ArrayBlockingQueue<ShadowSample>(768)
    private val queued = AtomicBoolean(false)
    private val dropped = AtomicLong()
    private val json = Json { encodeDefaults = true }
    private val directory = archive.shadowDirectory(id, gate.startNs)
    private val yaw = ShadowYaw()
    private val gnss = ShadowGnss(gate.startNs)
    private val counts = mutableMapOf<String, Long>()
    private val gaps = mutableMapOf<String, Long>()
    private var review: ParallelReview? = null
    private val policy = AutomaticContactPolicy()
    private var machine: SafetyStateMachine? = null
    private var sensors: ShadowSensors? = null
    private var scorer: ShadowScorer? = null
    private var length: Double? = null
    private var lastNs: Long? = null
    // Separate cadence and state. Never mix additional GPS points into the fused detector.
    private var passiveMachine: SafetyStateMachine? = null
    private var passiveScorer: ShadowScorer? = null
    private val passivePolicy = AutomaticContactPolicy()
    private var passiveLast: Long? = null
    private var bytes = 0L
    private var checkSpaceAt = 0L
    private val outputs = mutableMapOf<String, BufferedWriter>()
    private var summary = ShadowSummary(gate.startNs)
    private val pendingVelocities = ArrayDeque<Pair<Long, ShadowVelocity>>()

    fun start(context: Context) {
        val route = archive.shadowRoute(id)
        if (route != null) {
            if (silent) machine = SafetyStateMachine(route)
            length = route.zipWithNext().sumOf { (a, b) -> RouteGeometry.haversineMetres(a, b) }
            val models = runCatching {
                context.assets.open("shadow/witness.bin").use { ShadowModels.load(it) }
            }.getOrNull()
            summary = summary.copy(modelsLoaded = models != null)
            if (route.size > 1) review = ParallelReview(route) { window ->
                context.assets.open("shadow/rolling.bin").use { RollingMotion.load(it) }.margin(window)
            }
            scorer = ShadowScorer(models)
            passiveScorer = ShadowScorer(models)
            passiveMachine = SafetyStateMachine(route)
        }
        if (gate.open) {
            val collector = ShadowSensors(context, ::offer)
            sensors = collector
            collector.start(driveGps = silent)
            if (silent && collector.hasNonWakeUpSensor) gate.keepDriveAwake(context)
        }
    }

    private fun offer(sample: ShadowSample) {
        if (!gate.accepts(sample)) return
        if (!queue.offer(sample)) dropped.incrementAndGet()
        if (queue.size >= 64 && queued.compareAndSet(false, true)) schedule()
    }

    private fun write(file: String, line: String) {
        // Bound disk use independently of GPS recording and incident evidence.
        bytes += line.toByteArray().size + 1
        check(bytes <= 256L * 1024 * 1024)
        if (bytes >= checkSpaceAt) {
            check(directory.usableSpace >= 128L * 1024 * 1024)
            checkSpaceAt = bytes + 1024 * 1024
        }
        outputs.getOrPut(file) { File(directory, file).bufferedWriter() }.appendLine(line)
    }

    fun drain() {
        queued.set(false)
        // Limit each batch so an active sensor cannot starve fixes, shutdown or another session.
        repeat(queue.size) {
            val sample = queue.poll() ?: return@repeat
            write("sensors.ndjson", Json.encodeToString(ShadowSample.serializer(), sample))
            counts[sample.kind] = (counts[sample.kind] ?: 0) + 1
            if (sample.gapNs != null) gaps[sample.kind] = (gaps[sample.kind] ?: 0L) + 1
            yaw.observe(sample)
            if (sample.kind == "gps") passive(sample)
            gnss.observe(sample)?.let { solution ->
                write("velocity.ndjson", json.encodeToString(ShadowSolution.serializer(), solution))
                solution.agreed()?.let {
                    passiveScorer?.velocity(it)
                    pendingVelocities.addLast(sample.receivedNs to it)
                    if (pendingVelocities.size > 64) pendingVelocities.removeFirst()
                    summary = summary.copy(velocityPairs = summary.velocityPairs + 1)
                }
            }
        }
        outputs.values.forEach { it.flush() }
    }

    // Keep receiver GPS distinct from fused fixes. Protected trips use passive delivery only.
    private fun passive(sample: ShadowSample) {
        val model = passiveScorer ?: return
        val detector = passiveMachine ?: return
        val accuracy = sample.accuracyMetres ?: return
        if (sample.values.size < 2) return
        val reading = FieldReading((sample.elapsedNs - gate.startNs) / 1_000_000,
            (sample.receivedNs - gate.startNs) / 1_000_000, sample.values[0], sample.values[1], accuracy,
            sample.speedMps, sample.mock == true, sample.bearingDegrees, sample.bearingAccuracyDegrees,
            sample.speedAccuracyMps, "gps")
        val fix = reading.fix()
        val snapshot = detector.accept(fix)
        val accepted = snapshot.latestFix === fix
        val angle = passiveLast?.let { yaw.between(it, sample.elapsedNs, sample.receivedNs) }
        if (accepted) {
            passiveLast = sample.elapsedNs
            passivePolicy.observe(snapshot)
            gnss.anchor(reading)
        }
        val decision = snapshot.decision(reading.receivedMs, accepted, passivePolicy)
        val remaining = decision.alongMetres?.let { along -> length?.minus(along) }
        val event = model.score(reading, decision, angle, remaining)
        write("passive.ndjson", json.encodeToString(ShadowDecision.serializer(), event))
        summary = summary.copy(passiveComparisons = summary.passiveComparisons + 1,
            passiveMargins = summary.passiveMargins + if (event.motionMargin != null) 1 else 0)
    }

    fun fix(reading: FieldReading, live: FieldDecision?) {
        drain()
        val received = gate.startNs + reading.receivedMs * 1_000_000
        val measured = gate.startNs + reading.measuredMs * 1_000_000
        val decision = live ?: machine?.let {
            val fix = reading.fix()
            val snapshot = it.accept(fix)
            val accepted = snapshot.latestFix === fix
            if (accepted) policy.observe(snapshot)
            snapshot.decision(reading.receivedMs, accepted, policy)
        }
        if (decision?.accepted != false) gnss.anchor(reading)
        if (decision == null) return // Reference recording has no expected route.
        val angle = lastNs?.let { yaw.between(it, measured, received) }
        if (decision.accepted == true) lastNs = measured
        val model = scorer ?: return
        while (pendingVelocities.isNotEmpty() && pendingVelocities.first().first <= received) {
            val velocity = pendingVelocities.removeFirst().second
            model.velocity(velocity)
            review?.velocity(velocity)
        }
        val remaining = decision.alongMetres?.let { along -> length?.minus(along) }
        val event = model.score(reading, decision, angle, remaining)
        if (decision.accepted == true) {
            val comparison = try {
                review?.fix(reading, angle, "StartAlarm" in decision.detectorEffects && decision.travelEvidence == "Parallel",
                    decision.travelEvidence == "Backtracking" || ("StartAlarm" in decision.detectorEffects &&
                        decision.travelEvidence != "Parallel"))
            } catch (_: Exception) {
                review = null
                ReviewEvent(reading.measuredMs, "keep", evidence = "unavailable")
            }
            if (comparison != null) {
                write("review.ndjson", json.encodeToString(ReviewEvent.serializer(), comparison))
                outputs["review.ndjson"]?.flush()
                summary = summary.copy(parallelReview = comparison)
            }
        }
        write("shadow.ndjson", json.encodeToString(ShadowDecision.serializer(), event))
        outputs["shadow.ndjson"]?.flush()
        summary = summary.copy(
            comparisons = summary.comparisons + 1,
            withYaw = summary.withYaw + if (angle != null && decision.accepted == true) 1 else 0,
            withMargin = summary.withMargin + if (event.motionMargin != null) 1 else 0,
            gpsAlarmMs = summary.gpsAlarmMs ?: event.gps.alarmMs,
            rotationAlarmMs = summary.rotationAlarmMs ?: event.rotation.alarmMs,
            motionAlarmMs = summary.motionAlarmMs ?: event.motion.alarmMs,
            satelliteAlarmMs = summary.satelliteAlarmMs ?: event.satellite.alarmMs,
            conservativeAlarmMs = summary.conservativeAlarmMs ?: event.conservative.alarmMs,
        )
    }

    fun close(reason: String) {
        gate.stop()
        var complete = runCatching { sensors?.close() }.isSuccess
        if (reason != "interrupted" && runCatching { drain() }.isFailure) complete = false
        outputs.values.forEach { if (runCatching { it.close() }.isFailure) complete = false }
        archive.saveShadow(id, summary.copy(status = if (complete) reason else "interrupted",
            counts = counts.toMap(), streamGaps = gaps.toMap(), dropped = dropped.get() + queue.size))
        check(complete)
    }
}
