package com.routeguard.app.repository

import com.routeguard.app.BuildConfig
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
    private val localAlertsOnly: Boolean = BuildConfig.LOCAL_ALERTS_ONLY,
) {
    private val registrationMutex = Mutex()
    private val tripMutex = Mutex()
    val settings: Flow<SettingsEntity?> = dao.observeSettings()
    val contacts: Flow<List<TrustedContactEntity>> = dao.observeContacts()
    val activeTrip: Flow<ActiveTripEntity?> = dao.observeActiveTrip()

    suspend fun saveLocalSetup(settings: SettingsEntity) {
        check(localAlertsOnly)
        dao.saveSettings(settings)
    }

    suspend fun saveSetup(settings: SettingsEntity, contact: TrustedContactEntity) = dao.saveSetup(settings, contact)

    suspend fun searchPlaces(query: String): List<PlaceDto> {
        ensureRegistered()
        return api.searchPlaces(query).places
    }

    suspend fun computeRoutes(
        origin: CoordinateDto,
        destination: CoordinateDto,
        intermediates: List<CoordinateDto>,
    ): List<RouteDto> {
        ensureRegistered()
        return api.routes(RouteRequest(origin, destination, intermediates)).routes
    }

    suspend fun beginTrip(route: SavedRouteEntity): ActiveTripEntity = tripMutex.withLock {
        check(dao.getActiveTrip() == null) { "A protected trip is already active" }
        val settings = requireNotNull(dao.getSettings()) { "Safety setup is incomplete" }
        val contacts = if (localAlertsOnly) emptyList() else dao.getContacts().also {
            require(it.isNotEmpty()) { "At least one trusted contact is required" }
            ensureRegistered(settings.passengerName)
        }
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
        if (localAlertsOnly) {
            dao.saveActiveTrip(trip)
            return@withLock trip
        }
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
        locationAtMillis: Long? = null,
        manualSosRequestId: String? = null,
    ): Boolean {
        val serverTripId = requireNotNull(trip.serverTripId) { "Trip has not been registered with the alert server" }
        val time = DateTimeFormatter.ofPattern("h:mm a z")
            .withZone(ZoneId.systemDefault())
            .format(Instant.ofEpochMilli(occurredAtMillis))
        val response = api.sendAlert(
            serverTripId,
            AlertRequest(
                stage = stage,
                idempotencyKey = alertIdempotencyKey(trip.id, stage, manual, manualSosRequestId),
                latitude = latitude,
                longitude = longitude,
                localTime = time,
                manual = manual,
                locationAt = locationAtMillis?.takeIf { it in 1..occurredAtMillis }
                    ?.let { Instant.ofEpochMilli(it).toString() },
            ),
        )
        if (stage == "early_warning" && response.code() == 422) return false
        check(response.isSuccessful) { "Alert delivery request failed with HTTP ${response.code()}" }
        return true
    }

    suspend fun endTrip(tripId: String) = dao.endTrip(tripId, System.currentTimeMillis())

    private suspend fun ensureRegistered(displayName: String? = null) = registrationMutex.withLock {
        if (authStore.deviceToken != null) return@withLock
        val name = if (localAlertsOnly) null else displayName ?: dao.getSettings()?.passengerName
        val request = withContext(Dispatchers.IO) {
            RegisterDeviceRequest(authStore.installationId, name, authStore.registrationToken)
        }
        val response = api.registerDevice(request)
        authStore.deviceToken = response.token
    }
}

internal fun alertIdempotencyKey(tripId: String, stage: String, manual: Boolean, manualSosRequestId: String? = null): String =
    if (manual) "$tripId:$stage:manual" + (manualSosRequestId?.let { ":$it" } ?: "") else "$tripId:$stage"
