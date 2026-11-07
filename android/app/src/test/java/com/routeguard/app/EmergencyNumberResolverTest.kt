package com.routeguard.app

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EmergencyNumberResolverTest {
    @Test
    fun indiaIsResolvedCaseInsensitively() {
        assertThat(EmergencyNumberResolver.numberFor("IN")).isEqualTo("112")
        assertThat(EmergencyNumberResolver.numberFor("in")).isEqualTo("112")
    }

    @Test
    fun unsupportedOrBlankCountryFallsBackToUnitedStates() {
        assertThat(EmergencyNumberResolver.numberFor("US")).isEqualTo("911")
        assertThat(EmergencyNumberResolver.numberFor("GB")).isEqualTo("911")
        assertThat(EmergencyNumberResolver.numberFor("")).isEqualTo("911")
    }

    @Test
    fun countryResolutionUsesNetworkThenSimThenLocale() {
        assertThat(EmergencyNumberResolver.resolveCountry("in", "us", "US")).isEqualTo("IN")
        assertThat(EmergencyNumberResolver.resolveCountry("", "in", "US")).isEqualTo("IN")
        assertThat(EmergencyNumberResolver.resolveCountry(null, null, "IN")).isEqualTo("IN")
        assertThat(EmergencyNumberResolver.resolveCountry(null, "", "GB")).isEqualTo("US")
    }

}
