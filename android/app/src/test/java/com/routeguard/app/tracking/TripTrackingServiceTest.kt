package com.routeguard.app.tracking

import android.Manifest
import android.content.Intent
import android.os.Looper
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.data.ActiveTripEntity
import io.mockk.Runs
import io.mockk.every
import io.mockk.just
import io.mockk.mockkObject
import io.mockk.unmockkObject
import io.mockk.verify
import kotlinx.coroutines.runBlocking
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.util.concurrent.TimeUnit

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35])
class TripTrackingServiceTest {
    @Test
    fun failureNotificationQueuesHelpEvenWhenPreciseLocationIsDenied() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val dao = app.container.database.dao()
        val trip = ActiveTripEntity(
            id = "trip", serverTripId = "server", routeId = "route",
            destinationLabel = "Home", destinationLatitude = 28.62, destinationLongitude = 77.21,
            encodedPolyline = "??", passengerName = "Asha", countryCode = "IN",
            emergencyNumber = "112", state = "ArmedOnRoute", startedAtEpochMillis = 500,
            latestLatitude = 28.61, latestLongitude = 77.2, latestSpeedMetresPerSecond = null,
            endedAtEpochMillis = null,
        )
        runBlocking { dao.saveActiveTrip(trip) }
        mockkObject(AlertDeliveryWorker.Companion)
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        try {
            every { AlertDeliveryWorker.enqueue(any(), any(), any(), any(), any(), any()) } just Runs
            service.get().onStartCommand(Intent(TripTrackingService.ActionSendAlertNow), 0, 1)
            val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
            while (System.nanoTime() < deadline) {
                shadowOf(Looper.getMainLooper()).idle()
                if (runBlocking { dao.getActiveTrip()?.state } == "TrackingFailure") break
            }
            assertThat(runBlocking { dao.getActiveTrip()?.state }).isEqualTo("TrackingFailure")
            verify(exactly = 1) {
                AlertDeliveryWorker.enqueue(service.get(), "trip", "emergency", 28.61, 77.2, manual = true)
            }
        } finally {
            service.destroy()
            unmockkObject(AlertDeliveryWorker.Companion)
        }
    }
}
