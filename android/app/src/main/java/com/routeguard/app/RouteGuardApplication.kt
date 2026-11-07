package com.routeguard.app

import android.app.Application
import com.routeguard.app.alerts.NotificationChannels

class RouteGuardApplication : Application() {
    lateinit var container: AppContainer
        private set

    override fun onCreate() {
        super.onCreate()
        container = AppContainer(this)
        NotificationChannels.create(this)
    }
}

