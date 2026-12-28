package com.routeguard.app.data

import android.content.Context
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AuthStoreTest {
    private lateinit var context: Context

    @Before
    fun clearPreferences() {
        context = ApplicationProvider.getApplicationContext()
        context.getSharedPreferences("routeguard_auth", Context.MODE_PRIVATE).edit().clear().commit()
    }

    @Test
    fun installationIdIsCreatedOnceAndSurvivesNewStoreInstances() {
        val first = AuthStore(context).installationId
        val second = AuthStore(context).installationId

        assertThat(first).isEqualTo(second)
        assertThat(java.util.UUID.fromString(first).toString()).isEqualTo(first)
    }

    @Test
    fun registrationTokenSurvivesRetryWithoutAuthenticatingRequestsBeforeRegistration() {
        val first = AuthStore(context).registrationToken
        val second = AuthStore(context)

        assertThat(first).matches("[A-Za-z0-9_-]{43}")
        assertThat(second.registrationToken).isEqualTo(first)
        assertThat(second.deviceToken).isNull()
    }

    @Test
    fun deviceTokenCanBeStoredReplacedAndCleared() {
        val store = AuthStore(context)
        assertThat(store.deviceToken).isNull()

        store.deviceToken = "first"
        assertThat(AuthStore(context).deviceToken).isEqualTo("first")
        store.deviceToken = "second"
        assertThat(store.deviceToken).isEqualTo("second")
        store.deviceToken = null
        assertThat(store.deviceToken).isNull()
    }
}
