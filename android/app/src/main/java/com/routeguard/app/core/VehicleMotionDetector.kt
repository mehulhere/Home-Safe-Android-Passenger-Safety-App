package com.routeguard.app.core

enum class MotionEvent { None, Stopped, Moving }

class VehicleMotionDetector {
    private var stoppedCandidateAt: Long? = null
    private var stoppedAnnounced = false
    private var lastSpeedAtMillis: Long? = null

    fun accept(elapsedRealtimeMillis: Long, speedMetresPerSecond: Double?): MotionEvent {
        if (speedMetresPerSecond == null) {
            stoppedCandidateAt = null
            return MotionEvent.None
        }
        val lastSpeedAt = lastSpeedAtMillis
        lastSpeedAtMillis = elapsedRealtimeMillis
        if (lastSpeedAt != null && elapsedRealtimeMillis - lastSpeedAt > StopConfirmationMillis) {
            stoppedCandidateAt = null
        }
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

