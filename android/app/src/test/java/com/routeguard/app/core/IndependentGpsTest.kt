package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test
import kotlin.math.PI

class IndependentGpsTest {
    private val road = listOf(GeoPoint(.0,.0), GeoPoint(.0,.04))
    private val scale = 6371000 * PI / 180
    private fun fix(t: Long, side: Double, age: Long = 50) =
        LocationFix(GeoPoint(side / scale, (100 + t*.008)/scale), t, 4.0, 8.0, age)

    @Test fun independentClockAddsAnImmediateAlarmButNeverASecondClockOrContactProof() {
        val machine = SafetyStateMachine(road)
        val sparse = IndependentGps(road)
        val contacts = AutomaticContactPolicy()
        var alarms = 0
        for (i in 0..13) {
            val t = i*3000L
            // A dense sample right before each grid tick changes the primary's route history.
            if (i>0) {
                val extra = fix(t-400, 0.0)
                machine.accept(extra)
                assertThat(sparse.observe(machine,extra,t-350).state.isIncident).isFalse()
            }
            val f=fix(t,20.0)
            val primary = machine.accept(f)
            assertThat(primary.state.isIncident).isFalse()
            val result = sparse.observe(machine,f,t+50)
            contacts.observe(result)
            if (SafetyEffect.StartAlarm in result.effects) alarms++
        }
        assertThat(alarms).isEqualTo(1)
        assertThat(machine.snapshot.alarmStartedAtMillis).isEqualTo(39050L)
        assertThat(contacts.eligible).isFalse()
        assertThat(machine.tick(49049,true).state).isEqualTo(SafetyState.ConfirmedDeviationAlarm)
        assertThat(machine.tick(49050,true).state).isEqualTo(SafetyState.FinalWarning)
        assertThat(contacts.stage(machine.snapshot.state)).isNull()
    }

    @Test fun otherwiseQualifyingSparseAlarmExpiresAfterThreeSeconds() {
        for (delay in listOf(3000L, 3001L)) {
            val machine = SafetyStateMachine(road)
            val sparse = IndependentGps(road)
            for (i in 0..13) {
                val time = i * 3000L
                if (i > 0) {
                    val extra = fix(time - 400, 0.0)
                    machine.accept(extra)
                    sparse.observe(machine, extra, time - 350)
                }
                val current = fix(time, 20.0)
                assertThat(machine.accept(current).state.isIncident).isFalse()
                sparse.observe(machine, current, time + if (i == 13) delay else 50L)
            }
            assertThat(machine.snapshot.state.isIncident).isEqualTo(delay == 3000L)
        }
    }

    @Test fun primaryAlarmsAreNeverHeldAndCopiedFixesCannotTrigger() {
        val machine = SafetyStateMachine(road)
        val sparse = IndependentGps(road)
        for (i in 0..25) {
            val f=fix(i*1000L,100.0)
            val primary=machine.accept(f)
            assertThat(sparse.observe(machine,f,f.elapsedRealtimeMillis+50)).isSameInstanceAs(primary)
            if (primary.state.isIncident) return
            assertThat(sparse.observe(machine, f.copy(),f.elapsedRealtimeMillis+100)).isSameInstanceAs(primary)
        }
        throw AssertionError("missing primary alarm")
    }
}
