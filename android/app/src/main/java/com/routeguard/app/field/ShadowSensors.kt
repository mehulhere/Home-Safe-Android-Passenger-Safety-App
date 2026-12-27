package com.routeguard.app.field

import android.Manifest
import android.annotation.SuppressLint
import android.content.Context
import android.content.pm.PackageManager
import android.hardware.Sensor
import android.hardware.SensorEvent
import android.hardware.SensorEventListener
import android.hardware.SensorManager
import android.location.GnssClock
import android.location.GnssMeasurement
import android.location.GnssMeasurementsEvent
import android.location.GnssNavigationMessage
import android.location.GnssStatus
import android.location.Location
import android.location.LocationManager
import android.os.Build
import android.os.Handler
import android.os.HandlerThread
import android.os.SystemClock
import androidx.core.location.LocationCompat
import androidx.core.location.LocationListenerCompat
import androidx.core.location.LocationManagerCompat
import kotlinx.serialization.Serializable
import java.util.Base64

/**
 * Both timestamps are on the elapsedRealtimeNanos timebase. For callbacks without a measurement
 * timestamp (including navigation and older GNSS hardware) elapsedNs is the arrival time.
 * Motion vectors use Android device axes, m/s², rad/s, µT or hPa. Rotation vectors are Android
 * x,y,z,w[,heading accuracy in radians]. GPS values are latitude,longitude in degrees.
 */
@Serializable
internal data class ShadowSample(
    val elapsedNs: Long,
    val receivedNs: Long,
    val kind: String,
    val values: List<Double> = emptyList(),
    val accuracy: Int? = null,
    val gapNs: Long? = null,
    val source: String? = null,
    val status: String? = null,
    val requestedPeriodUs: Int? = null,
    val clock: ShadowClock? = null,
    val measurements: List<ShadowMeasurement> = emptyList(),
    val satellites: List<ShadowSatellite> = emptyList(),
    val navigation: ShadowNavigation? = null,
    val epochMs: Long? = null,
    val altitudeMetres: Double? = null,
    val accuracyMetres: Double? = null,
    val verticalAccuracyMetres: Double? = null,
    val speedMps: Double? = null,
    val speedAccuracyMps: Double? = null,
    val bearingDegrees: Double? = null,
    val bearingAccuracyDegrees: Double? = null,
    val mock: Boolean? = null,
    val fullTracking: Boolean? = null,
    val truncated: Boolean = false,
)

@Serializable
internal data class ShadowClock(
    val timeNs: Long,
    val discontinuity: Int,
    val elapsedNs: Long? = null,
    val elapsedUncertaintyNs: Double? = null,
    val timeUncertaintyNs: Double? = null,
    val fullBiasNs: Long? = null,
    val biasNs: Double? = null,
    val biasUncertaintyNs: Double? = null,
    val driftNsPerSecond: Double? = null,
    val driftUncertaintyNsPerSecond: Double? = null,
    val leapSecond: Int? = null,
)

// Keep raw Android state masks, including time lock, ADR resets, cycle slips and half cycles.
// Pseudorange rate has Android's sign (positive for increasing range), not a Doppler shift in Hz.
@Serializable
internal data class ShadowMeasurement(
    val svid: Int,
    val constellation: Int,
    val carrierFrequencyHz: Double? = null,
    val codeType: String? = null,
    val cn0DbHz: Double? = null,
    val rateMps: Double? = null,
    val rateUncertaintyMps: Double? = null,
    val adrMetres: Double? = null,
    val adrUncertaintyMetres: Double? = null,
    val adrState: Int = 0,
    val state: Int = 0,
    val receivedSvTimeNs: Long = 0L,
    val receivedSvTimeUncertaintyNs: Long = 0L,
    val timeOffsetNs: Double? = null,
    val multipath: Int = 0,
    val basebandCn0DbHz: Double? = null,
    val snrDb: Double? = null,
    val agcDb: Double? = null,
    val carrierCycles: Long? = null,
    val carrierPhase: Double? = null,
    val carrierPhaseUncertainty: Double? = null,
    val fullInterSignalBiasNs: Double? = null,
    val satelliteInterSignalBiasNs: Double? = null,
)

