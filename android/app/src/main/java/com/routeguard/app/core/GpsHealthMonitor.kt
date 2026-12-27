package com.routeguard.app.core

enum class GpsHealthEvent {
    None,
    SignalLost,
    SignalRestored,
}

class GpsHealthMonitor(
    private val outageMillis: Long = 10_000L,
) {
    private var lastAcceptedFixAtMillis: Long? = null

    var signalLost: Boolean = false
        private set

    fun start(nowMillis: Long) {
        lastAcceptedFixAtMillis = nowMillis
        signalLost = false
    }

    fun onAcceptedFix(nowMillis: Long): GpsHealthEvent {
        lastAcceptedFixAtMillis = nowMillis
        if (!signalLost) return GpsHealthEvent.None
        signalLost = false
        return GpsHealthEvent.SignalRestored
    }

    fun check(nowMillis: Long): GpsHealthEvent {
        val lastAcceptedAt = lastAcceptedFixAtMillis ?: return GpsHealthEvent.None
        if (nowMillis - lastAcceptedAt < outageMillis) return GpsHealthEvent.None
        return markLost()
    }

    fun markLost(): GpsHealthEvent {
        if (signalLost) return GpsHealthEvent.None
        signalLost = true
        return GpsHealthEvent.SignalLost
    }
}
