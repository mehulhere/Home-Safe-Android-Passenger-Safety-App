package com.routeguard.app

import android.content.Context
import android.telephony.TelephonyManager
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import org.junit.After
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.Locale

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EmergencyCountryDetectorTest {
    private val originalLocale = Locale.getDefault()

    @After
    fun restoreLocale() {
        Locale.setDefault(originalLocale)
    }

    @Test
    fun networkCountryTakesPriorityOverSimAndLocale() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telephony = context.getSystemService(TelephonyManager::class.java)
        shadowOf(telephony).setNetworkCountryIso("in")
        shadowOf(telephony).setSimCountryIso("us")
        Locale.setDefault(Locale.US)

        assertThat(EmergencyCountryDetector.suggestedCountry(context)).isEqualTo("IN")
    }

    @Test
    fun simThenLocaleAreUsedWhenHigherPrioritySignalsAreMissing() {
        val context = ApplicationProvider.getApplicationContext<Context>()
        val telephony = context.getSystemService(TelephonyManager::class.java)
        Locale.setDefault(Locale.US)
        shadowOf(telephony).setNetworkCountryIso("")
        shadowOf(telephony).setSimCountryIso("in")
        assertThat(EmergencyCountryDetector.suggestedCountry(context)).isEqualTo("IN")

        shadowOf(telephony).setSimCountryIso("")
        assertThat(EmergencyCountryDetector.suggestedCountry(context)).isEqualTo("US")
        Locale.setDefault(Locale.Builder().setLanguage("en").setRegion("IN").build())
        assertThat(EmergencyCountryDetector.suggestedCountry(context)).isEqualTo("IN")
    }
}
