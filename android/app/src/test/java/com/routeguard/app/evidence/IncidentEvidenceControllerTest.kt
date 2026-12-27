package com.routeguard.app.evidence

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.RouteGuardApplication
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IncidentEvidenceControllerTest {
    @Test
    fun allowsAnotherStartAfterTransientCameraFailure() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val failures = mutableListOf<Exception>()
        val controller = IncidentEvidenceController(
            context = app,
            dao = app.container.database.dao(),
            onCameraForegroundRequired = { error("Camera temporarily unavailable") },
            onFailure = failures::add,
        )

        controller.start("trip")
        controller.start("trip")
        assertThat(failures).hasSize(2)

        controller.stop()
        controller.start("trip")
        assertThat(failures).hasSize(2)
    }
}
