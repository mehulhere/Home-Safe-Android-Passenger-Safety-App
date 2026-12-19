package com.routeguard.app.repository

import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.AuthStore
import com.routeguard.app.data.RouteGuardDao
import com.routeguard.app.data.SavedRouteEntity
import com.routeguard.app.data.SettingsEntity
import com.routeguard.app.data.TrustedContactEntity
import com.routeguard.app.network.AlertRequest
import com.routeguard.app.network.ContactDto
import com.routeguard.app.network.CoordinateDto
import com.routeguard.app.network.CreateTripRequest
import com.routeguard.app.network.PlaceDto
import com.routeguard.app.network.RegisterDeviceRequest
import com.routeguard.app.network.RouteDto
import com.routeguard.app.network.RouteGuardApi
import com.routeguard.app.network.RouteRequest
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import java.time.Instant
import java.time.ZoneId
import java.time.format.DateTimeFormatter
import java.util.UUID

class AppRepository(
    private val dao: RouteGuardDao,
    private val api: RouteGuardApi,
    private val authStore: AuthStore,
) {
    private val registrationMutex = Mutex()
    private val tripMutex = Mutex()
    val settings: Flow<SettingsEntity?> = dao.observeSettings()
    val contacts: Flow<List<TrustedContactEntity>> = dao.observeContacts()
    val activeTrip: Flow<ActiveTripEntity?> = dao.observeActiveTrip()

    suspend fun saveSetup(settings: SettingsEntity, contact: TrustedContactEntity) {
        dao.saveSetup(settings, contact)
        ensureRegistered(settings.passengerName)
    }

    suspend fun searchPlaces(query: String): List<PlaceDto> {
        ensureRegistered(dao.getSettings()?.passengerName)
        return api.searchPlaces(query).places
    }

    suspend fun computeRoutes(
        origin: CoordinateDto,
        destination: CoordinateDto,
        intermediates: List<CoordinateDto>,
    ): List<RouteDto> {
        ensureRegistered(dao.getSettings()?.passengerName)
        return api.routes(RouteRequest(origin, destination, intermediates)).routes
    }

    suspend fun beginTrip(route: SavedRouteEntity): ActiveTripEntity = tripMutex.withLock {
        check(dao.getActiveTrip() == null) { "A protected trip is already active" }
        val settings = requireNotNull(dao.getSettings()) { "Safety setup is incomplete" }
        val contacts = dao.getContacts()
        require(contacts.isNotEmpty()) { "At least one trusted contact is required" }
        ensureRegistered(settings.passengerName)
        dao.saveRoute(route)
        val trip = ActiveTripEntity(
            id = UUID.randomUUID().toString(),
            serverTripId = null,
            routeId = route.id,
            destinationLabel = route.destinationLabel,
            destinationLatitude = route.destinationLatitude,
            destinationLongitude = route.destinationLongitude,
            encodedPolyline = route.encodedPolyline,
            passengerName = settings.passengerName,
            countryCode = settings.countryCode,
            emergencyNumber = settings.emergencyNumber,
            state = "ArmedOnRoute",
            startedAtEpochMillis = System.currentTimeMillis(),
            latestLatitude = null,
            latestLongitude = null,
            latestSpeedMetresPerSecond = null,
            endedAtEpochMillis = null,
        )
        val response = api.createTrip(
            CreateTripRequest(
                clientTripId = trip.id,
                passengerName = trip.passengerName,
                destinationLabel = trip.destinationLabel,
                destination = CoordinateDto(trip.destinationLatitude, trip.destinationLongitude),
                encodedPolyline = trip.encodedPolyline,
                countryCode = trip.countryCode,
                emergencyNumber = trip.emergencyNumber,
                contacts = contacts.map {
                    ContactDto(
                        it.displayName,
                        it.phoneNumberE164,
                        it.receivesEarlyWarning,
                        it.receivesEmergencyAlert,
                    )
                },
            ),
        )
        val activeTrip = trip.copy(serverTripId = response.tripId)
        dao.saveActiveTrip(activeTrip)
        activeTrip
    }

    suspend fun sendAlert(
        trip: ActiveTripEntity,
        stage: String,
        latitude: Double?,
        longitude: Double?,
        occurredAtMillis: Long = System.currentTimeMillis(),
        manual: Boolean = false,
    ) {
        val serverTripId = requireNotNull(trip.serverTripId) { "Trip has not been registered with the alert server" }
        val time = DateTimeFormatter.ofPattern("h:mm a z")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(occurredAtMillis))
        val response = api.sendAlert(
            serverTripId,
            AlertRequest(
                stage = stage,
                idempotencyKey = "${trip.id}:$stage",
                latitude = latitude,
                longitude = longitude,
                localTime = time,
                manual = manual,
            ),
        )
        check(response.isSuccessful) { "Alert delivery request failed with HTTP ${response.code()}" }
    }

    suspend fun endTrip(tripId: String) = dao.endTrip(tripId, System.currentTimeMillis())

    private suspend fun ensureRegistered(displayName: String?) = registrationMutex.withLock {
        if (authStore.deviceToken != null) return@withLock
        val request = withContext(Dispatchers.IO) {
            RegisterDeviceRequest(authStore.installationId, displayName, authStore.registrationToken)
        }
        val response = api.registerDevice(request)
        authStore.deviceToken = response.token
    }
}
