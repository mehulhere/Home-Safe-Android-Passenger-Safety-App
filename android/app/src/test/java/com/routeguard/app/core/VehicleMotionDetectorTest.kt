package com.routeguard.app.core

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class VehicleMotionDetectorTest {
    @Test
    fun emitsStoppedAfterFiveContinuousSecondsBelowFiveKmph() {
        val detector = VehicleMotionDetector()
        assertThat(detector.accept(0, 1.0)).isEqualTo(MotionEvent.None)
        assertThat(detector.accept(4_999, 1.0)).isEqualTo(MotionEvent.None)
        assertThat(detector.accept(5_000, 1.0)).isEqualTo(MotionEvent.Stopped)
        assertThat(detector.accept(8_000, 0.5)).isEqualTo(MotionEvent.None)
    }

    @Test
    fun movingAgainAllowsAnotherStoppedEvent() {
        val detector = VehicleMotionDetector()
        detector.accept(0, 1.0)
        detector.accept(5_000, 1.0)
        assertThat(detector.accept(6_000, 8.0)).isEqualTo(MotionEvent.Moving)
        detector.accept(7_000, 1.0)
        assertThat(detector.accept(12_000, 1.0)).isEqualTo(MotionEvent.Stopped)
    }

    @Test
    fun missingSpeedNeverInventsAStop() {
        val detector = VehicleMotionDetector()
        assertThat(detector.accept(0, null)).isEqualTo(MotionEvent.None)
        assertThat(detector.accept(10_000, null)).isEqualTo(MotionEvent.None)
    }

    @Test
    fun missingSpeedAndLongGapsRestartPartialStopConfirmation() {
        val detector = VehicleMotionDetector()
        detector.accept(0, 0.0)
        detector.accept(1_000, null)
        assertThat(detector.accept(5_000, 0.0)).isEqualTo(MotionEvent.None)
        assertThat(detector.accept(11_000, 0.0)).isEqualTo(MotionEvent.None)
        assertThat(detector.accept(16_000, 0.0)).isEqualTo(MotionEvent.Stopped)
    }

    @Test
    fun exactlyFiveKmphCountsAsMoving() {
        val detector = VehicleMotionDetector()
        detector.accept(0, 0.0)
        assertThat(detector.accept(5_000, 5.0 / 3.6)).isEqualTo(MotionEvent.None)
        assertThat(detector.accept(10_000, 0.0)).isEqualTo(MotionEvent.None)
    }

    @Test
    fun stoppedEventIsNotRepeatedUntilMovementResumes() {
        val detector = VehicleMotionDetector()
        detector.accept(0, 0.0)
        assertThat(detector.accept(5_000, 0.0)).isEqualTo(MotionEvent.Stopped)
        assertThat(detector.accept(20_000, 0.0)).isEqualTo(MotionEvent.None)
        assertThat(detector.accept(25_000, 0.0)).isEqualTo(MotionEvent.None)
    }
}
