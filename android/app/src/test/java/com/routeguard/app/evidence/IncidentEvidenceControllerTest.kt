package com.routeguard.app.evidence

import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.data.EvidenceEntity
import com.routeguard.app.data.RouteGuardDao
import io.mockk.coEvery
import io.mockk.mockk
import java.io.File
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class IncidentEvidenceControllerTest {
    @Test
    fun failedSaveRemovesOnlyFilesKnownToBeUncommitted() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val dao = mockk<RouteGuardDao>()
        val file = File.createTempFile("synthetic", ".rge", app.cacheDir)
        val row = EvidenceEntity("photo", "trip", file.path, 1L, .0, .0, .9, 1, "pending", null, null)
        val failure = IllegalStateException("save failed")
        coEvery { dao.saveEvidence(row) } throws failure
        try {
            coEvery { dao.getEvidence(row.id) } returns row
            assertThat(runCatching { dao.saveEvidenceFileMetadata(row) }.exceptionOrNull()).isSameInstanceAs(failure)
            assertThat(file.exists()).isTrue()
            coEvery { dao.getEvidence(row.id) } returns null
            assertThat(runCatching { dao.saveEvidenceFileMetadata(row) }.exceptionOrNull()).isSameInstanceAs(failure)
            assertThat(file.exists()).isFalse()
        } finally {
            file.delete()
        }
    }

    @Test
    fun allowsAnotherStartAfterTransientCameraFailure() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val failures = mutableListOf<Exception>()
        val failure = IllegalStateException("Camera temporarily unavailable")
        var attempts = 0
        val controller = IncidentEvidenceController(
            context = app,
            dao = app.container.database.dao(),
            onCameraForegroundRequired = { attempts++; throw failure },
            onFailure = failures::add,
        )

        controller.start("trip")
        controller.start("trip")
        assertThat(attempts).isEqualTo(2)
        assertThat(failures).containsExactly(failure, failure)

        controller.stop()
        controller.start("trip")
        assertThat(failures).hasSize(2)
    }
}
