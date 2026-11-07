package com.routeguard.app.data

import android.content.Context
import java.util.UUID

class AuthStore(context: Context) {
    private val preferences = context.getSharedPreferences("routeguard_auth", Context.MODE_PRIVATE)

    val installationId: String
        get() = preferences.getString(InstallationIdKey, null) ?: UUID.randomUUID().toString().also {
            preferences.edit().putString(InstallationIdKey, it).apply()
        }

    var deviceToken: String?
        get() = preferences.getString(DeviceTokenKey, null)
        set(value) {
            preferences.edit().putString(DeviceTokenKey, value).apply()
        }

    companion object {
        private const val InstallationIdKey = "installation_id"
        private const val DeviceTokenKey = "device_token"
    }
}

