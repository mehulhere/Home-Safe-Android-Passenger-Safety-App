package com.routeguard.app.evidence

import com.google.common.truth.Truth.assertThat
import org.junit.Test

class EvidenceCapturePolicyTest {
    @Test
    fun `first frame is analyzed immediately regardless of elapsed realtime`() {
        val policy = EvidenceCapturePolicy()

        assertThat(policy.shouldAnalyze(nowMillis = 0, emergencyMode = false)).isTrue()
    }

    @Test
    fun `normal mode waits three seconds between analyses`() {
        val policy = EvidenceCapturePolicy()

        assertThat(policy.shouldAnalyze(10_000, emergencyMode = false)).isTrue()
        assertThat(policy.shouldAnalyze(12_999, emergencyMode = false)).isFalse()
        assertThat(policy.shouldAnalyze(13_000, emergencyMode = false)).isTrue()
    }

    @Test
    fun `emergency mode increases cadence to every two seconds`() {
        val policy = EvidenceCapturePolicy()

        assertThat(policy.shouldAnalyze(10_000, emergencyMode = false)).isTrue()
        assertThat(policy.shouldAnalyze(11_999, emergencyMode = true)).isFalse()
        assertThat(policy.shouldAnalyze(12_000, emergencyMode = true)).isTrue()
    }

    @Test
    fun `returning to normal mode restores the longer interval`() {
        val policy = EvidenceCapturePolicy()

        assertThat(policy.shouldAnalyze(10_000, emergencyMode = true)).isTrue()
        assertThat(policy.shouldAnalyze(12_000, emergencyMode = true)).isTrue()
        assertThat(policy.shouldAnalyze(14_999, emergencyMode = false)).isFalse()
        assertThat(policy.shouldAnalyze(15_000, emergencyMode = false)).isTrue()
    }
}
