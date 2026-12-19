package com.routeguard.app.data

import android.content.Context
import java.security.SecureRandom
import java.util.Base64
import java.util.UUID

class AuthStore(context: Context) {
    private val preferences = context.getSharedPreferences("routeguard_auth", Context.MODE_PRIVATE)

    val installationId: String
        get() = preferences.getString(InstallationIdKey, null) ?: UUID.randomUUID().toString().also {
            check(preferences.edit().putString(InstallationIdKey, it).commit()) { "Unable to save installation identity" }
        }

    val registrationToken: String
        get() = preferences.getString(RegistrationTokenKey, null) ?: ByteArray(32)
            .also(SecureRandom()::nextBytes)
            .let { Base64.getUrlEncoder().withoutPadding().encodeToString(it) }
            .also {
                check(preferences.edit().putString(RegistrationTokenKey, it).commit()) { "Unable to save registration token" }
            }

    var deviceToken: String?
        get() = preferences.getString(DeviceTokenKey, null)
        set(value) {
            preferences.edit().putString(DeviceTokenKey, value).apply()
        }

    companion object {
        private const val InstallationIdKey = "installation_id"
        private const val DeviceTokenKey = "device_token"
        private const val RegistrationTokenKey = "registration_token"
    }
}

