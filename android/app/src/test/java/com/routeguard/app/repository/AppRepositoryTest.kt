package com.routeguard.app.repository

import com.google.common.truth.Truth.assertThat
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.AuthStore
import com.routeguard.app.data.RouteGuardDao
import com.routeguard.app.data.SavedRouteEntity
import com.routeguard.app.data.SettingsEntity
import com.routeguard.app.data.TrustedContactEntity
import com.routeguard.app.network.AlertRequest
import com.routeguard.app.network.CoordinateDto
import com.routeguard.app.network.CreateTripRequest
import com.routeguard.app.network.CreateTripResponse
import com.routeguard.app.network.EncodedPolylineDto
import com.routeguard.app.network.LocalizedTextDto
import com.routeguard.app.network.PlaceDto
import com.routeguard.app.network.PlaceSearchResponse
import com.routeguard.app.network.RegisterDeviceRequest
import com.routeguard.app.network.RegisterDeviceResponse
import com.routeguard.app.network.RouteDto
import com.routeguard.app.network.RouteGuardApi
import com.routeguard.app.network.RouteRequest
import com.routeguard.app.network.RoutesResponse
import io.mockk.Runs
import io.mockk.coEvery
import io.mockk.coVerify
import io.mockk.every
import io.mockk.just
import io.mockk.mockk
import io.mockk.slot
import io.mockk.verify
import kotlinx.coroutines.flow.emptyFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.runTest
import okhttp3.ResponseBody.Companion.toResponseBody
import org.junit.Assert.assertThrows
import org.junit.Before
import org.junit.Test
import retrofit2.Response

class AppRepositoryTest {
    private lateinit var dao: RouteGuardDao
    private lateinit var api: RouteGuardApi
    private lateinit var authStore: AuthStore
    private lateinit var repository: AppRepository

    @Before
    fun setUp() {
        dao = mockk(relaxed = true)
        api = mockk()
        authStore = mockk()
        every { dao.observeSettings() } returns emptyFlow()
        every { dao.observeContacts() } returns emptyFlow()
        every { dao.observeActiveTrip() } returns emptyFlow()
        coEvery { dao.getActiveTrip() } returns null
        repository = AppRepository(dao, api, authStore, localAlertsOnly = false)
    }

    private fun stubMissingRegistration() {
        every { authStore.deviceToken } returns null
        every { authStore.installationId } returns "7d136e47-f15c-4b95-a426-b47c93c1b3d2"
        every { authStore.registrationToken } returns "registration-token"
        every { authStore.deviceToken = any() } just Runs
        coEvery { api.registerDevice(any()) } returns RegisterDeviceResponse("device", "new-token")
    }

    @Test
    fun saveSetupOnlyUpdatesLocalSettingsAndContact() = runTest {
        val settings = settings()
        val contact = contact()

        repository.saveSetup(settings, contact)

        coVerify { dao.saveSetup(settings, contact) }
        coVerify(exactly = 0) { api.registerDevice(any()) }
    }

    @Test
    fun repositoryExposesSettingsContactsAndActiveTripFlows() = runTest {
        val expectedSettings = settings()
        val expectedContacts = listOf(contact())
        val expectedTrip = trip()
        every { dao.observeSettings() } returns flowOf(expectedSettings)
        every { dao.observeContacts() } returns flowOf(expectedContacts)
        every { dao.observeActiveTrip() } returns flowOf(expectedTrip)
        val repository = AppRepository(dao, api, authStore)

        assertThat(repository.settings).isSameInstanceAs(dao.observeSettings())
        assertThat(repository.contacts).isSameInstanceAs(dao.observeContacts())
        assertThat(repository.activeTrip).isSameInstanceAs(dao.observeActiveTrip())
    }

    @Test
    fun existingRegistrationIsReusedForPlaceSearch() = runTest {
        every { authStore.deviceToken } returns "existing-token"
        val place = place()
        coEvery { api.searchPlaces("hospital") } returns PlaceSearchResponse(listOf(place))

        assertThat(repository.searchPlaces("hospital")).containsExactly(place)

        coVerify(exactly = 0) { dao.getSettings() }
        coVerify(exactly = 0) { api.registerDevice(any()) }
    }

    @Test
    fun placeSearchUsesSavedPassengerNameWhenRegistrationIsMissing() = runTest {
        stubMissingRegistration()
        coEvery { dao.getSettings() } returns settings()
        coEvery { api.searchPlaces("hospital") } returns PlaceSearchResponse()

        repository.searchPlaces("hospital")

        coVerify { api.registerDevice(RegisterDeviceRequest("7d136e47-f15c-4b95-a426-b47c93c1b3d2", "Asha", "registration-token")) }
        verify { authStore.deviceToken = "new-token" }
    }

