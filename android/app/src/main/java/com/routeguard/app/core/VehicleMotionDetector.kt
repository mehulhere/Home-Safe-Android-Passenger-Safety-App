package com.routeguard.app.core

enum class MotionEvent { None, Stopped, Moving }

class VehicleMotionDetector {
    private var stoppedCandidateAt: Long? = null
    private var stoppedAnnounced = false

    fun accept(elapsedRealtimeMillis: Long, speedMetresPerSecond: Double?): MotionEvent {
        if (speedMetresPerSecond == null) return MotionEvent.None
        if (speedMetresPerSecond >= StopThresholdMetresPerSecond) {
            stoppedCandidateAt = null
            return if (stoppedAnnounced) {
                stoppedAnnounced = false
                MotionEvent.Moving
            } else {
                MotionEvent.None
            }
        }
        val startedAt = stoppedCandidateAt ?: elapsedRealtimeMillis.also { stoppedCandidateAt = it }
        if (!stoppedAnnounced && elapsedRealtimeMillis - startedAt >= StopConfirmationMillis) {
            stoppedAnnounced = true
            return MotionEvent.Stopped
        }
        return MotionEvent.None
    }

    companion object {
        private const val StopThresholdMetresPerSecond = 5.0 / 3.6
        private const val StopConfirmationMillis = 5_000L
    }
}

