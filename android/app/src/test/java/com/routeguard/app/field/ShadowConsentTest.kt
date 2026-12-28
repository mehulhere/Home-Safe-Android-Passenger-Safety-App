package com.routeguard.app.field

import android.app.Application
import android.hardware.Sensor
import android.hardware.SensorManager
import android.location.Location
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.core.AutomaticContactPolicy
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.SafetyStateMachine
import java.io.File
import java.time.Duration
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowPowerManager
import org.robolectric.shadows.ShadowSensor
import org.robolectric.shadows.ShadowSystemClock

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class ShadowConsentTest {
    private val app get() = ApplicationProvider.getApplicationContext<Application>()
    private fun drain() = runBlocking { withContext(TripRecording.io) { Unit } }

    @After fun cleanUp() {
        TripRecording.finish()
        drain()
        for (silent in listOf(false, true)) {
            TripRecording.optIn(app, silent, false)
            TripRecording.archive(app, silent).deleteAll()
        }
    }

    @Test fun eachModeRequiresSeparateConsentAndNeverRestoresItWithBasicRecording() {
        TripRecording.optInShadow(app, false, true)
        TripRecording.optIn(app, false, true)
        TripRecording.optIn(app, true, true)
        assertThat(TripRecording.shadowOptedIn(app, false)).isFalse()
        TripRecording.optInShadow(app, false, true)
        assertThat(TripRecording.shadowOptedIn(app, true)).isFalse()
        TripRecording.optIn(app, false, false)
        TripRecording.optIn(app, false, true)
        assertThat(TripRecording.shadowOptedIn(app, false)).isFalse()
    }

    @Test fun lateRegistrationCannotOutliveDriveLimitOrReopenAClosedGate() {
        ShadowPowerManager.clearWakeLocks()
        val start = SystemClock.elapsedRealtimeNanos()
        val revoked = ShadowGate(start)
        revoked.stop()
        revoked.keepDriveAwake(app)
        assertThat(ShadowPowerManager.getLatestWakeLock()).isNull()

        val gate = ShadowGate(start)
        ShadowSystemClock.advanceBy(Duration.ofMillis(FieldRecorderService.LimitMs - 1_000))
        gate.keepDriveAwake(app)
        val lock = checkNotNull(ShadowPowerManager.getLatestWakeLock())
        assertThat(lock.isHeld).isTrue()
        ShadowSystemClock.advanceBy(Duration.ofSeconds(2))
        assertThat(lock.isHeld).isFalse()
        gate.stop()
        gate.stop()
    }

    @Test fun onlyHighFidelityDrivesHoldTheCpuAndRevocationOrStopReleasesIt() {
        val manager = checkNotNull(app.getSystemService(SensorManager::class.java))
        shadowOf(manager).addSensor(ShadowSensor.newInstance(Sensor.TYPE_ACCELEROMETER))
        ShadowPowerManager.clearWakeLocks()
        TripRecording.optIn(app, true, true)
        TripRecording.start(app, SystemClock.elapsedRealtimeNanos())
        drain()
        assertThat(ShadowPowerManager.getLatestWakeLock()).isNull()
        TripRecording.finish()
        drain()

        TripRecording.optIn(app, false, true)
        TripRecording.optInShadow(app, false, true)
        TripRecording.start(app, SystemClock.elapsedRealtimeNanos(), plan = "???o}@")
        drain()
        assertThat(ShadowPowerManager.getLatestWakeLock()).isNull()
        TripRecording.finish()
        drain()

        TripRecording.optInShadow(app, true, true)
        TripRecording.start(app, SystemClock.elapsedRealtimeNanos())
        drain()
        val first = checkNotNull(ShadowPowerManager.getLatestWakeLock())
        assertThat(first.isHeld).isTrue()
        TripRecording.optInShadow(app, true, false)
        assertThat(first.isHeld).isFalse()
        assertThat(TripRecording.active).isTrue()
        TripRecording.finish()
        drain()

        TripRecording.optInShadow(app, true, true)
        TripRecording.start(app, SystemClock.elapsedRealtimeNanos())
        drain()
        val next = checkNotNull(ShadowPowerManager.getLatestWakeLock())
        assertThat(next.isHeld).isTrue()
        TripRecording.finish(interrupted = true)
        assertThat(next.isHeld).isFalse()
    }

    @Test fun failedFinalizationCannotPublishAnErrorIntoTheNextTrip() {
        TripRecording.optIn(app, false, true)
        TripRecording.start(app, SystemClock.elapsedRealtimeNanos(), plan = "???o}@")
        drain()
        val archive = TripRecording.archive(app, false)
        val id = archive.list().single().id
        val dir = File(app.noBackupFilesDir, "gps-protected/$id")
        File(dir, "fixes.ndjson").writeText("invalid\n")
        // Keep the writer busy until the new session owns the status indicators.
        runBlocking {
            withContext(TripRecording.io) {
                TripRecording.finish()
                TripRecording.start(app, SystemClock.elapsedRealtimeNanos(), plan = "???o}@")
            }
        }
        drain()
        assertThat(archive.list()).hasSize(2)
        assertThat(TripRecording.active).isTrue()
        assertThat(TripRecording.error).isNull()
    }

    @Test fun shadowWriteFailureStopsOnlyShadowAndGpsArchiveStillSeals() {
        val archive = TripRecording.archive(app, false)
        TripRecording.optIn(app, false, true)
        TripRecording.optInShadow(app, false, true)
        val start = SystemClock.elapsedRealtimeNanos()
        TripRecording.start(app, start, plan = "???o}@")
        drain()
        val dir = File(app.noBackupFilesDir, "gps-protected/" + archive.list().single().id)
        // Fail the shadow file independently of the GPS and live decision streams.
        assertThat(File(dir, "shadow.ndjson").mkdir()).isTrue()
        val machine = SafetyStateMachine(listOf(GeoPoint(0.0, .0), GeoPoint(.0, .01)))
        val policy = AutomaticContactPolicy()
        for (i in 1L..2L) {
            val now = start + i * 1_000_000_000L
            val location = Location("test").apply {
                elapsedRealtimeNanos = now
                accuracy = 5f
                speed = 8f
                longitude = i * .00007
            }
            val snapshot = machine.accept(checkNotNull(location.fieldReading(start, now)).fix())
            TripRecording.protectedFix(location, now, snapshot, true, policy)
            drain()
            assertThat(TripRecording.shadowIssue).isTrue()
            assertThat(TripRecording.shadowActive).isFalse()
            assertThat(TripRecording.active).isTrue()
            assertThat(TripRecording.error).isNull()
            assertThat(snapshot.effects).isEmpty()
        }
        TripRecording.finish()
        drain()
        val info = archive.list().single()
        assertThat(info.report?.accepted).isEqualTo(2)
        assertThat(info.shadow?.status).isEqualTo("interrupted")
        assertThat(File(dir, "live.ndjson").readLines()).hasSize(2)
    }
}
