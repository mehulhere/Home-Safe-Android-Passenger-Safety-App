package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class DeviationEvidenceTest {
    private fun point(x: Int, y: Int) = GeoPoint(y / 111195.0, x / 111195.0)
    private val machine = SafetyStateMachine(listOf(point(0, 0), point(5000, 0)))
    private fun fix(t: Int, y: Int, accuracy: Double = 9.0, x: Int = 8 * t) =
        LocationFix(point(x, y), t * 1000L, accuracy, 8.0, 0)

    @Test
    fun shortLateralBiasDoesNotTriggerEmergency() {
        machine.accept(fix(0, 0))
        for (t in 3..12) machine.accept(fix(t, 55 + t % 4))
        assertThat(machine.accept(fix(13, 0)).state).isEqualTo(SafetyState.ArmedOnRoute)
        assertThat(machine.tick(60_000, true).effects).isEmpty()
    }

    @Test
    fun correlatedNoiseJustOutsideTheCorridorNeedsMoreEvidence() {
        for (t in 0..13) machine.accept(fix(t, 41 + t % 5, 23.0))
        assertThat(machine.accept(fix(14, 10)).state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun anActualTurnCanStillConfirmAfterFiveSeconds() {
        for (t in 0..10) machine.accept(fix(t, t * 8, x = 40))
        assertThat(machine.snapshot.effects).contains(SafetyEffect.StartAlarm)
    }

    @Test
    fun modestButPersistentDepartureStillConfirmsWithoutSpeed() {
        for (t in 0..24) machine.accept(fix(t, 48).copy(speedMetresPerSecond = null))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
    }

    @Test
    fun isolatedBadRecoveryFixCannotPoisonTheTrustedLocation() {
        val trusted = fix(0, 0)
        machine.accept(trusted)
        assertThat(machine.accept(fix(20, 1400)).latestFix).isSameInstanceAs(trusted)
        for (t in 21..30) {
            val next = fix(t, if (t == 23 || t == 25) 1400 else 0)
            val result = machine.accept(next)
            if (t != 23 && t != 25) assertThat(result.latestFix).isSameInstanceAs(next)
            assertThat(result.state).isEqualTo(SafetyState.ArmedOnRoute)
        }
    }

    @Test
    fun genuineDepartureDuringBlackoutIsNotLockedOut() {
        machine.accept(fix(0, 0))
        for (t in 20..27) machine.accept(fix(t, 1100))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
    }

    @Test
    fun stationaryColdStartWithBiasedLocationDoesNotProveTravel() {
        for (t in 0..30) {
            val fix = fix(t, 46, 10.0, 40).copy(speedMetresPerSecond = 0.0)
            assertThat(machine.accept(fix).state).isEqualTo(SafetyState.SuspectedDeviation)
        }
        assertThat(machine.accept(fix(31, 20, x = 50)).state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun stationaryColdStartCannotBlockRealMovementAway() {
        for (t in 0..30) machine.accept(fix(t, 46, x = 40).copy(speedMetresPerSecond = 0.0))
        for (t in 31..36) machine.accept(fix(t, 46 + 8 * (t - 30), x = 40))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
    }

    @Test
    fun singleSpikeDuringAnOffsetDoesNotEstablishAnOutwardHeading() {
        machine.accept(fix(0, 0))
        for ((i, y) in listOf(58, 57, 51, 63, 72, 83, 69, 72, 65, 8).withIndex()) {
            machine.accept(fix(i + 3, y, 11.5))
        }
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun aLongerOutageDoesNotMakeADistantBadFixTrustworthy() {
        val trusted = fix(0, 0)
        machine.accept(trusted)
        assertThat(machine.accept(fix(55, 1400)).latestFix).isSameInstanceAs(trusted)
        val next = fix(58, 0)
        assertThat(machine.accept(next).latestFix).isSameInstanceAs(next)
    }

    @Test
    fun repeatedCoordinatesWithoutMotionCannotTurnOneBadFixIntoAnAlarm() {
        for (speed in listOf(null, 0.0)) {
            val trip = SafetyStateMachine(listOf(point(0, 0), point(5000, 0)))
            trip.accept(fix(0, 0))
            for (t in 4..30) {
                val frozen = fix(t, 120, x = 30).copy(speedMetresPerSecond = speed)
                assertThat(trip.accept(frozen).state).isEqualTo(SafetyState.SuspectedDeviation)
            }
            assertThat(trip.tick(31_000, moving = false).effects).isEmpty()
            // Genuine motion can corroborate the departure even without a speed estimate.
            val moved = fix(32, 138, x = 30).copy(speedMetresPerSecond = null)
            assertThat(trip.accept(moved).effects).contains(SafetyEffect.StartAlarm)
        }
    }

    @Test
    fun lowMotionAfterRepeatedDriftNeedsMoreEvidence() {
        // The GPS track accumulates more distance than the speed readings support.
        for (i in 0..6) machine.accept(fix(3 * i, 0, 15.0, 34 * i))
        for (t in 21..26) {
            machine.accept(fix(t, 45 + 10 * (t - 21), 15.0, 204).copy(speedMetresPerSecond = 2.0))
        }
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.SuspectedDeviation)
        assertThat(machine.accept(fix(27, 0, 15.0, 216)).state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun disagreementCannotSuppressASustainedDepartureOrSurviveALongGap() {
        for (gap in listOf(false, true)) {
            val trip = SafetyStateMachine(listOf(point(0, 0), point(5000, 0)))
            for (i in 0..6) trip.accept(fix(3 * i, 0, 15.0, 34 * i))
            val start = if (gap) 30 else 21
            for (i in 0..5) {
                trip.accept(fix(start + i, 45 + 10 * i, 15.0, 204).copy(speedMetresPerSecond = 2.0))
            }
            if (!gap) {
                for (i in 6..20) trip.accept(fix(start + i, 95, 15.0, 204 + 8 * (i - 5)))
            }
            assertThat(trip.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        }
    }

    @Test
    fun aRealTurnCanOutrunAStaleSpeedEstimateWithoutPriorDrift() {
        for (i in 0..6) machine.accept(fix(3 * i, 0, 15.0, 24 * i))
        // Reported speed lags acceleration on the turn, after a coherent approach.
        for (i in 0..5) machine.accept(fix(21 + i, 42 + 17 * i, 15.0, 144))
        assertThat(machine.snapshot.effects).contains(SafetyEffect.StartAlarm)
    }

    @Test
    fun confirmedMotionBeyondCombinedUncertaintyOverridesEarlierDrift() {
        for (i in 0..6) machine.accept(fix(3 * i, 0, 15.0, 34 * i))
        for (t in 21..26) machine.accept(fix(t, 45 + 10 * (t - 21), 15.0, 204))
        assertThat(machine.snapshot.effects).contains(SafetyEffect.StartAlarm)
    }
}