@Serializable
internal data class ShadowSatellite(
    val svid: Int,
    val constellation: Int,
    val azimuthDegrees: Double?,
    val elevationDegrees: Double?,
    val usedInFix: Boolean,
    val cn0DbHz: Double?,
    val carrierFrequencyHz: Double?,
    val hasAlmanac: Boolean,
    val hasEphemeris: Boolean,
    val basebandCn0DbHz: Double?,
    val elapsedNs: Long? = null,
)

@Serializable
internal data class ShadowNavigation(
    val svid: Int,
    val type: Int,
    val messageId: Int,
    val submessageId: Int,
    val status: Int,
    val dataBase64: String,
)

private fun Number.finite() = toDouble().takeIf { it.isFinite() }

private fun GnssClock.snapshot() = ShadowClock(
    timeNs = timeNanos, discontinuity = hardwareClockDiscontinuityCount,
    elapsedNs = if (Build.VERSION.SDK_INT >= 29 && hasElapsedRealtimeNanos()) elapsedRealtimeNanos else null,
    elapsedUncertaintyNs = if (Build.VERSION.SDK_INT >= 29 && hasElapsedRealtimeUncertaintyNanos())
        elapsedRealtimeUncertaintyNanos.finite() else null,
    timeUncertaintyNs = if (hasTimeUncertaintyNanos()) timeUncertaintyNanos.finite() else null,
    fullBiasNs = if (hasFullBiasNanos()) fullBiasNanos else null,
    biasNs = if (hasBiasNanos()) biasNanos.finite() else null,
    biasUncertaintyNs = if (hasBiasUncertaintyNanos()) biasUncertaintyNanos.finite() else null,
    driftNsPerSecond = if (hasDriftNanosPerSecond()) driftNanosPerSecond.finite() else null,
    driftUncertaintyNsPerSecond = if (hasDriftUncertaintyNanosPerSecond()) driftUncertaintyNanosPerSecond.finite() else null,
    leapSecond = if (hasLeapSecond()) leapSecond else null,
)

@Suppress("DEPRECATION") // Older receivers may supply legacy carrier phase alongside ADR.
private fun GnssMeasurement.snapshot() = ShadowMeasurement(
    svid = svid, constellation = constellationType,
    carrierFrequencyHz = if (hasCarrierFrequencyHz()) carrierFrequencyHz.finite() else null,
    codeType = if (Build.VERSION.SDK_INT >= 29 && hasCodeType()) codeType.take(16) else null,
    cn0DbHz = cn0DbHz.finite(),
    rateMps = pseudorangeRateMetersPerSecond.finite(),
    rateUncertaintyMps = pseudorangeRateUncertaintyMetersPerSecond.finite(),
    adrMetres = accumulatedDeltaRangeMeters.finite(),
    adrUncertaintyMetres = accumulatedDeltaRangeUncertaintyMeters.finite(),
    adrState = accumulatedDeltaRangeState, state = state,
    receivedSvTimeNs = receivedSvTimeNanos,
    receivedSvTimeUncertaintyNs = receivedSvTimeUncertaintyNanos,
    timeOffsetNs = timeOffsetNanos.finite(), multipath = multipathIndicator,
    basebandCn0DbHz = if (Build.VERSION.SDK_INT >= 30 && hasBasebandCn0DbHz()) basebandCn0DbHz.finite() else null,
    snrDb = if (hasSnrInDb()) snrInDb.finite() else null,
    agcDb = if (hasAutomaticGainControlLevelDb()) automaticGainControlLevelDb.finite() else null,
    carrierCycles = if (hasCarrierCycles()) carrierCycles else null,
    carrierPhase = if (hasCarrierPhase()) carrierPhase.finite() else null,
    carrierPhaseUncertainty = if (hasCarrierPhaseUncertainty()) carrierPhaseUncertainty.finite() else null,
    fullInterSignalBiasNs = if (Build.VERSION.SDK_INT >= 30 && hasFullInterSignalBiasNanos())
        fullInterSignalBiasNanos.finite() else null,
    satelliteInterSignalBiasNs = if (Build.VERSION.SDK_INT >= 30 && hasSatelliteInterSignalBiasNanos())
        satelliteInterSignalBiasNanos.finite() else null,
)

