package com.routeguard.app.field

import com.google.common.truth.Truth.assertThat
import com.routeguard.app.core.*
import java.io.File
import kotlin.math.*
import org.junit.Test

class LiveFusionTest {
    private val models by lazy { ShadowModels.load(File("src/main/assets/shadow/witness.bin").inputStream()) }

    private fun replay(
        gpsOnly: Boolean = false,
        omitGyro: Boolean = false,
        omitModel: Boolean = false,
        drift: Boolean = false,
        sparse: Boolean = false,
        reset: Boolean = false,
    ): List<FusionEvidence> {
        val evaluator = FusionEvaluator(if (omitModel) null else models)
        var east = 0.0
        var north = 0.0
        var lastBearing = 0.0
        val frames = mutableListOf<FusionEvidence>()
        for (i in 0..29) {
            val t = i * 1000L
            val heading = Math.toRadians(6.0 * (i - 8).coerceIn(0, 5))
            val vx = 8*sin(heading)
            val vy = 8*cos(heading)
            if (i > 0) {
                east += (vx + 8*sin(lastBearing)) / 2
                north += (vy + 8*cos(lastBearing)) / 2
            }
            if (!gpsOnly) evaluator.velocity(ShadowVelocity(if (drift) 0.0 else vx, vy, t))
            if (reset && i == 19) evaluator.invalidateSatellite()
            val point = FieldReading(t, t+50, Math.toDegrees(north/6371000), Math.toDegrees(east/6371000),
                4.0, 8.0, true, Math.toDegrees(heading))
            if (!sparse || i % 3 == 0) frames += evaluator.evaluate(
                point, true, -east, false, if (omitGyro) null else lastBearing-heading, 500.0,
            )
            lastBearing = heading
        }
        return frames
    }

    @Test fun sameFixRequiresBothMotionAndSatelliteAndFreshReceiverEvidence() {
        val frames = replay()
        val motionOnly = replay(gpsOnly = true)
        val satelliteOnly = replay(omitGyro = true)
        assertThat(frames.any { it.corroborated }).isTrue()
        assertThat(frames.take(20).none { it.corroborated }).isTrue()
        assertThat(motionOnly.any { it.supported && it.motionSupported }).isTrue()
        assertThat(satelliteOnly.any { it.supported && it.verified }).isTrue()
        for (trace in listOf(motionOnly, satelliteOnly, replay(omitModel = true), replay(drift = true),
            replay(sparse = true), replay(reset = true))) {
            assertThat(trace.none { it.corroborated }).isTrue()
        }
        val combined = frames.first { it.corroborated }
        assertThat(combined.copy(freshVelocity = false).corroborated).isFalse()
        assertThat(combined.copy(review = combined.review!!.copy(verdict = "reject")).corroborated).isFalse()
        assertThat(combined.copy(supported = false).corroborated).isFalse()
    }

    @Test fun onlyCurrentFixCanStartOneIncidentAndContactsNeedLaterEvidence() {
        val detector = SafetyStateMachine(listOf(GeoPoint(.0, .0), GeoPoint(.0, .02)))
        val contacts = AutomaticContactPolicy()
        fun fix(t: Long) = LocationFix(GeoPoint(.00015, t*.00000007), t, 4.0, 8.0, 50)
        val old = fix(1_000)
        val current = fix(2_000)
        detector.accept(old)
        detector.accept(current)
        assertThat(detector.confirmFusion(old, 2_100)).isNull()
        assertThat(detector.confirmFusion(current.copy(), 2_100)).isNull()
        assertThat(detector.confirmFusion(current, 2_040)).isNull()
        assertThat(detector.confirmFusion(current, 5_001)).isNull()
        val alarm = checkNotNull(detector.confirmFusion(current, 2_100))
        assertThat(alarm.effects).containsExactly(SafetyEffect.StartAlarm, SafetyEffect.StartEvidenceCapture,
            SafetyEffect.SpeakStopRequest, SafetyEffect.StrongVibration)
        assertThat(detector.confirmFusion(current, 2_200)).isNull()
        assertThat(detector.tick(12_099, true).state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(detector.tick(12_100, true).state).isEqualTo(SafetyState.FinalWarning)
        assertThat(contacts.stage(detector.snapshot.state)).isNull()
        for (t in listOf(13_000L, 16_000L, 19_000L)) {
            contacts.observe(detector.accept(fix(t).copy(point = GeoPoint(.001, t*.00000007))))
        }
        assertThat(contacts.stage(detector.snapshot.state)).isEqualTo("early_warning")
        val emergency = detector.tick(27_100, true)
        assertThat(emergency.effects).contains(SafetyEffect.OpenEmergencyDialer)
        assertThat(contacts.stage(emergency.state)).isEqualTo("emergency")
        assertThat(emergency.alarmStartedAtMillis).isEqualTo(2_100)
    }

    @Test fun baselineIncidentNeverWaitsForOrRestartsOnSensorConfirmation() {
        val detector = SafetyStateMachine(listOf(GeoPoint(.0,.0), GeoPoint(.0,.02)))
        for (i in 0..5) {
            val fix = LocationFix(GeoPoint(.001, i*.0002), i*3_000L, 4.0, 8.0, 0)
            val baseline = detector.accept(fix)
            if (baseline.state.isIncident) {
                assertThat(detector.confirmFusion(fix, i*3_000L+500)).isNull()
                assertThat(detector.snapshot).isSameInstanceAs(baseline)
            }
        }
        assertThat(detector.snapshot.state.isIncident).isTrue()
    }
}
