package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class GpsHealthMonitorTest {
    @Test
    fun signalLossStartsAfterTenSecondsWithoutAnyReliableFix() {
        val monitor = GpsHealthMonitor()
        monitor.start(1_000)

        assertThat(monitor.check(10_999)).isEqualTo(GpsHealthEvent.None)
        assertThat(monitor.check(11_000)).isEqualTo(GpsHealthEvent.SignalLost)
        assertThat(monitor.signalLost).isTrue()
    }

    @Test
    fun intermittentReliableFixesPreventFalseSignalLoss() {
        val monitor = GpsHealthMonitor()
        monitor.start(0)

        assertThat(monitor.onAcceptedFix(8_000)).isEqualTo(GpsHealthEvent.None)
        assertThat(monitor.check(17_999)).isEqualTo(GpsHealthEvent.None)
        assertThat(monitor.onAcceptedFix(18_000)).isEqualTo(GpsHealthEvent.None)
        assertThat(monitor.signalLost).isFalse()
    }

    @Test
    fun signalLossIsAnnouncedOnlyOnceUntilRecovery() {
        val monitor = GpsHealthMonitor(outageMillis = 5_000)
        monitor.start(0)

        assertThat(monitor.check(5_000)).isEqualTo(GpsHealthEvent.SignalLost)
        assertThat(monitor.check(6_000)).isEqualTo(GpsHealthEvent.None)
        assertThat(monitor.check(60_000)).isEqualTo(GpsHealthEvent.None)
    }

    @Test
    fun firstReliableFixAfterOutageAnnouncesRecoveryOnce() {
        val monitor = GpsHealthMonitor(outageMillis = 5_000)
        monitor.start(0)
        monitor.check(5_000)

        assertThat(monitor.onAcceptedFix(7_000)).isEqualTo(GpsHealthEvent.SignalRestored)
        assertThat(monitor.onAcceptedFix(8_000)).isEqualTo(GpsHealthEvent.None)
        assertThat(monitor.signalLost).isFalse()
    }

    @Test
    fun monitorCanDetectAnotherOutageAfterRecovery() {
        val monitor = GpsHealthMonitor(outageMillis = 5_000)
        monitor.start(0)
        monitor.check(5_000)
        monitor.onAcceptedFix(7_000)

        assertThat(monitor.check(12_000)).isEqualTo(GpsHealthEvent.SignalLost)
    }

    @Test
    fun unstartedMonitorDoesNotInventAnOutage() {
        val monitor = GpsHealthMonitor()

        assertThat(monitor.check(Long.MAX_VALUE)).isEqualTo(GpsHealthEvent.None)
    }
}
