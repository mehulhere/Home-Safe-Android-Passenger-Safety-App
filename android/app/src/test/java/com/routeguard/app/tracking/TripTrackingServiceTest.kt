package com.routeguard.app.tracking

import android.Manifest
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.location.Location
import android.os.Looper
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.google.common.truth.Truth.assertThat
import com.google.android.gms.location.FusedLocationProviderClient
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationResult
import com.google.android.gms.tasks.TaskCompletionSource
import com.google.android.gms.tasks.Tasks
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.core.LocationFix
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.ManualSosStatusEntity
import com.routeguard.app.ui.RouteGuardViewModel
import com.routeguard.app.field.TripRecording
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.mockk
import io.mockk.mockkObject
import io.mockk.slot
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
    fun lateSubscriptionFailureCannotRepublishAfterServiceDestruction() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val dao = app.container.database.dao()
        runBlocking { dao.saveActiveTrip(savedTrip().copy(latestFixAtEpochMillis = System.currentTimeMillis())) }
        val pending = TaskCompletionSource<Void>()
        val callback = slot<LocationCallback>()
        val client = mockk<FusedLocationProviderClient>(relaxed = true)
        every { client.requestLocationUpdates(any<LocationRequest>(), capture(callback), any<Looper>()) } returns pending.task
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        try {
            replaceLocationClient(service.get(), client)
            service.get().onStartCommand(null, 0, 1)
            awaitMainWork { callback.isCaptured }
        } finally {
            service.destroy()
        }
        val notifications = app.getSystemService(NotificationManager::class.java)
        notifications.cancelAll()
        pending.setException(IllegalStateException("Late subscription failure"))
        shadowOf(Looper.getMainLooper()).idle()
        assertThat(shadowOf(notifications).allNotifications).isEmpty()
    }

    @Test
    fun stickyRestartContinuesTheOriginalIncidentDeadlineDespiteLocationSubscriptionFailure() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val mainLooper = shadowOf(Looper.getMainLooper())
        mainLooper.idleFor(40, TimeUnit.SECONDS)
        val trip = savedTrip().copy(
            state = "FinalWarning", automaticContactEvidence = true,
            alarmStartedAtElapsedMillis = SystemClock.elapsedRealtime() - 12_000,
            alarmStartedAtEpochMillis = System.currentTimeMillis() - 12_000,
            latestFixAtEpochMillis = System.currentTimeMillis() - 14_000,
        )
        val dao = app.container.database.dao()
        runBlocking { dao.saveActiveTrip(trip) }
        val locationClient = mockk<FusedLocationProviderClient>(relaxed = true)
        every { locationClient.requestLocationUpdates(any<LocationRequest>(), any<LocationCallback>(), any<Looper>()) } returns
            Tasks.forException(IllegalStateException("Location provider unavailable"))
        mockkObject(AlertDeliveryWorker.Companion)
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        try {
            val queuedStages = mutableListOf<String>()
            replaceLocationClient(service.get(), locationClient)
            coEvery { AlertDeliveryWorker.enqueue(any(), any(), any(), any(), any(), any()) } answers {
                queuedStages.add(arg(2))
            }
            service.get().onStartCommand(null, 0, 1)
            awaitMainWork { runBlocking { dao.getTrip(trip.id)?.gpsDegraded == true } }

            val restored = runBlocking { dao.getTrip(trip.id) }
            assertThat(restored?.state).isEqualTo("FinalWarning")
            assertThat(restored?.alarmStartedAtEpochMillis).isEqualTo(trip.alarmStartedAtEpochMillis)
            val notifications = shadowOf(app.getSystemService(NotificationManager::class.java)).allNotifications
            assertThat(notifications.map { it.extras.getCharSequence(Notification.EXTRA_TEXT).toString() })
                .contains("GPS signal lost. Final warning: asking driver to stop now")

            mainLooper.idleFor(14, TimeUnit.SECONDS)
            awaitMainWork {
                runBlocking { dao.getTrip(trip.id)?.state == "EmergencyEscalation" } &&
                    "emergency" in queuedStages
            }
            coVerify(exactly = 1) {
                AlertDeliveryWorker.enqueue(
                    service.get(), trip.id, "emergency", trip.latestLatitude, trip.latestLongitude,
                    locationAtMillis = trip.latestFixAtEpochMillis,
                )
            }
        } finally {
            service.destroy()
            unmockkObject(AlertDeliveryWorker.Companion)
        }
    }

    @Test
    fun manualSosWithoutCoordinatesUsesElapsedTimeForTheNextFixAndRejectsFutureMeasurements() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        shadowOf(Looper.getMainLooper()).idleFor(10, TimeUnit.SECONDS)
        val trip = savedTrip().copy(latestLatitude = null, latestLongitude = null)
        val dao = app.container.database.dao()
        runBlocking { dao.saveActiveTrip(trip) }
        val callback = slot<LocationCallback>()
        val locationClient = mockk<FusedLocationProviderClient>(relaxed = true)
        every { locationClient.requestLocationUpdates(any<LocationRequest>(), capture(callback), any<Looper>()) } returns
            Tasks.forResult(null)
        mockkObject(AlertDeliveryWorker.Companion)
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        try {
            replaceLocationClient(service.get(), locationClient)
            coEvery { AlertDeliveryWorker.enqueueManualSos(any(), any(), any(), any(), any()) } coAnswers {
                dao.setManualSosStatus(ManualSosStatusEntity(arg(2), trip.id, "Pending"))
                true
            }
            service.get().onStartCommand(Intent(TripTrackingService.ActionSendAlertNow), 0, 1)
            awaitMainWork { callback.isCaptured && runBlocking { dao.getTrip(trip.id)?.manualSosActive == true } }
            val recordedAt = System.currentTimeMillis() - 2_000
            val future = Location("test").apply {
                latitude = 1.0
                longitude = 1.0
                accuracy = 8f
                elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos() + 1
                time = System.currentTimeMillis()
            }
            callback.captured.onLocationResult(LocationResult.create(listOf(future)))
            val location = Location("test").apply {
                latitude = 0.0
                longitude = 0.0
                accuracy = 8f
                elapsedRealtimeNanos = (SystemClock.elapsedRealtime() - 2_000) * 1_000_000
                time = System.currentTimeMillis() + 60_000
            }
            callback.captured.onLocationResult(LocationResult.create(listOf(location)))

            awaitMainWork { runBlocking { dao.pendingEventIds().isNotEmpty() } }
            val event = runBlocking { dao.getEvent(dao.pendingEventIds().single())!! }
            assertThat(event.type).isEqualTo("LocationHeartbeat")
            assertThat(event.latitude).isEqualTo(0.0)
            assertThat(event.occurredAtEpochMillis).isIn(recordedAt..recordedAt + 250)
            assertThat(runBlocking { dao.getTrip(trip.id)?.latestFixAtEpochMillis }).isEqualTo(event.occurredAtEpochMillis)
            assertThat(runBlocking { dao.getTrip(trip.id)?.state }).isEqualTo("ArmedOnRoute")
            coVerify(exactly = 1) {
                AlertDeliveryWorker.enqueueManualSos(service.get(), trip.id, any(), false, null)
            }
        } finally {
            service.destroy()
            unmockkObject(AlertDeliveryWorker.Companion)
        }
    }

    @Test
    fun failureNotificationQueuesHelpEvenWhenPreciseLocationIsDenied() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).denyPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val dao = app.container.database.dao()
        val trip = savedTrip()
        runBlocking { dao.saveActiveTrip(trip) }
        mockkObject(AlertDeliveryWorker.Companion)
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        try {
            coEvery { AlertDeliveryWorker.enqueueManualSos(any(), any(), any(), any(), any()) } returns true
            service.get().onStartCommand(Intent(TripTrackingService.ActionSendAlertNow), 0, 1)
            awaitMainWork { runBlocking { dao.getActiveTrip()?.state } == "TrackingFailure" }
            assertThat(runBlocking { dao.getActiveTrip()?.state }).isEqualTo("TrackingFailure")
            val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
            val failureId = TripTrackingService.TrackingFailureNotificationId
            awaitMainWork { notifications.getNotification(failureId) != null }
            val extras = checkNotNull(notifications.getNotification(failureId)).extras
            assertThat(extras.getCharSequence(Notification.EXTRA_TITLE).toString())
                .isEqualTo("Home Safe protection unavailable")
            assertThat(extras.getCharSequence(Notification.EXTRA_TEXT).toString())
                .isEqualTo("Trip tracking unavailable")
            coVerify(exactly = 1) {
                AlertDeliveryWorker.enqueueManualSos(service.get(), trip.id, any(), false, null)
            }
        } finally {
            service.destroy()
            unmockkObject(AlertDeliveryWorker.Companion)
        }
    }

    @Test
    fun reopeningWithAnUncollectedUiFlowRestartsOnlyUnfinishedTrips() = runBlocking {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        val dao = app.container.database.dao()
        val model = RouteGuardViewModel(app)
        dao.saveActiveTrip(savedTrip())
        assertThat(model.activeTrip.value).isNull()
        model.resumeProtectionOrPlanner(hasPlannerPermissions = false)
        val started = shadowOf(app).nextStartedService
        assertThat(started.action).isEqualTo(TripTrackingService.ActionStart)
        assertThat(started.component?.className).isEqualTo(TripTrackingService::class.java.name)
        dao.endTrip("trip", 1_000)
        model.resumeProtectionOrPlanner(hasPlannerPermissions = false)
        assertThat(shadowOf(app).nextStartedService).isNull()
    }

    @Test
    fun restoredEmergencyHidesAnExpiredFixWithoutRedialingOrRepeatingSubmittedAlerts() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val dao = app.container.database.dao()
        val trip = savedTrip().copy(
            state = "EmergencyEscalation", submittedAlerts = 6, automaticContactEvidence = true,
            alarmStartedAtEpochMillis = System.currentTimeMillis() - 34_000,
            latestFixAtEpochMillis = System.currentTimeMillis() - 31_000,
        )
        runBlocking { dao.saveActiveTrip(trip) }
        val client = mockk<FusedLocationProviderClient>(relaxed = true)
        every { client.requestLocationUpdates(any<LocationRequest>(), any<LocationCallback>(), any<Looper>()) } returns Tasks.forResult(null)
        mockkObject(AlertDeliveryWorker.Companion)
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        try {
            replaceLocationClient(service.get(), client)
            service.get().onStartCommand(null, 0, 1)
            service.get().onStartCommand(Intent(TripTrackingService.ActionStart), 0, 2)
            awaitMainWork { runBlocking { dao.getTrip(trip.id)?.alarmStartedAtElapsedMillis != null } }
            shadowOf(Looper.getMainLooper()).idleFor(2, TimeUnit.SECONDS)
            val restored = runBlocking { dao.getTrip(trip.id)!! }
            assertThat(restored.state).isEqualTo("EmergencyEscalation")
            assertThat(restored.gpsDegraded).isTrue()
            assertThat(restored.latestLatitude).isEqualTo(trip.latestLatitude)
            assertThat(shadowOf(app).nextStartedActivity).isNull()
            coVerify(exactly = 0) { AlertDeliveryWorker.enqueue(any(), any(), any(), any(), any(), any()) }
            verify(exactly = 1) { client.requestLocationUpdates(any<LocationRequest>(), any<LocationCallback>(), any<Looper>()) }
        } finally {
            service.destroy()
            unmockkObject(AlertDeliveryWorker.Companion)
        }
    }

    @Test
    fun restoredWeakEmergencyWaitsForThreeFreshFixesAndNeverBackfillsEarlyWarning() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val looper = shadowOf(Looper.getMainLooper())
        looper.idleFor(40, TimeUnit.SECONDS)
        val dao = app.container.database.dao()
        val trip = savedTrip().copy(state = "EmergencyEscalation",
            alarmStartedAtEpochMillis = System.currentTimeMillis() - 30_000)
        runBlocking { dao.saveActiveTrip(trip) }
        val callback = slot<LocationCallback>()
        val client = mockk<FusedLocationProviderClient>(relaxed = true)
        every { client.requestLocationUpdates(any<LocationRequest>(), capture(callback), any<Looper>()) } returns Tasks.forResult(null)
        mockkObject(AlertDeliveryWorker.Companion)
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        val stages = mutableListOf<String>()
        try {
            replaceLocationClient(service.get(), client)
            coEvery { AlertDeliveryWorker.enqueue(any(), any(), any(), any(), any(), any()) } answers { stages.add(arg(2)) }
            service.get().onStartCommand(null, 0, 1)
            awaitMainWork { callback.isCaptured }
            for (i in 0..2) {
                looper.idleFor(3, TimeUnit.SECONDS)
                val location = Location("test").apply {
                    accuracy = 8f
                    speed = 8f
                    latitude = 0.001 + i * 0.0002
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                }
                callback.captured.onLocationResult(LocationResult.create(listOf(location)))
                awaitMainWork { runBlocking { dao.getTrip(trip.id)?.latestLatitude == location.latitude } }
                if (i < 2) {
                    assertThat(runBlocking { dao.getTrip(trip.id)!!.automaticContactEvidence }).isFalse()
                    assertThat(stages).isEmpty()
                }
            }
            awaitMainWork { stages.isNotEmpty() }
            assertThat(stages).containsExactly("emergency")
            assertThat(runBlocking { dao.getTrip(trip.id)!!.automaticContactEvidence }).isTrue()
            assertThat(shadowOf(app).nextStartedActivity).isNull()
        } finally {
            service.destroy()
            unmockkObject(AlertDeliveryWorker.Companion)
        }
    }

    @Test
    fun liveConfirmationRejectsSupersededResultsAndPersistsOneGatedAlarm() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val looper = shadowOf(Looper.getMainLooper())
        val dao = app.container.database.dao()
        val trip = savedTrip().copy(encodedPolyline = "???o}@", latestLatitude = null, latestLongitude = null,
            startedAtEpochMillis = System.currentTimeMillis())
        runBlocking { dao.saveActiveTrip(trip) }
        val callback = slot<LocationCallback>()
        val client = mockk<FusedLocationProviderClient>(relaxed = true)
        every { client.requestLocationUpdates(any<LocationRequest>(), capture(callback), any<Looper>()) } returns Tasks.forResult(null)
        mockkObject(AlertDeliveryWorker.Companion)
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        try {
            val tracker = service.get()
            replaceLocationClient(tracker, client)
            coEvery { AlertDeliveryWorker.enqueue(any(), any(), any(), any(), any(), any()) } returns Unit
            tracker.onStartCommand(null, 0, 1)
            awaitMainWork { callback.isCaptured }
            // Supply a completed worker result at its main-thread boundary, without real GNSS hardware.
            val candidate = tracker.javaClass.getDeclaredField("fusionCandidate").apply { isAccessible = true }
            val confirm = tracker.javaClass.getDeclaredMethod("onFusionConfirmed", LocationFix::class.java)
                .apply { isAccessible = true }
            fun deliver(i: Int): LocationFix {
                looper.idleFor(1, TimeUnit.SECONDS)
                val location = Location("test").apply {
                    latitude = .00015
                    longitude = .001 + i * .00007
                    accuracy = 4f
                    speed = 8f
                    elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                }
                callback.captured.onLocationResult(LocationResult.create(listOf(location)))
                return candidate.get(tracker) as LocationFix
            }
            val first = deliver(0)
            callback.captured.onLocationResult(LocationResult.create(listOf(Location("no-accuracy"))))
            confirm.invoke(tracker, first)
            val current = deliver(1)
            confirm.invoke(tracker, first)
            assertThat(candidate.get(tracker)).isSameInstanceAs(current)
            val now = SystemClock.elapsedRealtime()
            confirm.invoke(tracker, current)
            assertThat(candidate.get(tracker)).isNull()
            awaitMainWork { runBlocking { dao.getTrip(trip.id)?.state == "ConfirmedDeviationAlarm" } }
            looper.idleFor(1, TimeUnit.SECONDS)
            confirm.invoke(tracker, current)
            looper.idleFor(10, TimeUnit.SECONDS)
            awaitMainWork { runBlocking { dao.getTrip(trip.id)?.state == "FinalWarning" } }
            val saved = runBlocking { dao.getTrip(trip.id)!! }
            assertThat(saved.alarmStartedAtElapsedMillis).isEqualTo(now)
            assertThat(saved.automaticContactEvidence).isFalse()
            coVerify(exactly = 0) { AlertDeliveryWorker.enqueue(any(), any(), any(), any(), any(), any()) }
        } finally {
            service.destroy()
            unmockkObject(AlertDeliveryWorker.Companion)
        }
    }

    @Test
    fun recordingChangesRefreshAnUnchangedIncidentWithoutRepeatingTheAlarm() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val trip = savedTrip().copy(
            serverTripId = null, state = "StoppedAfterAlarm", latestFixAtEpochMillis = System.currentTimeMillis(),
        )
        runBlocking { app.container.database.dao().saveActiveTrip(trip) }
        val client = mockk<FusedLocationProviderClient>(relaxed = true)
        val callback = slot<LocationCallback>()
        every { client.requestLocationUpdates(any<LocationRequest>(), capture(callback), any<Looper>()) } returns Tasks.forResult(null)
        val notifications = shadowOf(app.getSystemService(NotificationManager::class.java))
        fun current() = notifications.allNotifications.single()
        fun text() = current().extras.getCharSequence(Notification.EXTRA_TEXT).toString()
        val service = Robolectric.buildService(TripTrackingService::class.java).create()
        mockkObject(TripRecording)
        try {
            every { TripRecording.active } returns true
            every { TripRecording.error } returns null
            replaceLocationClient(service.get(), client)
            service.get().onStartCommand(null, 0, 1)
            awaitMainWork { callback.isCaptured }
            val base = "Vehicle stopped after alarm · SMS unavailable"
            assertThat(text()).isEqualTo("$base · Recording")
            val channel = current().channelId

            every { TripRecording.error } returns "Synthetic write failure"
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            assertThat(text()).isEqualTo("$base · Recording issue")
            assertThat(current().channelId).isEqualTo(channel)
            assertThat(current().flags and Notification.FLAG_ONLY_ALERT_ONCE).isNotEqualTo(0)

            every { TripRecording.active } returns false
            shadowOf(Looper.getMainLooper()).idleFor(1, TimeUnit.SECONDS)
            assertThat(text()).isEqualTo(base)
        } finally {
            unmockkObject(TripRecording)
            service.destroy()
        }
    }

    @Test
    fun protectedTripsRecordOnlyAfterOptInAndKeepRejectedSamplesAndLiveDecisions() {
        val app = ApplicationProvider.getApplicationContext<RouteGuardApplication>()
        shadowOf(app).grantPermissions(Manifest.permission.ACCESS_FINE_LOCATION)
        val dao = app.container.database.dao()
        val archive = TripRecording.archive(app, false)
        val looper = shadowOf(Looper.getMainLooper())
        assertThat(TripRecording.optedIn(app, false)).isFalse()
        fun runTrip(index: Int) {
            val trip = savedTrip().copy(id = "fixture-$index")
            runBlocking { dao.saveActiveTrip(trip) }
            val callback = slot<LocationCallback>()
            val client = mockk<FusedLocationProviderClient>(relaxed = true)
            every { client.requestLocationUpdates(any<LocationRequest>(), capture(callback), any<Looper>()) } returns Tasks.forResult(null)
            val service = Robolectric.buildService(TripTrackingService::class.java).create()
            try {
                replaceLocationClient(service.get(), client)
                service.get().onStartCommand(null, 0, 1)
                awaitMainWork { callback.isCaptured }
                for (quality in listOf(5f, 80f)) {
                    looper.idleFor(1, TimeUnit.SECONDS)
                    val location = Location("fused").apply {
                        accuracy = quality
                        speed = 4f
                        bearing = 20f
                        elapsedRealtimeNanos = SystemClock.elapsedRealtimeNanos()
                    }
                    callback.captured.onLocationResult(LocationResult.create(listOf(location)))
                }
            } finally {
                service.destroy()
                runBlocking { dao.endTrip(trip.id, 1_000) }
                runBlocking { kotlinx.coroutines.withContext(TripRecording.io) { Unit } }
            }
        }
        try {
            runTrip(0)
            assertThat(archive.list()).isEmpty()
            TripRecording.optIn(app, false, true)
            assertThat(TripRecording.optedIn(app, true)).isFalse()
            runTrip(1)
            assertThat(archive.list().single().shadow).isNull()
            TripRecording.optInShadow(app, false, true)
            assertThat(TripRecording.shadowOptedIn(app, true)).isFalse()
            runTrip(2)
            val compared = archive.list().single { it.shadow != null }
            assertThat(compared.shadow?.comparisons).isEqualTo(2)
            assertThat(compared.shadow?.modelsLoaded).isTrue()
            assertThat(compared.shadow?.status).isEqualTo("finished")
            val live = archive.list().map {
                java.io.File(app.noBackupFilesDir, "gps-protected/${it.id}/live.ndjson").readText()
            }
            assertThat(live).hasSize(2)
            assertThat(live[0]).isEqualTo(live[1])
            TripRecording.optIn(app, false, false)
            runTrip(3)
            assertThat(archive.list()).hasSize(2)
            for (entry in archive.list()) {
                assertThat(entry.protectedTrip).isTrue()
                assertThat(entry.report?.accepted).isEqualTo(1)
                assertThat(entry.report?.samples).isEqualTo(2)
                val dir = java.io.File(app.noBackupFilesDir, "gps-protected/" + entry.id)
                assertThat(java.io.File(dir, "live.ndjson").readText()).contains("\"accepted\":false")
                assertThat(java.io.File(dir, "fixes.ndjson").readText()).contains("\"bearingDegrees\":20")
            }
        } finally {
            TripRecording.optIn(app, false, false)
            archive.deleteAll()
        }
    }

    private fun savedTrip() = ActiveTripEntity(
        id = "trip", serverTripId = "server", routeId = "route",
        destinationLabel = "Home", destinationLatitude = 28.62, destinationLongitude = 77.21,
        encodedPolyline = "??", passengerName = "Asha", countryCode = "IN",
        emergencyNumber = "112", state = "ArmedOnRoute", startedAtEpochMillis = 500,
        latestLatitude = 28.61, latestLongitude = 77.2, latestSpeedMetresPerSecond = null,
        endedAtEpochMillis = null,
    )

    private fun replaceLocationClient(service: TripTrackingService, locationClient: FusedLocationProviderClient) {
        TripTrackingService::class.java.getDeclaredField("locationClient").apply {
            isAccessible = true
            set(service, locationClient)
        }
    }

    private fun awaitMainWork(condition: () -> Boolean) {
        val deadline = System.nanoTime() + TimeUnit.SECONDS.toNanos(5)
        while (System.nanoTime() < deadline) {
            shadowOf(Looper.getMainLooper()).idle()
            if (condition()) return
        }
        assertThat(condition()).isTrue()
    }
}
