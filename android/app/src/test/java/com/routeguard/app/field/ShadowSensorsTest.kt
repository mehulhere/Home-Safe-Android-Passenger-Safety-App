package com.routeguard.app.field

import android.Manifest
import android.app.Application
import android.location.GnssClock
import android.location.GnssMeasurement
import android.location.GnssMeasurementsEvent
import android.location.Location
import android.location.LocationManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import kotlinx.serialization.json.Json
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShadowSensorsTest {
    @Test
    fun measuredTimeControlsConsentCadenceAndGapsIndependentlyPerSensor() {
        val timing = ShadowTiming(100_000_000)
        fun accept(ms: Long, kind: String = "gyro", x: Double = 1.0) = timing.accept(
            ShadowSample(ms * 1_000_000, 900_000_000, kind, listOf(x, 0.0, 0.0)), 20_000,
        )
        assertThat(accept(99)).isNull()
        assertThat(accept(100)).isNotNull()
        assertThat(accept(100)).isNull()
        assertThat(accept(105)).isNull()
        assertThat(accept(105, "accelerometer")).isNotNull()
        assertThat(accept(119)).isNotNull()
        assertThat(accept(901)).isNull()
        assertThat(accept(500, x = Double.NaN)).isNull()
        assertThat(accept(619)?.gapNs).isEqualTo(500_000_000L)
        assertThat(accept(600)).isNull()
        assertThat(accept(650)?.gapNs).isNull()
        assertThat(accept(650, "navigation")).isNotNull()
        assertThat(accept(650, "navigation")).isNotNull()
    }

    @Test
    fun passiveListenerIgnoresNonGpsAndPreservesMissingQuality() {
        val location = Location(LocationManager.NETWORK_PROVIDER).apply {
            elapsedRealtimeNanos = 29L
            latitude = 12.0
            longitude = 30.0
            accuracy = 9f
            speed = Float.NaN
        }
        assertThat(location.shadowGps(35)).isNull()
        location.provider = LocationManager.GPS_PROVIDER
        val sample = requireNotNull(location.shadowGps(35))
        assertThat(sample.elapsedNs).isEqualTo(29L)
        assertThat(sample.values).containsExactly(12.0, 30.0).inOrder()
        assertThat(sample.accuracyMetres).isEqualTo(9.0)
        assertThat(sample.speedMps).isNull()
        assertThat(sample.altitudeMetres).isNull()
        assertThat(ShadowTiming(30).accept(sample)).isNull()
        location.latitude = Double.NaN
        assertThat(location.shadowGps(40)).isNull()
    }

    @Test
    fun epochPreservesLongClockRawRateAndAdrFlagsWithoutSerializingNan() {
        val clock = mockk<GnssClock>(relaxed = true)
        every { clock.timeNanos } returns 1234567890123456789L
        every { clock.hasElapsedRealtimeNanos() } returns true
        every { clock.elapsedRealtimeNanos } returns 101L
        every { clock.hardwareClockDiscontinuityCount } returns 7
        val signal = mockk<GnssMeasurement>(relaxed = true)
        every { signal.pseudorangeRateMetersPerSecond } returns -125.5
        every { signal.accumulatedDeltaRangeState } returns 5
        every { signal.accumulatedDeltaRangeMeters } returns Double.NaN
        val event = mockk<GnssMeasurementsEvent>()
        every { event.clock } returns clock
        every { event.measurements } returns listOf(signal)
        every { event.hasIsFullTracking() } returns false
        val sample = event.shadowEpoch(202L)
        assertThat(sample.elapsedNs).isEqualTo(101L)
        assertThat(sample.clock?.timeNs).isEqualTo(1234567890123456789L)
        assertThat(sample.clock?.discontinuity).isEqualTo(7)
        assertThat(sample.measurements.single().rateMps).isEqualTo(-125.5)
        assertThat(sample.measurements.single().adrState).isEqualTo(5)
        assertThat(sample.measurements.single().adrMetres).isNull()
        val line = Json.encodeToString(ShadowSample.serializer(), sample)
        assertThat(Json.decodeFromString(ShadowSample.serializer(), line)).isEqualTo(sample)
        every { clock.hasElapsedRealtimeNanos() } returns false
        val fallback = event.shadowEpoch(202L)
        assertThat(fallback.clock?.elapsedNs).isNull()
        assertThat(fallback.elapsedNs).isEqualTo(202L)
    }

    @Test
    fun liveModeDoesNotSubscribeToExtraRecordingStreams() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = shadowOf(requireNotNull(app.getSystemService(LocationManager::class.java)))
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val statuses = java.util.concurrent.CopyOnWriteArrayList<String>()
        ShadowSensors(app) { sample -> sample.source?.let { statuses.add(it) } }.use { sensors ->
            sensors.start(liveOnly = true)
            assertThat(statuses).containsAtLeast("gyro", "gravity", "accelerometer", "gnss", "navigation")
            assertThat(statuses).containsNoneOf("gps", "satellites", "rotation", "magnetic", "pressure")
            assertThat(manager.getLocationRequests(LocationManager.PASSIVE_PROVIDER)).isEmpty()
        }
    }

    @Test
    @Config(sdk = [28])
    fun liveModeSkipsAllListenersWithoutAMeasurementClock() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val events = mutableListOf<String>()
        ShadowSensors(app) { events.add(it.kind) }.use { sensors ->
            assertThat(sensors.start(liveOnly = true)).isFalse()
        }
        assertThat(events).isEmpty()
    }

    @Test
    fun liveModeCannotStartWithoutPreciseLocation() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        ShadowSensors(app) {}.use { sensors ->
            assertThat(sensors.start(liveOnly = true)).isFalse()
        }
    }

    @Test
    fun registrationIsPassiveAndCloseRemovesItEvenAfterPermissionLoss() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val manager = shadowOf(requireNotNull(app.getSystemService(LocationManager::class.java)))
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val collector = ShadowSensors(app) {}
        try {
            collector.start()
            collector.start()
            assertThat(manager.getLocationRequests(LocationManager.GPS_PROVIDER)).isEmpty()
            assertThat(manager.getLocationRequests(LocationManager.PASSIVE_PROVIDER)).hasSize(1)
            shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        } finally {
            collector.close()
            collector.close()
        }
        assertThat(manager.getLocationRequests(LocationManager.PASSIVE_PROVIDER)).isEmpty()
    }
}
