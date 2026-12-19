package com.routeguard.app

import androidx.biometric.BiometricManager.Authenticators.BIOMETRIC_STRONG
import androidx.biometric.BiometricManager.Authenticators.DEVICE_CREDENTIAL
import com.google.common.truth.Truth.assertThat
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EndTripPromptTest {
    @Test
    fun androidNineAndTenUseDeviceConfirmationInsteadOfAnUnsupportedPrompt() {
        assertThat(endTripPrompt(28)).isNull()
        assertThat(endTripPrompt(29)).isNull()
    }

    @Test
    fun supportedVersionsKeepStrongBiometricsAndTheDeviceCredential() {
        for (sdk in listOf(26, 27, 30, 35)) {
            assertThat(endTripPrompt(sdk)?.allowedAuthenticators).isEqualTo(BIOMETRIC_STRONG or DEVICE_CREDENTIAL)
        }
    }
}
