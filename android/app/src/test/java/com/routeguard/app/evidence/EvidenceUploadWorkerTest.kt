package com.routeguard.app.evidence

import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.AppContainer
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.EvidenceEntity
import com.routeguard.app.network.EvidencePresignRequest
import com.routeguard.app.network.EvidencePresignResponse
import com.routeguard.app.network.RouteGuardApi
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.unmockkObject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import okhttp3.RequestBody
import okio.Buffer
import org.junit.After
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.File
import java.io.IOException
import javax.crypto.KeyGenerator

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EvidenceUploadWorkerTest {
    private val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
    private val dao = app.container.database.dao()
    private val api = mockk<RouteGuardApi>()
    private val bytes = byteArrayOf(1, 2, 3)
    private val file = File(app.filesDir, "fixture.rge")
    private val request = mutableListOf<EvidencePresignRequest>()

    @Before
    fun prepareEndedTrip() = runBlocking {
        AppContainer::class.java.getDeclaredField("api").apply {
            isAccessible = true
            set(app.container, api)
        }
        mockkObject(AndroidEvidenceKeyStore)
        every { AndroidEvidenceKeyStore.getOrCreate() } returns KeyGenerator.getInstance("AES").generateKey()
        EvidenceCipher().encrypt(bytes, file)
        dao.saveActiveTrip(ActiveTripEntity(
            "trip", "server", "route", "Home", 0.0, 0.0, "??", "Passenger", "IN", "112",
            "Ended", 100L, null, null, null, 200L,
        ))
        dao.saveEvidence(EvidenceEntity(
            "photo", "trip", file.absolutePath, 150, 0.0, 0.0, .9, bytes.size, "uploading", null, null,
        ))
        coEvery { api.presignEvidence("server", capture(request)) } coAnswers {
            EvidencePresignResponse("stable", "https://storage.invalid/put/${request.size}", "stable.jpg")
        }
        Unit
    }

    @After
    fun cleanUp() {
        unmockkObject(AndroidEvidenceKeyStore)
        file.delete()
    }

    @Test
    fun lostPutResponseReusesThePhotoIdentityWithANewUrlAndSkipsCompletedRows() = runBlocking {
        val puts = mutableListOf<String>()
        coEvery { api.uploadEvidence(capture(puts), "image/jpeg", any()) } coAnswers {
            val buffer = Buffer()
            arg<RequestBody>(2).writeTo(buffer)
            assertThat(buffer.readByteArray()).isEqualTo(bytes)
            if (puts.size == 1) throw IOException("private signed URL")
            Response.success(Unit)
        }
        assertThat(upload(0)).isEqualTo(Result.retry())
        assertThat(dao.getEvidence("photo")?.lastError).isEqualTo("IOException")
        assertThat(upload(1)).isEqualTo(Result.success())
        assertThat(upload(2)).isEqualTo(Result.success())
        assertThat(request).hasSize(2)
        assertThat(request.first()).isEqualTo(request.last())
        assertThat(request.first().clientEvidenceId).isEqualTo("photo")
        assertThat(puts).containsExactly("https://storage.invalid/put/1", "https://storage.invalid/put/2").inOrder()
        assertThat(dao.getEvidence("photo")?.serverEvidenceId).isEqualTo("stable")
        assertThat(dao.pendingEvidenceIds()).isEmpty()
        assertThat(file.exists()).isTrue()
    }

    @Test
    fun interruptedWorkRemainsRecoverableAndTheRetryLimitSurvivesRestarts() = runBlocking {
        coEvery { api.uploadEvidence(any(), any(), any()) } throws CancellationException("offline")
        val interruption = runCatching { upload(0) }.exceptionOrNull()
        assertThat(interruption).isInstanceOf(CancellationException::class.java)
        assertThat(dao.getEvidence("photo")?.uploadState).isEqualTo("uploading")
        assertThat(dao.pendingEvidenceIds()).containsExactly("photo")
        coEvery { api.uploadEvidence(any(), any(), any()) } throws IOException("offline")
        assertThat(upload(8)).isEqualTo(Result.failure())
        assertThat(dao.getEvidence("photo")?.uploadState).isEqualTo("exhausted")
        assertThat(dao.pendingEvidenceIds()).isEmpty()
        upload(0)
        coVerify(exactly = 2) { api.uploadEvidence(any(), any(), any()) }
    }

    private suspend fun upload(attempt: Int): Result {
        val params = mockk<WorkerParameters>()
        every { params.runAttemptCount } returns attempt
        every { params.inputData } returns workDataOf(EvidenceUploadWorker.EvidenceIdKey to "photo")
        return EvidenceUploadWorker(app, params).doWork()
    }
}
