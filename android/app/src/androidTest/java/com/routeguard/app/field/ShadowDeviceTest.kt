package com.routeguard.app.field

import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import com.routeguard.app.core.AutomaticContactPolicy
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.SafetyState
import com.routeguard.app.core.SafetyStateMachine
import kotlinx.serialization.json.Json
import org.junit.Assert.*
import org.junit.Test
import org.junit.runner.RunWith
import java.io.File
import java.util.UUID
import kotlin.math.cos
import kotlin.math.sin

/** Synthetic inputs only. No live service, user preferences, permissions or network. */
@RunWith(AndroidJUnit4::class)
class ShadowDeviceTest {
    private val context get() = InstrumentationRegistry.getInstrumentation().targetContext

    @Test fun simulatedAlarmDoesNotChangeLiveDetectorOrContactClock() {
        val directory = File(context.cacheDir, "shadow-test-" + UUID.randomUUID())
        try {
            val archive = FieldArchive(directory)
            val id = archive.beginProtected(0, "test", 35, "???o}@")
            val gate = ShadowGate(0).also { it.stop() } // never register device sensors
            val session = ShadowSession(archive, id, gate, false) {}
            session.start(context)
            val route = listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, .01))
            val baseline = SafetyStateMachine(route)
            val production = SafetyStateMachine(route)
            val actual = AutomaticContactPolicy()
            val control = AutomaticContactPolicy()
            for (i in 0..40) {
                val r = FieldReading(1000L*i, 1000L*i+40, .000115, .00007*i, 4.0, 8.0, true, 90.0)
                val a = baseline.accept(r.fix())
                val b = production.accept(r.fix())
                control.observe(a)
                actual.observe(b)
                val live = b.decision(r.receivedMs, true, actual)
                archive.append(id, listOf(r))
                archive.live(id, live)
                session.fix(r, live)
                assertEquals(a, production.snapshot)
                assertEquals(control.eligible, actual.eligible)
                assertEquals(control.supportingFixes, actual.supportingFixes)
                assertEquals(SafetyState.ArmedOnRoute, b.state)
                assertTrue(b.effects.isEmpty())
            }
            session.close("finished")
            archive.finish(id, 41_000)
            val summary = requireNotNull(archive.list().single().shadow)
            assertTrue(summary.modelsLoaded)
            assertEquals(41, summary.comparisons)
            assertEquals(10_040L, summary.gpsAlarmMs)
            val lines = File(directory, "$id/shadow.ndjson").readLines()
            assertEquals(41, lines.size)
            val event = Json.decodeFromString<ShadowDecision>(lines.last())
            assertNull(event.motionMargin)
            assertNull(event.satellite.alarmMs)
            assertFalse(File(directory, "$id/sensors.ndjson").exists())
        } finally {
            directory.deleteRecursively()
        }
    }

    @Test fun combinedLiveEvidenceStartsAnIncidentBeforeTheGpsDetectorAndKeepsContactsGated() {
        val models = context.assets.open("shadow/witness.bin").use { ShadowModels.load(it) }
        val evaluator = FusionEvaluator(models)
        val machine = SafetyStateMachine(listOf(GeoPoint(.0, .0), GeoPoint(.01, .0)))
        val contacts = AutomaticContactPolicy()
        var east = 0.0
        var north = 0.0
        var previous = 0.0
        for (i in 0..29) {
            val t = i * 1000L
            val angle = Math.toRadians(6.0 * (i - 8).coerceIn(0, 5))
            if (i > 0) {
                east += 4 * (sin(previous) + sin(angle))
                north += 4 * (cos(previous) + cos(angle))
            }
            val point = FieldReading(t, t+50, Math.toDegrees(north/6371000), Math.toDegrees(east/6371000),
                4.0, 8.0, true, Math.toDegrees(angle))
            val fix = point.fix()
            val baseline = machine.accept(fix)
            assertFalse(baseline.state.isIncident)
            contacts.observe(baseline)
            evaluator.velocity(ShadowVelocity(8*sin(angle), 8*cos(angle), t))
            val evidence = evaluator.evaluate(point, baseline.latestFix === fix, baseline.lateralMetres,
                baseline.ambiguous, previous-angle, 1000.0-north)
            previous = angle
            if (evidence.corroborated) {
                val alarm = checkNotNull(machine.confirmFusion(fix, t+60))
                assertEquals(SafetyState.ConfirmedDeviationAlarm, alarm.state)
                assertEquals(t+60, alarm.alarmStartedAtMillis)
                assertFalse(contacts.eligible)
                val warning = machine.tick(t+10060, true)
                assertEquals(SafetyState.FinalWarning, warning.state)
                assertNull(contacts.stage(warning.state))
                assertNull(machine.confirmFusion(fix, t+10070))
                return
            }
        }
        fail("The combined branch did not fire")
    }

    @Test fun packagedModelsRunOnAndroidAndRespectMissingInputs() {
        val model = context.assets.open("shadow/witness.bin").use { ShadowModels.load(it) }
        val output = model.margins(FloatArray(76) { it / 32f })
        assertEquals(1.6173836198786296, output.motion, 1e-10)
        assertEquals("ambiguous", output.review(.5).verdict)
    }
}