    @Test
    fun routeRequestCarriesOriginDestinationAndWaypoints() = runTest {
        every { authStore.deviceToken } returns "existing-token"
        val request = slot<RouteRequest>()
        val route = routeDto()
        coEvery { api.routes(capture(request)) } returns RoutesResponse(listOf(route))
        val origin = CoordinateDto(28.60, 77.20)
        val destination = CoordinateDto(28.70, 77.30)
        val waypoint = CoordinateDto(28.65, 77.25)

        assertThat(repository.computeRoutes(origin, destination, listOf(waypoint))).containsExactly(route)
        assertThat(request.captured).isEqualTo(RouteRequest(origin, destination, listOf(waypoint)))
        coVerify(exactly = 0) { dao.getSettings() }
    }

    @Test
    fun beginTripRequiresCompletedSetup() {
        coEvery { dao.getSettings() } returns null

        val error = assertThrows(IllegalArgumentException::class.java) {
            runTest { repository.beginTrip(savedRoute()) }
        }

        assertThat(error).hasMessageThat().contains("Safety setup is incomplete")
    }

    @Test
    fun localTripUsesNoContactsAndNeverCreatesAServerTrip() = runTest {
        val local = AppRepository(dao, api, authStore, localAlertsOnly = true)
        coEvery { dao.getSettings() } returns settings()
        val trip = local.beginTrip(savedRoute())
        assertThat(trip.serverTripId).isNull()
        coVerify { dao.saveActiveTrip(trip) }
        coVerify(exactly = 0) { dao.getContacts() }
        coVerify(exactly = 0) { api.registerDevice(any()) }
        coVerify(exactly = 0) { api.createTrip(any()) }
    }

    @Test
    fun localPlanningRegistersWithoutAPassengerName() = runTest {
        val local = AppRepository(dao, api, authStore, localAlertsOnly = true)
        stubMissingRegistration()
        coEvery { dao.getSettings() } returns settings()
        coEvery { api.searchPlaces("metro") } returns PlaceSearchResponse()
        local.searchPlaces("metro")
        coVerify { api.registerDevice(match { it.displayName == null }) }
        coVerify(exactly = 0) { dao.getSettings() }
    }

    @Test
    fun beginTripRequiresAtLeastOneContact() {
        coEvery { dao.getSettings() } returns settings()
        coEvery { dao.getContacts() } returns emptyList()

        val error = assertThrows(IllegalArgumentException::class.java) {
            runTest { repository.beginTrip(savedRoute()) }
        }

        assertThat(error).hasMessageThat().contains("trusted contact")
    }

    @Test
    fun beginTripRegistersServerBeforePersistingActiveTrip() = runTest {
        every { authStore.deviceToken } returns "registered"
        coEvery { dao.getSettings() } returns settings()
        coEvery { dao.getContacts() } returns listOf(contact())
        val request = slot<CreateTripRequest>()
        coEvery { api.createTrip(capture(request)) } returns CreateTripResponse("server-trip", "share")
        val route = savedRoute()

        val trip = repository.beginTrip(route)

        assertThat(trip.serverTripId).isEqualTo("server-trip")
        assertThat(request.captured.countryCode).isEqualTo("IN")
        assertThat(request.captured.emergencyNumber).isEqualTo("112")
        assertThat(request.captured.contacts.single().phoneNumberE164).isEqualTo("+919876543210")
        coVerify { dao.saveRoute(route) }
        coVerify { dao.saveActiveTrip(match { it.serverTripId == "server-trip" }) }
    }

    @Test
    fun failedServerTripCreationDoesNotCreateGhostActiveTrip() {
        every { authStore.deviceToken } returns "registered"
        coEvery { dao.getSettings() } returns settings()
        coEvery { dao.getContacts() } returns listOf(contact())
        coEvery { api.createTrip(any()) } throws IllegalStateException("offline")

        assertThrows(IllegalStateException::class.java) {
            runTest { repository.beginTrip(savedRoute()) }
        }

        coVerify(exactly = 0) { dao.saveActiveTrip(any()) }
    }

    @Test
    fun sendAlertRejectsTripWithoutServerRegistration() {
        val error = assertThrows(IllegalArgumentException::class.java) {
            runTest { repository.sendAlert(trip(serverTripId = null), "emergency", 28.61, 77.20) }
        }
        assertThat(error).hasMessageThat().contains("not been registered")
    }

    @Test
    fun sendAlertUsesStableIdempotencyKey() = runTest {
        val request = slot<AlertRequest>()
        coEvery { api.sendAlert("server-trip", capture(request)) } returns Response.success(Unit)

        repository.sendAlert(trip(), "early_warning", 28.61, 77.20, locationAtMillis = 1000)

        assertThat(request.captured.stage).isEqualTo("early_warning")
        assertThat(request.captured.idempotencyKey).isEqualTo("local-trip:early_warning")
        assertThat(request.captured.latitude).isEqualTo(28.61)
        assertThat(request.captured.longitude).isEqualTo(77.20)
        assertThat(request.captured.locationAt).isEqualTo("1970-01-01T00:00:01Z")
    }

