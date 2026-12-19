package com.routeguard.app.network

import okhttp3.Interceptor
import okhttp3.HttpUrl
import okhttp3.Response

class DeviceAuthInterceptor(
    private val apiBaseUrl: HttpUrl,
    private val deviceToken: () -> String?,
) : Interceptor {
    override fun intercept(chain: Interceptor.Chain): Response {
        val request = chain.request()
        val token = deviceToken()
        val authenticatedRequest = if (
            token == null ||
            request.url.scheme != apiBaseUrl.scheme ||
            request.url.host != apiBaseUrl.host ||
            request.url.port != apiBaseUrl.port ||
            !request.url.encodedPath.startsWith("${apiBaseUrl.encodedPath}api/v1/") ||
            request.url.encodedPath.endsWith("/devices/register")
        ) {
            request
        } else {
            request.newBuilder().header("Authorization", "Bearer $token").build()
        }
        return chain.proceed(authenticatedRequest)
    }
}
