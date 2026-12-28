package com.routeguard.app.network

import com.google.common.truth.Truth.assertThat
import io.mockk.every
import io.mockk.mockk
import io.mockk.slot
import okhttp3.Interceptor
import okhttp3.Protocol
import okhttp3.Request
import okhttp3.Response
import okhttp3.ResponseBody.Companion.toResponseBody
import okhttp3.HttpUrl.Companion.toHttpUrl
import org.junit.Test

class DeviceAuthInterceptorTest {
    private val apiBaseUrl = "https://api.routeguard.test/".toHttpUrl()
    private val apiHost = apiBaseUrl.host

    @Test
    fun `adds bearer token to authenticated backend requests`() {
        val request = Request.Builder().url("https://$apiHost/api/v1/trips").build()

        val proceeded = intercept(request, token = "device-secret")

        assertThat(proceeded.header("Authorization")).isEqualTo("Bearer device-secret")
    }

    @Test
    fun `does not send device token to an external evidence upload host`() {
        val request = Request.Builder().url("https://uploads.example.test/presigned-object").build()

        val proceeded = intercept(request, token = "device-secret")

        assertThat(proceeded.header("Authorization")).isNull()
    }

    @Test
    fun `presigned uploads on the API origin never receive the device token`() {
        val request = Request.Builder()
            .url("https://$apiHost/storage/trips/photo.jpg?X-Amz-Signature=test")
            .build()

        assertThat(intercept(request, token = "device-secret").header("Authorization")).isNull()
    }

    @Test
    fun `does not send device token to a different port on the API hostname`() {
        val request = Request.Builder().url("https://$apiHost:8443/api/v1/trips").build()

        val proceeded = intercept(request, token = "device-secret")

        assertThat(proceeded.header("Authorization")).isNull()
    }

    @Test
    fun `does not send device token when the API hostname is reached over another scheme`() {
        val request = Request.Builder().url("http://$apiHost/api/v1/trips").build()

        val proceeded = intercept(request, token = "device-secret")

        assertThat(proceeded.header("Authorization")).isNull()
    }

    @Test
    fun `does not authenticate device registration on any nested API prefix`() {
        val request = Request.Builder().url("https://$apiHost/api/v1/devices/register").build()

        val proceeded = intercept(request, token = "device-secret")

        assertThat(proceeded.header("Authorization")).isNull()
    }

    @Test
    fun `leaves backend requests unauthenticated before registration`() {
        val request = Request.Builder().url("https://$apiHost/api/v1/trips").build()

        val proceeded = intercept(request, token = null)

        assertThat(proceeded.header("Authorization")).isNull()
    }

    @Test
    fun `replaces stale authorization instead of appending credentials`() {
        val request = Request.Builder()
            .url("https://$apiHost/api/v1/trips")
            .header("Authorization", "Bearer stale")
            .build()

        val proceeded = intercept(request, token = "current")

        assertThat(proceeded.headers("Authorization")).containsExactly("Bearer current")
    }

    private fun intercept(request: Request, token: String?): Request {
        val chain = mockk<Interceptor.Chain>()
        val requestSlot = slot<Request>()
        every { chain.request() } returns request
        every { chain.proceed(capture(requestSlot)) } answers {
            Response.Builder()
                .request(requestSlot.captured)
                .protocol(Protocol.HTTP_1_1)
                .code(200)
                .message("OK")
                .body("".toResponseBody())
                .build()
        }

        DeviceAuthInterceptor(apiBaseUrl) { token }.intercept(chain).close()
        return requestSlot.captured
    }
}