private fun GnssStatus.snapshot(i: Int) = ShadowSatellite(
    svid = getSvid(i), constellation = getConstellationType(i),
    azimuthDegrees = getAzimuthDegrees(i).finite(), elevationDegrees = getElevationDegrees(i).finite(),
    usedInFix = usedInFix(i), cn0DbHz = getCn0DbHz(i).finite(),
    carrierFrequencyHz = if (hasCarrierFrequencyHz(i)) getCarrierFrequencyHz(i).finite() else null,
    hasAlmanac = hasAlmanacData(i), hasEphemeris = hasEphemerisData(i),
    basebandCn0DbHz = if (Build.VERSION.SDK_INT >= 30 && hasBasebandCn0DbHz(i)) getBasebandCn0DbHz(i).finite() else null,
    elapsedNs = if (Build.VERSION.SDK_INT >= 37 && hasElapsedRealtimeNanos(i)) getElapsedRealtimeNanos(i) else null,
)

private const val MAX_SIGNALS = 192

internal fun GnssMeasurementsEvent.shadowEpoch(receivedNs: Long): ShadowSample {
    val stamp = clock.snapshot()
    return ShadowSample(
        stamp.elapsedNs ?: receivedNs, receivedNs, "gnss", clock = stamp,
        measurements = measurements.take(MAX_SIGNALS).map { it.snapshot() },
        truncated = measurements.size > MAX_SIGNALS,
        fullTracking = if (Build.VERSION.SDK_INT >= 34 && hasIsFullTracking()) isFullTracking else null,
    )
}

internal fun Location.shadowGps(receivedNs: Long): ShadowSample? {
    if (provider != LocationManager.GPS_PROVIDER || latitude !in -90.0..90.0 || longitude !in -180.0..180.0) return null
    return ShadowSample(
        elapsedRealtimeNanos, receivedNs, "gps", listOf(latitude, longitude),
        epochMs = time, mock = LocationCompat.isMock(this),
        altitudeMetres = if (hasAltitude()) altitude.finite() else null,
        accuracyMetres = if (hasAccuracy()) accuracy.finite() else null,
        verticalAccuracyMetres = if (hasVerticalAccuracy()) verticalAccuracyMeters.finite() else null,
        speedMps = if (hasSpeed()) speed.finite() else null,
        speedAccuracyMps = if (hasSpeedAccuracy()) speedAccuracyMetersPerSecond.finite() else null,
        bearingDegrees = if (hasBearing()) bearing.finite() else null,
        bearingAccuracyDegrees = if (hasBearingAccuracy()) bearingAccuracyDegrees.finite() else null,
    )
}

private data class Motion(val kind: String, val periodUs: Int, val dimensions: Int = 3)

private val motion = mapOf(
    Sensor.TYPE_ACCELEROMETER to Motion("accelerometer", 20_000),
    Sensor.TYPE_GYROSCOPE to Motion("gyro", 20_000),
    Sensor.TYPE_GRAVITY to Motion("gravity", 40_000),
    Sensor.TYPE_ROTATION_VECTOR to Motion("rotation", 40_000, 5),
    Sensor.TYPE_GAME_ROTATION_VECTOR to Motion("gameRotation", 100_000, 4),
    Sensor.TYPE_LINEAR_ACCELERATION to Motion("linearAcceleration", 100_000),
    Sensor.TYPE_MAGNETIC_FIELD to Motion("magnetic", 100_000),
    Sensor.TYPE_PRESSURE to Motion("pressure", 200_000, 1),
)

/** Single callback thread. Rate requests are only hints, so bound oversampling in event time. */
internal class ShadowTiming(private val startNs: Long) {
    private val last = mutableMapOf<String, Long>()