    @Test
    fun manualAlertCanBeQueuedBeforeAFirstLocationFix() = runTest {
        val request = slot<AlertRequest>()
        coEvery { api.sendAlert("server-trip", capture(request)) } returns Response.success(Unit)

        repository.sendAlert(trip(), "emergency", null, null, occurredAtMillis = 0, manual = true)

        assertThat(request.captured.manual).isTrue()
        assertThat(request.captured.latitude).isNull()
        assertThat(request.captured.longitude).isNull()
        assertThat(request.captured.idempotencyKey).isEqualTo("local-trip:emergency:manual")
        // A retry restored from an older queue has no explicit SOS request ID.
        assertThat(alertIdempotencyKey("local-trip", "emergency", manual = true))
            .isEqualTo(request.captured.idempotencyKey)
        assertThat(alertIdempotencyKey("local-trip", "emergency", manual = false))
            .isNotEqualTo(request.captured.idempotencyKey)
        assertThat(request.captured.locationAt).isNull()
    }

    @Test
    fun aManualAlertRetryKeepsItsRequestIdAndDropsAFutureSavedFixTime() = runTest {
        val requests = mutableListOf<AlertRequest>()
        coEvery { api.sendAlert("server-trip", capture(requests)) } returns Response.success(Unit)

        repeat(2) {
            repository.sendAlert(trip(), "emergency", 28.61, 77.2, 1_000,
                manual = true, locationAtMillis = 2_000, manualSosRequestId = "sos-one")
        }
        repository.sendAlert(trip(), "emergency", null, null, 1_700, manual = true, manualSosRequestId = "sos-two")

        assertThat(requests.map { it.idempotencyKey }).containsExactly(
            "local-trip:emergency:manual:sos-one", "local-trip:emergency:manual:sos-one", "local-trip:emergency:manual:sos-two",
        ).inOrder()
        assertThat(requests.first().locationAt).isNull()
    }

    @Test
    fun sendAlertRejectsNonSuccessfulServerResponseSoWorkerCanRetry() {
        coEvery { api.sendAlert("server-trip", any()) } returns
            Response.error(503, "unavailable".toResponseBody())

        assertThrows(IllegalStateException::class.java) {
            runTest { repository.sendAlert(trip(), "emergency", 28.61, 77.20) }
        }

        coVerify(exactly = 1) { api.sendAlert("server-trip", any()) }
    }

    @Test
    fun earlyWarningWithoutAnEligibleContactCanBeSkipped() = runTest {
        coEvery { api.sendAlert("server-trip", any()) } returns
            Response.error(422, "no eligible contacts".toResponseBody())

        assertThat(repository.sendAlert(trip(), "early_warning", 28.61, 77.20)).isFalse()
    }

    @Test
    fun endTripMarksTheRequestedLocalTripEnded() = runTest {
        repository.endTrip("local-trip")
        coVerify { dao.endTrip("local-trip", any()) }
    }

    private fun settings() = SettingsEntity(
        passengerName = "Asha",
        countryCode = "IN",
        emergencyNumber = "112",
        cancellationCredentialPolicy = "DEVICE_CREDENTIAL",
    )

    private fun contact() = TrustedContactEntity(
        id = "contact",
        displayName = "Mehul",
        phoneNumberE164 = "+919876543210",
    )

    private fun savedRoute() = SavedRouteEntity(
        id = "route",
        destinationLabel = "Home",
        destinationLatitude = 28.62,
        destinationLongitude = 77.21,
        encodedPolyline = "encoded",
        distanceMetres = 1_000,
        durationSeconds = 300,
        createdAtEpochMillis = 0,
    )

    private fun trip(serverTripId: String? = "server-trip") = ActiveTripEntity(
        id = "local-trip",
        serverTripId = serverTripId,
        routeId = "route",
        destinationLabel = "Home",
        destinationLatitude = 28.62,
        destinationLongitude = 77.21,
        encodedPolyline = "encoded",
        passengerName = "Asha",
        countryCode = "IN",
        emergencyNumber = "112",
        state = "ArmedOnRoute",
        startedAtEpochMillis = 0,
        latestLatitude = null,
        latestLongitude = null,
        latestSpeedMetresPerSecond = null,
        endedAtEpochMillis = null,
    )

    private fun place() = PlaceDto(
        id = "place",
        displayName = LocalizedTextDto("Home"),
        location = CoordinateDto(28.62, 77.21),
    )

    private fun routeDto() = RouteDto(
        distanceMeters = 1_000,
        duration = "300s",
        polyline = EncodedPolylineDto("encoded"),
    )
}
