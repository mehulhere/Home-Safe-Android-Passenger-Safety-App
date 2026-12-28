package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class AutomaticContactPolicyTest {
    private val policy = AutomaticContactPolicy()
    private val machine = SafetyStateMachine(listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, .1)))
    private fun sample(t: Int, north: Int, accuracy: Double = 8.0, age: Long = 0, speed: Double? = 8.0) {
        val fix = LocationFix(GeoPoint(north / 111195.0, (30 + 8 * t) / 111195.0),
            t * 1000L, accuracy, speed, age)
        val snapshot = machine.accept(fix)
        if (snapshot.latestFix === fix) policy.observe(snapshot)
    }

    @Test fun ordinaryAlarmAndDialerContinueEvenWhenContactsAreHeld() {
        for (t in 0..30) sample(t, 48)
        assertThat(machine.snapshot.alarmStartedAtMillis).isEqualTo(12_000L)
        val raw = machine.tick(38_000, true)
        assertThat(raw.effects).containsAtLeast(SafetyEffect.SendEarlyWarning, SafetyEffect.SendEmergencyAlert,
            SafetyEffect.OpenEmergencyDialer)
        assertThat(policy.stage(raw.state)).isNull()
    }

    @Test fun onlyIndependentPostAlarmFixesCountAndAGapResetsTheProof() {
        for (t in 0..7) sample(t, 110)
        assertThat(policy.eligible).isFalse()
        sample(12, 110, age = 11_000)
        sample(13, 110)
        assertThat(policy.eligible).isFalse()
        sample(14, 110, accuracy = 48.0)
        for (t in 15..19) sample(t, 110)
        assertThat(policy.eligible).isFalse()
        sample(20, 110)
        assertThat(policy.eligible).isTrue()
        assertThat(policy.stage(machine.tick(21_000, true).state)).isEqualTo("early_warning")
        assertThat(policy.stage(machine.tick(30_000, true).state)).isEqualTo("emergency")
    }

    @Test fun lateEvidenceReleasesOnlyCurrentStageAndNeverSendsWhileStopped() {
        for (t in 0..5) sample(t, 100)
        machine.tick(31_000, true)
        assertThat(policy.stage(machine.snapshot.state)).isNull()
        for (t in 32..38) sample(t, 150, speed = null)
        assertThat(policy.stage(machine.snapshot.state)).isEqualTo("emergency")
        assertThat(policy.stage(SafetyState.StoppedAfterAlarm)).isNull()
        assertThat(AutomaticContactPolicy(true).stage(SafetyState.FinalWarning)).isEqualTo("early_warning")
        assertThat(AutomaticContactPolicy().stage(SafetyState.EmergencyEscalation)).isNull()
    }

    @Test fun lowQualityOrStationaryEvidenceDoesNotEnableMessages() {
        for (t in 0..5) sample(t, 100)
        for (t in 6..20) sample(t, 170, accuracy = 42.0)
        for (t in 21..26) {
            sample(t, 150, speed = 0.0)
            assertThat(policy.supportingFixes).isEqualTo(0)
        }
        assertThat(policy.eligible).isFalse()
    }

    @Test fun clearReverseAndParallelMovementCanQualifyInsideCorridor() {
        for (reverse in listOf(true, false)) {
            val trial = AutomaticContactPolicy()
            val detector = SafetyStateMachine(listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, .1)))
            for (t in 0..90 step 3) {
                val east = if (reverse) 1200 - 8*t else 8*t
                val point = GeoPoint(if (reverse) 0.0 else .00019, east / 111195.0)
                trial.observe(detector.accept(LocationFix(point, t*1000L, 7.0, 8.0, 0)))
            }
            assertThat(trial.eligible).isTrue()
        }
    }
}
