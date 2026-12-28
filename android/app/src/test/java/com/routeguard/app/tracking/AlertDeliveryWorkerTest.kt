package com.routeguard.app.tracking

import android.app.Notification
import android.app.NotificationManager
import androidx.test.core.app.ApplicationProvider
import androidx.work.ListenableWorker
import androidx.work.WorkerParameters
import androidx.work.workDataOf
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.AppContainer
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.network.AlertStatusResponse
import com.routeguard.app.network.RouteGuardApi
import com.routeguard.app.repository.AppRepository
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import kotlinx.coroutines.runBlocking
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import retrofit2.Response

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class AlertDeliveryWorkerTest {
    @Test
    fun statusChecksUseThePersistedSosRequestId() = runBlocking<Unit> {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val container = app.container
        val api = mockk<RouteGuardApi>()
        val keys = mutableListOf<String>()
        container.database.dao().saveActiveTrip(savedTrip())
        replace(container, "api", api)
        coEvery { api.alertStatus("server", capture(keys)) } returnsMany listOf(
            Response.success(AlertStatusResponse("failed")),
            Response.success(AlertStatusResponse("sent")),
        )

        statusCheck(app, attempt = 0, requestId = "first-request")
        statusCheck(app, attempt = 0, requestId = "second-request")

        assertThat(keys).containsExactly("trip:emergency:manual:first-request", "trip:emergency:manual:second-request")
        assertThat(requireNotNull(container.database.dao().getTrip("trip")).failedAlerts).isEqualTo(8)
    }

    @Test
    fun followUpDistinguishesFailureUnsupportedAndExpiredPendingWithoutResending() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val container = app.container
        val api = mockk<RouteGuardApi>()
        val repository = mockk<AppRepository>()
        val dao = container.database.dao()
        dao.saveActiveTrip(savedTrip())
        val flag = AlertDeliveryWorker.alertFlag("emergency", manual = true)
        replace(container, "api", api)
        replace(container, "repository", repository)
        try {
            dao.setAlertStatus("trip", flag, "Queued")
            coEvery { api.alertStatus("server", "trip:emergency:manual") } returns Response.success(AlertStatusResponse("failed"))
            assertThat(statusCheck(app, attempt = 0)).isInstanceOf(ListenableWorker.Result.Success::class.java)
            assertThat(dao.getTrip("trip")?.failedAlerts).isEqualTo(flag)
            assertThat(dao.getTrip("trip")?.submittedAlerts).isEqualTo(flag)
            val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
            assertThat(notifications.allNotifications.map { it.extras.getString(Notification.EXTRA_TITLE) })
                .contains("Home Safe alert delivery failed")

            dao.setAlertStatus("trip", flag, "Queued")
            coEvery { api.alertStatus("server", "trip:emergency:manual") } returns Response.error(404, "".toResponseBody())
            assertThat(statusCheck(app, attempt = 0)).isInstanceOf(ListenableWorker.Result.Success::class.java)
            assertThat(dao.getTrip("trip")?.failedAlerts).isEqualTo(0)
            assertThat(dao.getTrip("trip")?.unsupportedAlerts).isEqualTo(flag)

            dao.setAlertStatus("trip", flag, "Queued")
            coEvery { api.alertStatus("server", "trip:emergency:manual") } returns Response.success(AlertStatusResponse("pending"))
            assertThat(statusCheck(app, attempt = 0)).isInstanceOf(ListenableWorker.Result.Retry::class.java)
            assertThat(dao.getTrip("trip")?.queuedAlerts).isEqualTo(flag)
            assertThat(statusCheck(app, attempt = 5)).isInstanceOf(ListenableWorker.Result.Success::class.java)
            assertThat(dao.getTrip("trip")?.queuedAlerts).isEqualTo(0)
            assertThat(dao.getTrip("trip")?.unconfirmedAlerts).isEqualTo(flag)

            coVerify(exactly = 0) { repository.sendAlert(any(), any(), any(), any(), any(), any(), any(), any()) }
        } finally {
            // Robolectric creates a disposable application for each test.
            dao.endTrip("trip", 1_000)
        }
    }

    private suspend fun statusCheck(app: RouteGuardApplication, attempt: Int, requestId: String? = null): ListenableWorker.Result {
        val parameters = mockk<WorkerParameters>()
        every { parameters.runAttemptCount } returns attempt
        every { parameters.inputData } returns workDataOf(
            AlertDeliveryWorker.TripIdKey to "trip",
            AlertDeliveryWorker.StageKey to "emergency",
            AlertDeliveryWorker.ManualKey to true,
            AlertDeliveryWorker.StatusCheckKey to true,
            AlertDeliveryWorker.SosRequestIdKey to requestId,
        )
        return AlertDeliveryWorker(app, parameters).doWork()
    }

    private fun savedTrip() = ActiveTripEntity(
        id = "trip", serverTripId = "server", routeId = "route", destinationLabel = "Home",
        destinationLatitude = 28.62, destinationLongitude = 77.21, encodedPolyline = "??",
        passengerName = "Asha", countryCode = "IN", emergencyNumber = "112", state = "ArmedOnRoute",
        startedAtEpochMillis = 500, latestLatitude = null, latestLongitude = null,
        latestSpeedMetresPerSecond = null, endedAtEpochMillis = null,
    )

    private fun replace(container: AppContainer, field: String, mock: Any) {
        AppContainer::class.java.getDeclaredField(field).apply {
            isAccessible = true
            set(container, mock)
        }
    }
}
