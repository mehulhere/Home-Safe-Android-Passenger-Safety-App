package com.routeguard.app.tracking

import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker.Result
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.AppContainer
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.SafetyEventEntity
import com.routeguard.app.network.RouteGuardApi
import com.routeguard.app.network.TripEventRequest
import io.mockk.coEvery
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import retrofit2.Response
import java.io.IOException

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class EventUploadWorkerTest {
    @Test
    fun startupContinuesAfterOneEnqueueFailureButRespectsCancellation() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val attempts = mutableListOf<String>()
        val result = runCatching {
            app.enqueuePending(listOf("one", "two", "three", "four")) {
                attempts.add(it)
                if (it == "one") throw IOException()
                if (it == "three") throw CancellationException()
            }
        }
        assertThat(attempts).containsExactly("one", "two", "three").inOrder()
        assertThat(result.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
    }

    @Test
    fun interruptedEventsKeepTheirIdAndNeitherSuccessNorExhaustionIsResubmitted() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val dao = app.container.database.dao()
        val api = mockk<RouteGuardApi>()
        AppContainer::class.java.getDeclaredField("api").apply {
            isAccessible = true
            set(app.container, api)
        }
        dao.saveActiveTrip(ActiveTripEntity(
            "trip", "server", "route", "Home", 0.0, 0.0, "??", "Passenger", "IN", "112",
            "Ended", 100L, null, null, null, 200L,
        ))
        val event = SafetyEventEntity("one", "trip", "LocationHeartbeat", 150, 0.0, 0.0, 1.0, null, false)
        dao.saveEvent(event)
        dao.saveEvent(event.copy(id = "two"))
        suspend fun upload(id: String, attempt: Int): Result {
            val params = mockk<WorkerParameters>()
            every { params.runAttemptCount } returns attempt
            every { params.inputData } returns workDataOf(EventUploadWorker.EventIdKey to id)
            return EventUploadWorker(app, params).doWork()
        }
        val requests = mutableListOf<TripEventRequest>()
        coEvery { api.sendEvent("server", capture(requests)) } coAnswers {
            when (requests.size) {
                1 -> throw CancellationException("network constraint lost")
                3 -> Response.success(Unit)
                else -> throw IOException("response lost")
            }
        }
        assertThat(runCatching { upload("one", 0) }.exceptionOrNull()).isInstanceOf(CancellationException::class.java)
        assertThat(upload("one", 1)).isEqualTo(Result.retry())
        assertThat(dao.pendingEventIds()).containsExactly("one", "two")
        assertThat(upload("one", 2)).isEqualTo(Result.success())
        assertThat(upload("two", 8)).isEqualTo(Result.failure())
        assertThat(dao.pendingEventIds()).isEmpty()
        upload("one", 0)
        upload("two", 0)
        assertThat(requests.map { it.clientEventId }).containsExactly("one", "one", "one", "two").inOrder()
        assertThat(dao.getEvent("one")?.uploaded).isTrue()
        assertThat(dao.getEvent("two")?.uploadExhausted).isTrue()
    }
}
