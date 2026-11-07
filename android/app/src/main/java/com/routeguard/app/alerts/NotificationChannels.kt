package com.routeguard.app.alerts

import android.app.NotificationChannel
import android.app.NotificationManager
import android.content.Context
import android.media.AudioAttributes

object NotificationChannels {
    const val TrackingChannelId = "routeguard_tracking"
    const val AlarmChannelId = "routeguard_alarm"

    fun create(context: Context) {
        val manager = context.getSystemService(NotificationManager::class.java)
        manager.createNotificationChannel(
            NotificationChannel(
                TrackingChannelId,
                "Protected trip tracking",
                NotificationManager.IMPORTANCE_LOW,
            ).apply {
                description = "Persistent status while RouteGuard is monitoring a trip"
                setShowBadge(false)
            },
        )
        manager.createNotificationChannel(
            NotificationChannel(
                AlarmChannelId,
                "Route deviation alarm",
                NotificationManager.IMPORTANCE_HIGH,
            ).apply {
                description = "Urgent route deviation and emergency escalation alerts"
                enableVibration(true)
                vibrationPattern = longArrayOf(0, 700, 250, 700, 250, 1_200)
                setSound(null, AudioAttributes.Builder().setUsage(AudioAttributes.USAGE_ALARM).build())
                lockscreenVisibility = android.app.Notification.VISIBILITY_PUBLIC
            },
        )
    }
}

