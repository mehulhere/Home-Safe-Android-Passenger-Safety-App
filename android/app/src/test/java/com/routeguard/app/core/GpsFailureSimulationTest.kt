package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import kotlin.random.Random
import org.junit.Test

class GpsFailureSimulationTest {
    private val route = listOf(GeoPoint(28.6139, 77.2090), GeoPoint(28.6239, 77.2090))

    @Test
    fun urbanCanyonNoiseWarnsAboutGpsButDoesNotTriggerSafetyAlarm() {
        val simulation = Simulation(route)
        simulation.start(0)
        simulation.fix(at = 0, longitude = 77.2090)

        simulation.fix(at = 3_000, longitude = 77.2200, accuracy = 80.0)
        simulation.fix(at = 6_000, longitude = 77.2200, age = 20_000)
        simulation.fix(at = 9_000, longitude = 78.0000)

        assertThat(simulation.checkGps(9_999)).isEqualTo(GpsHealthEvent.None)
        assertThat(simulation.checkGps(10_000)).isEqualTo(GpsHealthEvent.SignalLost)
        assertThat(simulation.machine.snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
        assertThat(simulation.machine.snapshot.effects).isEmpty()

        assertThat(simulation.fix(at = 12_000, longitude = 77.2090)).isEqualTo(GpsHealthEvent.SignalRestored)
        assertThat(simulation.machine.snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
    }

    @Test
    fun tunnelDuringPossibleDeviationRestartsTheFiveSecondProofAfterRecovery() {
        val simulation = Simulation(route)
        simulation.start(0)
        simulation.fix(at = 0, longitude = 77.2100)

        assertThat(simulation.checkGps(10_000)).isEqualTo(GpsHealthEvent.SignalLost)
        assertThat(simulation.fix(at = 15_000, longitude = 77.2100)).isEqualTo(GpsHealthEvent.SignalRestored)
        assertThat(simulation.machine.snapshot.deviationStartedAtMillis).isEqualTo(15_000)

        simulation.fix(at = 17_000, longitude = 77.2100)
        assertThat(simulation.machine.snapshot.state).isEqualTo(SafetyState.SuspectedDeviation)
        simulation.fix(at = 20_000, longitude = 77.2100)
        assertThat(simulation.machine.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
    }

    @Test
    fun gpsFailureAfterConfirmedDeviationDoesNotCancelEmergencyEscalation() {
        val simulation = Simulation(route)
        simulation.start(0)
        simulation.fix(at = 0, longitude = 77.2100)
        simulation.fix(at = 2_000, longitude = 77.2100)
        simulation.fix(at = 5_000, longitude = 77.2100)
        assertThat(simulation.machine.snapshot.state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)

        assertThat(simulation.checkGps(15_000)).isEqualTo(GpsHealthEvent.SignalLost)
        val emergency = simulation.machine.tick(30_000, moving = false)

        assertThat(emergency.state).isEqualTo(SafetyState.EmergencyEscalation)
        assertThat(emergency.effects).containsAtLeast(
            SafetyEffect.SendEarlyWarning,
            SafetyEffect.SendEmergencyAlert,
            SafetyEffect.OpenEmergencyDialer,
        )
    }

    @Test
    fun hundredsOfJitteryAndOccasionallyBadReadingsDoNotCreateFalseDeviation() {
        val random = Random(20260818)
        val simulation = Simulation(route)
        simulation.start(0)

        repeat(300) { index ->
            val at = index * 1_000L
            assertThat(simulation.checkGps(at)).isEqualTo(GpsHealthEvent.None)
            if (index % 17 == 0) {
                simulation.fix(at, longitude = 77.2150, accuracy = 90.0)
            } else if (index % 29 == 0) {
                simulation.fix(at, longitude = 77.2150, age = 15_000)
            } else {
                val jitter = random.nextDouble(-0.00020, 0.00020)
                simulation.fix(at, longitude = 77.2090 + jitter, accuracy = random.nextDouble(5.0, 25.0))
                assertThat(simulation.machine.snapshot.latestFix?.elapsedRealtimeMillis).isEqualTo(at)
            }
        }

        assertThat(simulation.machine.snapshot.state).isEqualTo(SafetyState.ArmedOnRoute)
        assertThat(simulation.health.signalLost).isFalse()
    }

    private class Simulation(route: List<GeoPoint>) {
        val machine = SafetyStateMachine(route)
        val health = GpsHealthMonitor()

        fun start(at: Long) = health.start(at)

        fun checkGps(at: Long): GpsHealthEvent = health.check(at)

        fun fix(
            at: Long,
            longitude: Double,
            accuracy: Double = 10.0,
            age: Long = 0,
            speed: Double? = 8.0,
        ): GpsHealthEvent {
            val fix = LocationFix(
                point = GeoPoint(28.6145, longitude),
                elapsedRealtimeMillis = at,
                accuracyMetres = accuracy,
                speedMetresPerSecond = speed,
                ageMillis = age,
            )
            val snapshot = machine.accept(fix)
            return if (snapshot.latestFix === fix) health.onAcceptedFix(at) else GpsHealthEvent.None
        }
    }
}
