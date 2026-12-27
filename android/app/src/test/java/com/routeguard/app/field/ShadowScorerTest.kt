package com.routeguard.app.field

import com.routeguard.app.core.AutomaticContactPolicy
import com.routeguard.app.core.SafetySnapshot
import com.routeguard.app.core.SafetyState
import java.io.File
import kotlin.math.abs
import kotlin.math.sin
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNotNull
import org.junit.Assert.assertNull
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test

class ShadowScorerTest {
    private val models by lazy { ShadowModels.load(File("src/main/assets/shadow/witness.bin").inputStream()) }

    private fun reading(ms: Long, bearing: Double? = 0.0, speed: Double = 8.0) =
        FieldReading(ms, ms, Math.toDegrees(ms * .008 / 6_371_000), 0.0, 4.0, speed, false, bearing)

    private fun decision(fix: FieldReading, lateral: Double, accepted: Boolean = true) =
        SafetySnapshot(
            state = SafetyState.ArmedOnRoute,
            latestFix = fix.fix(),
            distanceFromRouteMetres = abs(lateral),
            lateralMetres = lateral,
        ).decision(fix.receivedMs, accepted, AutomaticContactPolicy())

    @Test fun exportedTreesMatchPythonAndBoundAllCompletions() {
        // Synthetic fixtures from simulation/shadow/export.py. No training records in the test.
        val score = models.margins(FloatArray(76) { it / 32f })
        assertEquals(1.6173836198786296, score.motion, 1e-12)
        assertEquals(-4.188277650504515, score.jointLower, 1e-12)
        assertEquals(7.243068984910593, score.jointUpper, 1e-12)
        assertEquals(-8.832683715120067, score.protectLower, 1e-12)
        assertEquals(12.248421860951398, score.protectUpper, 1e-12)
        assertEquals("ambiguous", score.review(0.5).verdict)
        assertThrows(IllegalArgumentException::class.java) { models.margins(FloatArray(76) { Float.NaN }) }
        assertThrows(IllegalArgumentException::class.java) { ShadowModels.load("HSW1".byteInputStream()) }
    }

    @Test fun onlyDefiniteVetoOnCoveredQuietTurnRejects() {
        val ambiguous = ShadowMargins(-5.2, -7.0, -5.0, -10.0, -6.0)
        assertEquals("ambiguous", ambiguous.review(0.2).verdict)
        assertEquals("reject", ambiguous.copy(jointUpper = -5.001).review(0.2).verdict)
        assertEquals("reject", ambiguous.copy(protectUpper = -6.001).review(0.2).verdict)
        assertEquals("retain", ambiguous.copy(motion = -5.0, protectLower = -6.0).review(0.2).verdict)
        val low = ambiguous.copy(protectUpper = -7.0).review(0.12)
        assertEquals("ineligible", low.verdict)
        assertFalse(low.eligible)
    }

    @Test fun wrappedCourseAndGyroMatchWitnessAndSklearn() {
        val scorer = ShadowScorer(models)
        val events = (0..20).map { t ->
            val fix = reading(1_000L * t, (350 + 1.7 * t + .51 * t * t) % 360, 7 + sin(.35 * t))
            val yaw = Math.toRadians(-(1.53 + (2 * t - 1) * .5))
            scorer.score(fix, decision(fix, 10 + t * t * .2), yaw, 500.0)
        }
        val event = events.last()
        assertEquals(17, event.fourSecondPairs)
        assertEquals(1.0814452, event.rotationMatch!!, 1e-6)
        assertEquals(5.280824527129462, event.motionMargin!!, 1e-9)
        assertEquals(10_000L, event.rotation.alarmMs)
        assertEquals(20_000L, event.motion.alarmMs)
        assertEquals("ineligible", event.review?.verdict)
        assertTrue(events.dropLast(1).all { it.motionMargin == null })
        assertNull(event.satellite.alarmMs)
    }

    @Test fun sparseCallbacksSupportRotationWithoutFabricatingDenseModelInputs() {
        val scorer = ShadowScorer(models)
        val result = (0..5).map { i ->
            val fix = reading(i * 3_500L, i * 10.0)
            scorer.score(fix, decision(fix, 40.0), Math.toRadians(-10.0))
        }.last()
        assertEquals(10_500L, result.gps.alarmMs)
        assertEquals(14_000L, result.rotation.alarmMs)
        assertTrue("regular_cadence" in result.unavailable)
        assertNull(result.motionMargin)
        assertNull(result.review)
        assertNull(result.motion.alarmMs)
    }

    @Test fun gpsAndContactClocksUseReceiptTimeAndRealFollowUpEvidence() {
        val scorer = ShadowScorer()
        val results = (0..35).map { i ->
            val ms = i * 1_000L
            val fix = reading(ms).copy(receivedMs = ms + 500)
            scorer.score(fix, decision(fix, 80.0))
        }
        assertNull(results[9].gps.alarmMs)
        assertEquals(ShadowOutcome(10_500, 20_500, 35_500), results.last().gps)
        assertNull(results.last().motionMargin)
        assertNull(results.last().rotation.alarmMs)
        assertTrue("raw_velocity" in results.last().unavailable)
        assertTrue("exact_conservative_review" in results.last().unavailable)
    }

    @Test fun gapsSideChangesRejectedAndAmbiguousFixesCannotCompleteSupport() {
        val scorer = ShadowScorer()
        for (t in listOf(0L, 1, 2, 3, 4, 5, 12, 13, 14, 15, 16, 17, 18, 19, 20, 21, 22, 23, 24, 25, 26)) {
            val fix = reading(t * 1_000)
            val projected = decision(fix, if (t < 21) 70.0 else -70.0, t != 20L).copy(ambiguous = t == 25L)
            val event = scorer.score(fix, projected)
            assertNull(event.gps.alarmMs)
            if (t == 26L) assertEquals(1, event.sameSideFixes)
        }
    }

    @Test fun satelliteNeedsContinuousIndependentVelocityAndHonorsLag() {
        fun replay(missing: Int? = null, drift: Double = 0.0): List<ShadowDecision> {
            val scorer = ShadowScorer()
            return (0..15).map { i ->
                val ms = i * 1_000L
                val fix = reading(ms)
                val velocity = if (i == missing) null else ShadowVelocity(0.0, 8.0 + drift, ms)
                scorer.score(fix, decision(fix, i * 2.0), satellite = velocity)
            }
        }
        val good = replay()
        assertNull(good[5].satelliteSupportMs)
        assertNotNull(good[6].satelliteSupportMs)
        assertEquals(14_000L, good.last().satellite.alarmMs)
        assertEquals(good.last().satellite, good.last().conservative)
        assertNull(replay(missing = 3).last().satellite.alarmMs)
        assertNull(replay(drift = 3.0).last().satellite.alarmMs)
    }
}
