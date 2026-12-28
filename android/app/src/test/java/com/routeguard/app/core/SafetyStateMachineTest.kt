package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class SafetyStateMachineTest {
    private val route = listOf(GeoPoint(28.6139, 77.2090), GeoPoint(28.6239, 77.2090))

    @Test
    fun oneOffRouteReadingDoesNotConfirmDeviation() {
        val machine = SafetyStateMachine(route)
        machine.accept(fix(at = 0, longitude = 77.2100))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.SuspectedDeviation)
        assertThat(machine.snapshot.effects).isEmpty()
    }

    @Test
    fun confirmsAfterFiveSecondsAndThreeReliableReadings() {
        val machine = SafetyStateMachine(route)
        machine.accept(fix(at = 0, longitude = 77.2100))
        machine.accept(fix(at = 2_000, longitude = 77.2100))
        machine.accept(fix(at = 5_000, longitude = 77.2100))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.StartAlarm)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.StartEvidenceCapture)
    }

    @Test
    fun delayedConfirmationStartsTheCountdownWhenTheAlarmCanFirstSound() {
        val machine = SafetyStateMachine(route)
        machine.accept(fix(at = 0, longitude = 77.2100).copy(ageMillis = 8_000))
        machine.accept(fix(at = 2_000, longitude = 77.2100).copy(ageMillis = 8_000))
        machine.accept(fix(at = 5_000, longitude = 77.2100).copy(ageMillis = 8_000))

        assertThat(machine.snapshot.alarmStartedAtMillis).isEqualTo(13_000)
        assertThat(machine.tick(22_999, moving = true).state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(machine.tick(23_000, moving = true).state).isEqualTo(SafetyState.FinalWarning)
        assertThat(machine.tick(37_999, moving = true).state).isEqualTo(SafetyState.FinalStopVerification)
        assertThat(machine.tick(38_000, moving = true).state).isEqualTo(SafetyState.EmergencyEscalation)
    }

    @Test
    fun restoredFinalWarningUsesTheExistingDeadline() {
        val machine = SafetyStateMachine(route)
        val restored = machine.restoreIncident(SafetyState.FinalWarning, 5_000, 20_000, null)

        assertThat(restored.state).isEqualTo(SafetyState.FinalWarning)
        assertThat(restored.alarmStartedAtMillis).isEqualTo(5_000)
        assertThat(machine.tick(25_000, moving = false).state).isEqualTo(SafetyState.FinalStopVerification)
        assertThat(machine.tick(30_000, moving = false).effects).contains(SafetyEffect.SendEmergencyAlert)
    }

    @Test
    fun onRouteReadingResetsSuspectedDeviation() {
        val machine = SafetyStateMachine(route)
        machine.accept(fix(at = 0, longitude = 77.2100))
        machine.accept(fix(at = 3_000, longitude = 77.2090))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun escalatesAtTenTwentyAndTwentyFiveSecondsWhileMoving() {
        val machine = confirmedMachine()
        machine.tick(15_000, moving = true)
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.FinalWarning)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.SendEarlyWarning)

        machine.tick(25_000, moving = true)
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.FinalStopVerification)

        machine.tick(30_000, moving = true)
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.EmergencyEscalation)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.SendEmergencyAlert)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.OpenEmergencyDialer)
    }

    @Test
    fun fiveSecondsBelowThresholdMarksVehicleStopped() {
        val machine = confirmedMachine()
        machine.accept(fix(at = 6_000, longitude = 77.2100, speedMps = 1.0))
        machine.accept(fix(at = 11_000, longitude = 77.2100, speedMps = 1.0))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.StoppedAfterAlarm)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.AnnounceVehicleStopped)
    }

    @Test
    fun inaccurateReadingIsIgnored() {
        val machine = SafetyStateMachine(route)
        machine.accept(fix(at = 0, longitude = 77.2200, accuracy = 70.0))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun staleReadingIsIgnoredWithoutReplacingLastGoodFix() {
        val machine = SafetyStateMachine(route)
        val accepted = fix(at = 1_000, longitude = 77.2090)
        machine.accept(accepted)

        val snapshot = machine.accept(fix(at = 2_000, longitude = 77.2200).copy(ageMillis = 10_001))

        assertThat(snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
        assertThat(snapshot.latestFix).isEqualTo(accepted)
    }

    @Test
    fun impossibleTeleportAndNonIncreasingTimestampsAreIgnored() {
        val machine = SafetyStateMachine(route)
        val accepted = fix(at = 1_000, longitude = 77.2090)
        machine.accept(accepted)

        assertThat(machine.accept(fix(at = 1_000, longitude = 77.20901)).latestFix).isEqualTo(accepted)
        assertThat(machine.accept(fix(at = 2_000, longitude = 78.0)).latestFix).isEqualTo(accepted)
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun exactlyOnCorridorBoundaryRemainsOnRoute() {
        val machine = SafetyStateMachine(listOf(GeoPoint(0.0, 0.0), GeoPoint(0.0, .01)))
        val latitudeOffset = Math.toDegrees(35.0 / 6_371_000.0)

        machine.accept(
            LocationFix(
                point = GeoPoint(latitudeOffset, .005),
                elapsedRealtimeMillis = 0,
                accuracyMetres = 0.0,
                speedMetresPerSecond = 8.0,
                ageMillis = 0,
            ),
        )

        assertThat(machine.snapshot.distanceFromRouteMetres).isWithin(1e-9).of(35.0)
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun fiveSecondsWithoutThreeReadingsDoesNotConfirm() {
        val machine = SafetyStateMachine(route)
        machine.accept(fix(at = 0, longitude = 77.2100))
        machine.accept(fix(at = 5_000, longitude = 77.2100))

        assertThat(machine.snapshot.state).isEqualTo(SafetyState.SuspectedDeviation)
    }

    @Test
    fun longGpsOutageRequiresFreshFiveSecondDeviationConfirmation() {
        val machine = SafetyStateMachine(route)
        machine.accept(fix(at = 0, longitude = 77.2100))
        machine.accept(fix(at = 3_000, longitude = 77.2100).copy(ageMillis = 20_000))

        val recovered = machine.accept(fix(at = 60_000, longitude = 77.2100))
        assertThat(recovered.state).isEqualTo(SafetyState.SuspectedDeviation)
        assertThat(recovered.deviationStartedAtMillis).isEqualTo(60_000)

        assertThat(machine.accept(fix(at = 62_000, longitude = 77.2100)).state)
            .isEqualTo(SafetyState.SuspectedDeviation)
        assertThat(machine.accept(fix(at = 65_000, longitude = 77.2100)).state)
            .isEqualTo(SafetyState.ConfirmedDeviationAlarm)
    }

    @Test
    fun briefGpsStutterPreservesContinuousDeviationConfirmation() {
        val machine = SafetyStateMachine(route)

        machine.accept(fix(at = 0, longitude = 77.2100))
        machine.accept(fix(at = 4_000, longitude = 77.2100))
        val confirmed = machine.accept(fix(at = 5_000, longitude = 77.2100))

        assertThat(confirmed.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(confirmed.effects).contains(SafetyEffect.StartAlarm)
    }

    @Test
    fun gpsOutageResetsPartialStopConfirmation() {
        val machine = confirmedMachine()
        machine.accept(fix(at = 6_000, longitude = 77.2100, speedMps = 1.0))

        val recovered = machine.accept(fix(at = 12_000, longitude = 77.2100, speedMps = 1.0))
        assertThat(recovered.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(recovered.stoppedDurationMillis).isEqualTo(0)

        assertThat(machine.accept(fix(at = 17_000, longitude = 77.2100, speedMps = 1.0)).state)
            .isEqualTo(SafetyState.StoppedAfterAlarm)
    }

    @Test
    fun gpsOutageDuringAlarmStillEscalatesWithoutAssumingVehicleStopped() {
        val machine = confirmedMachine()
        val latestGoodFix = machine.snapshot.latestFix

        machine.accept(fix(at = 12_000, longitude = 77.2100, speedMps = 0.0).copy(accuracyMetres = 80.0))
        val emergency = machine.tick(30_000, moving = false)

        assertThat(emergency.state).isEqualTo(SafetyState.EmergencyEscalation)
        assertThat(emergency.latestFix).isSameInstanceAs(latestGoodFix)
        assertThat(emergency.effects).contains(SafetyEffect.SendEmergencyAlert)
    }

    @Test
    fun effectsAreEmittedOnlyOnTransition() {
        val machine = confirmedMachine()

        assertThat(machine.accept(fix(at = 6_000, longitude = 77.2100)).effects).isEmpty()
        assertThat(machine.tick(14_999, moving = true).effects).isEmpty()
        assertThat(machine.tick(15_000, moving = true).effects).containsExactly(
            SafetyEffect.SendEarlyWarning,
            SafetyEffect.SpeakFinalWarning,
        )
        assertThat(machine.tick(16_000, moving = true).effects).isEmpty()
    }

    @Test
    fun movingReadingResetsPartialStopConfirmation() {
        val machine = confirmedMachine()
        machine.accept(fix(at = 6_000, longitude = 77.2100, speedMps = 1.0))
        machine.accept(fix(at = 10_000, longitude = 77.2100, speedMps = 8.0))
        machine.accept(fix(at = 14_000, longitude = 77.2100, speedMps = 1.0))

        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(machine.snapshot.stoppedDurationMillis).isEqualTo(0)
    }

    @Test
    fun exactSpeedThresholdCountsAsMoving() {
        val machine = confirmedMachine()
        val threshold = 5.0 / 3.6
        machine.accept(fix(at = 6_000, longitude = 77.2100, speedMps = threshold))
        machine.accept(fix(at = 11_000, longitude = 77.2100, speedMps = threshold))

        assertThat(machine.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
    }

    @Test
    fun ticksBeforeEachDeadlineDoNotEscalate() {
        val machine = confirmedMachine()

        assertThat(machine.tick(14_999, moving = true).state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(machine.tick(24_999, moving = true).state).isEqualTo(SafetyState.FinalWarning)
        assertThat(machine.tick(29_999, moving = true).state).isEqualTo(SafetyState.FinalStopVerification)
    }

    @Test
    fun speedlessMovementOverTenMetresDoesNotCountAsStopped() {
        val machine = confirmedMachine()
        machine.accept(fix(at = 6_000, longitude = 77.2100, speedMps = null))
        machine.accept(fix(at = 11_000, longitude = 77.2102, speedMps = null))
        assertThat(machine.snapshot.state).isNotEqualTo(SafetyState.StoppedAfterAlarm)
    }

    @Test
    fun speedlessCreepingAcrossSeveralSmallStepsDoesNotCountAsStopped() {
        val machine = confirmedMachine()
        machine.accept(fix(at = 6_000, longitude = 77.21000, speedMps = null))
        machine.accept(fix(at = 8_500, longitude = 77.21008, speedMps = null))
        machine.accept(fix(at = 11_000, longitude = 77.21016, speedMps = null))

        assertThat(machine.snapshot.state).isNotEqualTo(SafetyState.StoppedAfterAlarm)
    }

    @Test
    fun delayedTickerCatchesUpToEmergencyWithoutExtraDelay() {
        val machine = confirmedMachine()

        machine.tick(30_000, moving = true)

        assertThat(machine.snapshot.state).isEqualTo(SafetyState.EmergencyEscalation)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.SendEarlyWarning)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.SpeakFinalWarning)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.SendEmergencyAlert)
        assertThat(machine.snapshot.effects).contains(SafetyEffect.OpenEmergencyDialer)
    }

    @Test
    fun movementAfterAConfirmedStopRearmsTheAlarmAndEscalation() {
        val machine = confirmedMachine()
        machine.accept(fix(at = 6_000, longitude = 77.2100, speedMps = 1.0))
        machine.accept(fix(at = 11_000, longitude = 77.2100, speedMps = 1.0))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.StoppedAfterAlarm)

        val resumed = machine.tick(12_000, moving = true)
        assertThat(resumed.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(resumed.effects).containsAtLeast(
            SafetyEffect.StartAlarm,
            SafetyEffect.SpeakStopRequest,
            SafetyEffect.StrongVibration,
        )

        assertThat(machine.tick(30_000, moving = true).state).isEqualTo(SafetyState.EmergencyEscalation)
    }

    @Test
    fun speedlessDisplacementAfterAConfirmedStopRearmsTheAlarm() {
        val machine = confirmedMachine()
        machine.accept(fix(at = 6_000, longitude = 77.2100, speedMps = null))
        machine.accept(fix(at = 11_000, longitude = 77.2100, speedMps = null))
        assertThat(machine.snapshot.state).isEqualTo(SafetyState.StoppedAfterAlarm)

        val moved = machine.accept(fix(at = 13_000, longitude = 77.2102, speedMps = null))

        assertThat(moved.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(moved.effects).contains(SafetyEffect.StartAlarm)
    }

    @Test
    fun invalidCoordinatesAndNegativeAccuracyDoNotReplaceTrustedFix() {
        val machine = SafetyStateMachine(route)
        val accepted = fix(at = 1_000, longitude = 77.2090)
        machine.accept(accepted)

        assertThat(machine.accept(fix(at = 2_000, longitude = 77.2090, accuracy = -1.0)).latestFix)
            .isSameInstanceAs(accepted)
        assertThat(machine.accept(fix(at = 3_000, longitude = Double.NaN)).latestFix)
            .isSameInstanceAs(accepted)
    }

    @Test
    fun restoredVerificationCannotLoseItsProgressWhenTheClockMovesBack() {
        val machine = SafetyStateMachine(route)
        machine.restoreIncident(SafetyState.FinalStopVerification, 50_000, 50_000, null)
        assertThat(machine.tick(54_999, false).state).isEqualTo(SafetyState.FinalStopVerification)
        assertThat(machine.tick(55_000, false).effects).contains(SafetyEffect.SendEmergencyAlert)
        assertThat(machine.tick(55_001, false).effects).isEmpty()
    }

    @Test
    fun restoredStopIgnoresBufferedMotionAndUsesFreshDisplacementWithoutASavedAnchor() {
        val machine = SafetyStateMachine(route)
        machine.restoreIncident(SafetyState.StoppedAfterAlarm, 1_000, 40_000, null)
        assertThat(machine.accept(fix(39_999, 77.21)).latestFix).isNull()
        assertThat(machine.tick(40_000, false).effects).isEmpty()
        assertThat(machine.accept(fix(41_000, 77.21, speedMps = null)).state).isEqualTo(SafetyState.StoppedAfterAlarm)
        assertThat(machine.accept(fix(42_000, 77.2102, speedMps = null)).effects).contains(SafetyEffect.StartAlarm)
        assertThat(machine.tick(42_000, false).effects).contains(SafetyEffect.SendEmergencyAlert)
    }

    @Test
    fun firstFreshSpeedlessFixAnchorsTheRestoredAlarmStopWindow() {
        val machine = SafetyStateMachine(route)
        machine.restoreIncident(SafetyState.FinalWarning, 1_000, 12_000, null)
        fun sample(at: Long) = machine.accept(fix(at, 77.21, speedMps = null))
        assertThat(sample(11_999).latestFix).isNull()
        assertThat(sample(12_000).stoppedDurationMillis).isEqualTo(0)
        assertThat(sample(16_999).state).isEqualTo(SafetyState.FinalWarning)
        val stopped = sample(17_000)
        assertThat(stopped.stoppedDurationMillis).isEqualTo(5_000)
        assertThat(stopped.state).isEqualTo(SafetyState.StoppedAfterAlarm)
        assertThat(stopped.effects).containsExactly(SafetyEffect.AnnounceVehicleStopped)
    }

    @Test
    fun anotherOutageRestartsDistantRecoveryCorroboration() {
        val machine = SafetyStateMachine(route)
        val trusted = fix(1_000, 77.2090)
        machine.accept(trusted)
        assertThat(machine.accept(fix(11_000, 77.2140)).latestFix).isSameInstanceAs(trusted)
        val replacement = fix(16_001, 77.2160)
        assertThat(machine.accept(replacement).latestFix).isSameInstanceAs(trusted)
        assertThat(machine.accept(fix(16_000, 77.2160)).latestFix).isSameInstanceAs(trusted)
        val coherent = fix(21_001, 77.2161)
        assertThat(machine.accept(coherent).latestFix).isSameInstanceAs(coherent)
        assertThat(machine.snapshot.deviationStartedAtMillis).isEqualTo(21_001)
    }

    private fun confirmedMachine(): SafetyStateMachine {
        return SafetyStateMachine(route).also {
            it.accept(fix(at = 0, longitude = 77.2100))
            it.accept(fix(at = 2_000, longitude = 77.2100))
            it.accept(fix(at = 5_000, longitude = 77.2100))
        }
    }

    private fun fix(
        at: Long,
        longitude: Double,
        accuracy: Double = 10.0,
        speedMps: Double? = 8.0,
    ) = LocationFix(
        point = GeoPoint(28.6145, longitude),
        elapsedRealtimeMillis = at,
        accuracyMetres = accuracy,
        speedMetresPerSecond = speedMps,
        ageMillis = 0,
    )
}