    fun accept(sample: ShadowSample, periodUs: Int = 0): ShadowSample? {
        if (sample.elapsedNs !in startNs..sample.receivedNs || sample.values.any { !it.isFinite() }) return null
        if (sample.kind == "navigation" || sample.kind == "status") return sample
        val previous = last[sample.kind]
        val delta = sample.elapsedNs - (previous ?: startNs)
        // Allow 20% timestamp jitter without halving an otherwise regular stream.
        if (previous != null && (delta <= 0L || delta < periodUs * 800L)) return null
        last[sample.kind] = sample.elapsedNs
        val gapThreshold = if (periodUs == 0) 3_000_000_000L else maxOf(250_000_000L, periodUs * 5_000L)
        return if (delta > gapThreshold) sample.copy(gapNs = delta) else sample
    }
}

/** One listener set per consumer. Raw recording is separate from in-memory live inference. */
internal class ShadowSensors(context: Context, private val emit: (ShadowSample) -> Unit) : AutoCloseable {
    private val app = context.applicationContext
    private val sensors = app.getSystemService(SensorManager::class.java)
    private val locations = app.getSystemService(LocationManager::class.java)
    private val worker = HandlerThread("HomeSafe-sensors")
    private lateinit var timing: ShadowTiming
    private var startedNs = 0L
    private var closed = false
    var hasNonWakeUpSensor = false
        private set

    @Synchronized
    private fun offer(sample: ShadowSample) {
        if (!closed) emit(sample)
    }

    private fun status(source: String, state: String, periodUs: Int? = null) {
        val now = SystemClock.elapsedRealtimeNanos()
        offer(ShadowSample(now, now, "status", source = source, status = state, requestedPeriodUs = periodUs))
    }

    private inline fun register(source: String, periodUs: Int? = null, subscribe: () -> Boolean): Boolean {
        val result = try {
            if (subscribe()) "registered" else "unavailable"
        } catch (_: SecurityException) {
            "permission_denied"
        } catch (_: RuntimeException) {
            "failed"
        }
        status(source, result, periodUs)
        return result == "registered"
    }

    @SuppressLint("MissingPermission") // Check before registration and tolerate revocation on each call.
    @Suppress("DEPRECATION") // Handler overloads cover API 26 and deliver on our private Looper.
    // Live detection only needs rotation and raw GNSS. Extra recording streams require separate consent.
    fun start(liveOnly: Boolean = false, driveGps: Boolean = false): Boolean {
        if (closed || worker.state != Thread.State.NEW) return false
        // Before API 29 the raw GNSS clock lacks elapsed time, so velocity must abstain.
        if (liveOnly && Build.VERSION.SDK_INT < 29) return false
        startedNs = SystemClock.elapsedRealtimeNanos()
        timing = ShadowTiming(startedNs)
        worker.start()
        val handler = Handler(worker.looper)
        var hasGyro = false
        var hasUp = false
        for ((type, stream) in motion) {
            if (liveOnly && type != Sensor.TYPE_GYROSCOPE && type != Sensor.TYPE_GRAVITY &&
                type != Sensor.TYPE_ACCELEROMETER) continue
            val registered = register(stream.kind, stream.periodUs) {
                val sensor = sensors?.getDefaultSensor(type) ?: return@register false
                sensors.registerListener(motionListener, sensor, stream.periodUs, handler).also {
                    if (it && !sensor.isWakeUpSensor) hasNonWakeUpSensor = true
                }
            }
            if (registered) when (type) {
                Sensor.TYPE_GYROSCOPE -> hasGyro = true
                Sensor.TYPE_ACCELEROMETER, Sensor.TYPE_GRAVITY -> hasUp = true
            }
        }
        if (app.checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            status("location", "permission_denied")
            return !liveOnly
        }
        val manager = locations ?: run {
            status("location", "unavailable")
            return !liveOnly
        }
        val hasMeasurements = register("gnss") {
            // AndroidX works around a platform measurement registration crash on early Android 11.
            LocationManagerCompat.registerGnssMeasurementsCallback(manager, raw, handler)
        }
        val hasNavigation = register("navigation") { manager.registerGnssNavigationMessageCallback(nav, handler) }
        // Recording can use partial streams. A live worker needs every input and closes on false.
        if (liveOnly) return hasGyro && hasUp && hasMeasurements && hasNavigation
        register("satellites") { manager.registerGnssStatusCallback(sky, handler) }
        register("gps") {
            if (driveGps) manager.requestLocationUpdates(LocationManager.GPS_PROVIDER, 1_000L, 0f, gps, handler.looper)
            else manager.requestLocationUpdates(LocationManager.PASSIVE_PROVIDER, 0L, 0f, gps, handler.looper)
            true
        }
        return true
    }

