package com.routeguard.app.ui

import android.Manifest
import android.app.Application
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.google.android.gms.tasks.CancellationTokenSource
import com.routeguard.app.EmergencyNumberResolver
import com.routeguard.app.RouteGuardApplication
import com.routeguard.app.alerts.SafetyAlertController
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.RouteGeometry
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.SavedRouteEntity
import com.routeguard.app.data.SettingsEntity
import com.routeguard.app.data.TrustedContactEntity
import com.routeguard.app.network.CoordinateDto
import com.routeguard.app.network.PlaceDto
import com.routeguard.app.network.RouteDto
import com.routeguard.app.tracking.AlertDeliveryWorker
import com.routeguard.app.tracking.TripTrackingService
import kotlinx.coroutines.Job
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.suspendCancellableCoroutine
import java.util.UUID
import kotlin.coroutines.resume
import kotlin.coroutines.resumeWithException

data class PlannerState(
    val origin: CoordinateDto? = null,
    val destination: PlaceDto? = null,
    val waypoints: List<CoordinateDto> = emptyList(),
    val placeResults: List<PlaceDto> = emptyList(),
    val routes: List<RouteDto> = emptyList(),
    val selectedRouteIndex: Int = 0,
    val searching: Boolean = false,
    val loadingRoute: Boolean = false,
    val startingTrip: Boolean = false,
    val savingSetup: Boolean = false,
    val error: String? = null,
) {
    val busy: Boolean get() = searching || loadingRoute || startingTrip
}

class RouteGuardViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as RouteGuardApplication
    private val repository = app.container.repository
    private val locationClient = LocationServices.getFusedLocationProviderClient(application)

    val settings = repository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val contacts = repository.contacts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    val activeTrip: StateFlow<ActiveTripEntity?> = repository.activeTrip
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _planner = MutableStateFlow(PlannerState())
    val planner = _planner.asStateFlow()
    private var originJob: Job? = null
    private var routeJob: Job? = null

    init {
        refreshOrigin()
    }

    fun saveSetup(
        passengerName: String,
        countryCode: String,
        contactName: String,
        contactPhone: String,
    ) {
        if (_planner.value.savingSetup) return
        _planner.value = _planner.value.copy(savingSetup = true, error = null)
        viewModelScope.launch {
            runCatching {
                val setup = PlannerPolicy.validateSetup(passengerName, countryCode, contactName, contactPhone)
                repository.saveSetup(
                    SettingsEntity(
                        passengerName = setup.passengerName,
                        countryCode = setup.countryCode,
                        emergencyNumber = EmergencyNumberResolver.numberFor(setup.countryCode),
                        cancellationCredentialPolicy = "DEVICE_CREDENTIAL",
                    ),
                    TrustedContactEntity(
                        id = UUID.randomUUID().toString(),
                        displayName = setup.contactName,
                        phoneNumberE164 = setup.contactPhone,
                    ),
                )
            }.onFailure {
                ensureActive()
                updateError(it.message)
            }
            _planner.value = _planner.value.copy(savingSetup = false)
        }
    }

    fun refreshOrigin() {
        if (_planner.value.startingTrip) return
        if (ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) {
            updateError("Precise location permission is required")
            return
        }
        originJob?.cancel()
        originJob = viewModelScope.launch {
            runCatching { currentLocation() }
                .onSuccess { location ->
                    ensureActive()
                    if (_planner.value.startingTrip) return@launch
                    val origin = CoordinateDto(location.latitude, location.longitude)
                    val changed = _planner.value.origin != origin
                    _planner.value = _planner.value.copy(
                        origin = origin,
                        error = null,
                    )
                    if (changed && _planner.value.destination != null) recalculateRoutes()
                }
                .onFailure {
                    ensureActive()
                    updateError(it.message ?: "Unable to read current location")
                }
        }
    }

    fun searchPlaces(query: String) {
        if (_planner.value.searching || _planner.value.startingTrip) return
        val normalizedQuery = query.trim()
        if (normalizedQuery.length < 2) return updateError("Enter at least two characters")
        _planner.value = _planner.value.copy(searching = true, placeResults = emptyList(), error = null)
        viewModelScope.launch {
            runCatching { repository.searchPlaces(normalizedQuery) }
                .onSuccess { results ->
                    ensureActive()
                    _planner.value = _planner.value.copy(
                        placeResults = results,
                        error = if (results.isEmpty()) "No destinations found" else null,
                    )
                }
                .onFailure {
                    ensureActive()
                    updateError(it.message)
                }
            _planner.value = _planner.value.copy(searching = false)
        }
    }

    fun selectDestination(place: PlaceDto) {
        if (_planner.value.startingTrip) return
        _planner.value = _planner.value.copy(destination = place, placeResults = emptyList(), waypoints = emptyList())
        recalculateRoutes()
    }

    fun addWaypoint(point: CoordinateDto) {
        val state = _planner.value
        if (state.startingTrip || !PlannerPolicy.canAddWaypoint(state.destination != null, state.waypoints.size)) return
        _planner.value = state.copy(waypoints = state.waypoints + point)
        recalculateRoutes()
    }

    fun selectRoute(index: Int) {
        if (PlannerPolicy.isRouteSelectionValid(index, _planner.value.routes.size)) {
            _planner.value = _planner.value.copy(selectedRouteIndex = index)
        }
    }

    fun beginTrip() {
        val state = _planner.value
        if (state.busy || activeTrip.value != null) return
        val destination = state.destination ?: return updateError("Choose a destination")
        val route = state.routes.getOrNull(state.selectedRouteIndex) ?: return updateError("Choose a route")
        _planner.value = state.copy(startingTrip = true, error = null)
        viewModelScope.launch {
            runCatching {
                val saved = SavedRouteEntity(
                    id = UUID.randomUUID().toString(),
                    destinationLabel = destination.displayName.text,
                    destinationLatitude = destination.location.latitude,
                    destinationLongitude = destination.location.longitude,
                    encodedPolyline = route.polyline.encodedPolyline,
                    distanceMetres = route.distanceMeters,
                    durationSeconds = PlannerPolicy.durationSeconds(route.duration),
                    createdAtEpochMillis = System.currentTimeMillis(),
                )
                val trip = repository.beginTrip(saved)
                try {
                    ContextCompat.startForegroundService(
                        getApplication(),
                        Intent(getApplication(), TripTrackingService::class.java).setAction(TripTrackingService.ActionStart),
                    )
                } catch (error: RuntimeException) {
                    repository.endTrip(trip.id)
                    throw error
                }
            }.onFailure {
                ensureActive()
                updateError(it.message)
            }
            _planner.value = _planner.value.copy(startingTrip = false)
        }
    }

    fun sendManualAlert() {
        val trip = activeTrip.value ?: return
        AlertDeliveryWorker.enqueue(app, trip.id, "emergency", trip.latestLatitude, trip.latestLongitude, manual = true)
    }

    fun callNow() {
        val trip = activeTrip.value ?: return
        SafetyAlertController.openDialer(app, trip.emergencyNumber)
    }

    fun stopTripAfterAuthentication() {
        val tripId = activeTrip.value?.id ?: return
        viewModelScope.launch {
            repository.endTrip(tripId)
            app.stopService(Intent(app, TripTrackingService::class.java))
            app.getSystemService(NotificationManager::class.java).cancel(TripTrackingService.TrackingFailureNotificationId)
        }
    }

    fun routePoints(route: RouteDto): List<GeoPoint> = RouteGeometry.decodePolyline(route.polyline.encodedPolyline)

    private fun recalculateRoutes() {
        routeJob?.cancel()
        _planner.value = _planner.value.copy(routes = emptyList(), selectedRouteIndex = 0, loadingRoute = false)
        val state = _planner.value
        val origin = state.origin ?: return updateError("Current location is not available")
        val destination = state.destination ?: return
        _planner.value = state.copy(loadingRoute = true, error = null)
        routeJob = viewModelScope.launch {
            runCatching {
                val routes = repository.computeRoutes(origin, destination.location, state.waypoints)
                val validRoutes = routes.filter { route ->
                    runCatching { routePoints(route).isNotEmpty() }.getOrDefault(false)
                }
                check(routes.isEmpty() || validRoutes.isNotEmpty()) { "Google returned an invalid route" }
                validRoutes
            }
                .onSuccess { routes ->
                    ensureActive()
                    _planner.value = _planner.value.copy(
                        routes = routes,
                        selectedRouteIndex = 0,
                        error = if (routes.isEmpty()) "Google did not return a driving route" else null,
                    )
                }
                .onFailure {
                    ensureActive()
                    updateError(it.message)
                }
            _planner.value = _planner.value.copy(loadingRoute = false)
        }
    }

    @android.annotation.SuppressLint("MissingPermission")
    private suspend fun currentLocation(): android.location.Location {
        check(
            ContextCompat.checkSelfPermission(getApplication(), Manifest.permission.ACCESS_FINE_LOCATION) ==
                PackageManager.PERMISSION_GRANTED,
        ) { "Precise location permission is required" }
        return suspendCancellableCoroutine { continuation ->
        val tokenSource = CancellationTokenSource()
        continuation.invokeOnCancellation { tokenSource.cancel() }
        locationClient.getCurrentLocation(Priority.PRIORITY_HIGH_ACCURACY, tokenSource.token)
            .addOnSuccessListener { location ->
                if (location != null) continuation.resume(location)
                else continuation.resumeWithException(IllegalStateException("No current location is available"))
            }
            .addOnFailureListener(continuation::resumeWithException)
        }
    }

    private fun updateError(message: String?) {
        _planner.value = _planner.value.copy(error = message ?: "Unknown error")
    }
}
