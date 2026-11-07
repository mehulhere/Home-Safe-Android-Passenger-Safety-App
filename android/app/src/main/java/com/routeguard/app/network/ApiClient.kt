package com.routeguard.app.network

import com.routeguard.app.BuildConfig
import com.routeguard.app.data.AuthStore
import kotlinx.serialization.json.Json
import okhttp3.MediaType.Companion.toMediaType
import okhttp3.OkHttpClient
import okhttp3.HttpUrl.Companion.toHttpUrl
import retrofit2.Retrofit
import retrofit2.converter.kotlinx.serialization.asConverterFactory
import java.util.concurrent.TimeUnit

object ApiClient {
    fun create(authStore: AuthStore): RouteGuardApi {
        val apiBaseUrl = BuildConfig.ROUTEGUARD_API_BASE_URL.toHttpUrl()
        val client = OkHttpClient.Builder()
            .connectTimeout(10, TimeUnit.SECONDS)
            .readTimeout(20, TimeUnit.SECONDS)
            .writeTimeout(20, TimeUnit.SECONDS)
            .addInterceptor(DeviceAuthInterceptor(apiBaseUrl) { authStore.deviceToken })
            .build()
        val json = Json { ignoreUnknownKeys = true; explicitNulls = false }
        return Retrofit.Builder()
            .baseUrl(BuildConfig.ROUTEGUARD_API_BASE_URL)
            .client(client)
            .addConverterFactory(json.asConverterFactory("application/json".toMediaType()))
            .build()
            .create(RouteGuardApi::class.java)
    }
}