    // Isolate malformed vendor callbacks. One absent field must not tear down trip protection.
    private inline fun capture(source: String, periodUs: Int = 0, read: (Long) -> ShadowSample?) {
        try {
            val sample = read(SystemClock.elapsedRealtimeNanos()) ?: return
            timing.accept(sample, periodUs)?.let(::offer)
        } catch (_: RuntimeException) {
            status(source, "invalid_sample")
        }
    }

    private val motionListener = object : SensorEventListener {
        override fun onSensorChanged(event: SensorEvent) {
            val stream = motion[event.sensor.type] ?: return
            capture(stream.kind, stream.periodUs) { now ->
                val count = minOf(event.values.size, stream.dimensions)
                if (count < minOf(3, stream.dimensions)) return@capture null
                ShadowSample(event.timestamp, now, stream.kind, List(count) { event.values[it].toDouble() }, event.accuracy)
            }
        }

        override fun onAccuracyChanged(sensor: Sensor, accuracy: Int) {
            motion[sensor.type]?.let { status(it.kind, "accuracy_$accuracy") }
        }
    }

    private val raw = object : GnssMeasurementsEvent.Callback() {
        override fun onGnssMeasurementsReceived(event: GnssMeasurementsEvent) = capture("gnss") { event.shadowEpoch(it) }
        @Suppress("OVERRIDE_DEPRECATION") // Android 26–30 can still report receiver readiness.
        override fun onStatusChanged(status: Int) = status("gnss", "android_$status")
    }

    private val sky = object : GnssStatus.Callback() {
        override fun onStarted() = status("satellites", "started")
        override fun onStopped() = status("satellites", "stopped")
        override fun onFirstFix(ttffMillis: Int) = status("satellites", "first_fix_ms_$ttffMillis")
        override fun onSatelliteStatusChanged(status: GnssStatus) = capture("satellites") { now ->
            val signals = List(minOf(status.satelliteCount, MAX_SIGNALS)) { status.snapshot(it) }
                .filter { it.elapsedNs == null || it.elapsedNs in startedNs..now }
            ShadowSample(now, now, "satellites", satellites = signals, truncated = status.satelliteCount > MAX_SIGNALS)
        }
    }

    private val nav = object : GnssNavigationMessage.Callback() {
        @Suppress("OVERRIDE_DEPRECATION") // Android 26–30 can still report receiver readiness.
        override fun onStatusChanged(status: Int) = status("navigation", "android_$status")
        override fun onGnssNavigationMessageReceived(event: GnssNavigationMessage) = capture("navigation") { now ->
            val data = event.data
            if (data.isEmpty() || data.size > 1024) return@capture null
            ShadowSample(
                now, now, "navigation", navigation = ShadowNavigation(
                    event.svid, event.type, event.messageId, event.submessageId, event.status,
                    Base64.getEncoder().encodeToString(data),
                ),
            )
        }
    }

    private val gps = object : LocationListenerCompat {
        override fun onLocationChanged(location: Location) = capture("gps") { location.shadowGps(it) }
        override fun onProviderDisabled(provider: String) = status("gps", "disabled")
        override fun onProviderEnabled(provider: String) = status("gps", "enabled")
    }

    override fun close() {
        synchronized(this) {
            if (closed) return
            closed = true
        }
        if (worker.state == Thread.State.NEW) return
        // A revoked permission or failed registration must not strand the remaining listeners.
        runCatching { sensors?.unregisterListener(motionListener) }
        locations?.let {
            runCatching { LocationManagerCompat.unregisterGnssMeasurementsCallback(it, raw) }
            runCatching { it.unregisterGnssStatusCallback(sky) }
            runCatching { it.unregisterGnssNavigationMessageCallback(nav) }
            runCatching { it.removeUpdates(gps) }
        }
        worker.quit()
    }
}
