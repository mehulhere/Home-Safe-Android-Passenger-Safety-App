package com.routeguard.app.ui

import com.routeguard.app.BuildConfig
import android.Manifest
import android.app.Application
import android.app.KeyguardManager
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.SystemClock
import androidx.core.content.ContextCompat
import androidx.lifecycle.AndroidViewModel
import androidx.lifecycle.viewModelScope
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.CurrentLocationRequest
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
import kotlinx.coroutines.flow.onEach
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
    val editingSafetySetup: Boolean = false,
    val locatingOrigin: Boolean = false,
    val setupError: String? = null,
    val error: String? = null,
) {
    internal fun clearDestination() = if (startingTrip) this else copy(
        destination = null, waypoints = emptyList(), placeResults = emptyList(),
        routes = emptyList(), selectedRouteIndex = 0, searching = false, loadingRoute = false, error = null,
    )

    internal fun selectRoute(index: Int) =
        if (!startingTrip && PlannerPolicy.isRouteSelectionValid(index, routes.size)) copy(selectedRouteIndex = index)
        else this

    val busy: Boolean get() = searching || loadingRoute || startingTrip || locatingOrigin
}

class RouteGuardViewModel(application: Application) : AndroidViewModel(application) {
    private val app = application as RouteGuardApplication
    private val repository = app.container.repository
    private val locationClient = LocationServices.getFusedLocationProviderClient(application)

    val settings = repository.settings.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)
    val contacts = repository.contacts.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())
    private val _tripLoaded = MutableStateFlow(false)
    val tripLoaded = _tripLoaded.asStateFlow()
    val activeTrip: StateFlow<ActiveTripEntity?> = repository.activeTrip
        .onEach { _tripLoaded.value = true }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    private val _planner = MutableStateFlow(PlannerState())
    val planner = _planner.asStateFlow()
    private var originJob: Job? = null
    private var routeJob: Job? = null
    private var searchJob: Job? = null
    private var originMeasuredAtMillis: Long? = null

    fun leavePlanner() {
        if (_planner.value.startingTrip || _planner.value.savingSetup) return
        originJob?.cancel()
        searchJob?.cancel()
        routeJob?.cancel()
        originMeasuredAtMillis = null
        _planner.value = PlannerState()
    }

    fun editSafetySetup() {
        _planner.value = _planner.value.copy(editingSafetySetup = true, setupError = null)
    }

    fun cancelSafetySetupEdit() {
        _planner.value = _planner.value.copy(editingSafetySetup = false, setupError = null)
    }

    fun saveSetup(
        passengerName: String,
        countryCode: String,
        contactName: String,
        contactPhone: String,
    ) {
        if (_planner.value.savingSetup) return
        _planner.value = _planner.value.copy(savingSetup = true, setupError = null)
        viewModelScope.launch {
            runCatching {
                if (BuildConfig.LOCAL_ALERTS_ONLY) {
                    repository.saveLocalSetup(SettingsEntity(
                        passengerName = "Passenger", countryCode = "IN",
                        emergencyNumber = EmergencyNumberResolver.numberFor("IN"),
                        cancellationCredentialPolicy = "DEVICE_CREDENTIAL",
                    ))
                    return@runCatching
                }
                val setup = PlannerPolicy.validateSetup(passengerName, countryCode, contactName, contactPhone)
                repository.saveSetup(
                    SettingsEntity(
                        passengerName = setup.passengerName,
                        countryCode = setup.countryCode,
                        emergencyNumber = EmergencyNumberResolver.numberFor(setup.countryCode),
                        cancellationCredentialPolicy = "DEVICE_CREDENTIAL",
                    ),
                    TrustedContactEntity(
                        id = contacts.value.firstOrNull()?.id ?: UUID.randomUUID().toString(),
                        displayName = setup.contactName,
                        phoneNumberE164 = setup.contactPhone,
                    ),
                )
            }.onSuccess {
                _planner.value = _planner.value.copy(editingSafetySetup = false)
            }.onFailure {
                ensureActive()
                _planner.value = _planner.value.copy(setupError = it.message ?: "Unable to save safety setup")
            }
            _planner.value = _planner.value.copy(savingSetup = false)
        }
    }

    suspend fun resumeProtectionOrPlanner(hasPlannerPermissions: Boolean) {
        // The UI flow initially contains null even when Room has an unfinished trip.
        val trip = app.container.database.dao().getActiveTrip()
        if (trip == null) {
            if (hasPlannerPermissions) refreshOrigin()
            return
        }
        try {
            // Called only while the activity is resumed. The service promotes itself
            // after checking permissions and serializes this with sticky restarts.
            app.startService(Intent(app, TripTrackingService::class.java).setAction(TripTrackingService.ActionStart))
        } catch (_: RuntimeException) {
            app.container.database.dao().markTrackingUnavailable(trip.id)
        }
    }

    fun refreshOrigin() {
        if (_planner.value.startingTrip) return
        if (ContextCompat.checkSelfPermission(app, Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED) return
        originJob?.cancel()
        _planner.value = _planner.value.copy(locatingOrigin = true)
        originJob = viewModelScope.launch {
            runCatching { currentLocation() }
                .onSuccess { location ->
                    ensureActive()
                    updateOrigin(location)
                }
                .onFailure {
                    ensureActive()
                    updateError(it.message ?: "Unable to read current location")
                }
            _planner.value = _planner.value.copy(locatingOrigin = false)
        }
    }

    private fun updateOrigin(location: android.location.Location): Boolean {
        val state = _planner.value
        val point = GeoPoint(location.latitude, location.longitude)
        originMeasuredAtMillis = location.elapsedRealtimeNanos / 1_000_000
        val changed = state.origin?.let {
            RouteGeometry.haversineMetres(GeoPoint(it.latitude, it.longitude), point) >= PlannerOriginMovementMetres
        } ?: true
        _planner.value = state.copy(
            origin = if (changed) CoordinateDto(point.latitude, point.longitude) else state.origin,
            error = null,
        )
        if (state.destination != null && (changed || (!state.loadingRoute && state.routes.isEmpty()))) recalculateRoutes()
        return changed
    }

    private fun hasFreshOrigin(): Boolean = originMeasuredAtMillis?.let {
        SystemClock.elapsedRealtime() - it in 0..PlannerOriginMaxAgeMillis
    } == true

    fun editDestination() {
        if (_planner.value.startingTrip) return
        searchJob?.cancel()
        routeJob?.cancel()
        _planner.value = _planner.value.clearDestination()
    }

    fun searchPlaces(query: String) {
        if (_planner.value.searching || _planner.value.startingTrip) return
        if (query != _planner.value.destination?.displayName?.text) editDestination()
        val normalizedQuery = query.trim()
        if (normalizedQuery.length < 2) return updateError("Enter at least two characters")
        _planner.value = _planner.value.copy(searching = true, placeResults = emptyList(), error = null)
        searchJob = viewModelScope.launch {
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
                    val invalidQuery = BuildConfig.LOCAL_ALERTS_ONLY && it is retrofit2.HttpException && it.code() == 400
                    updateError(if (invalidQuery) "Enter a valid place name of 2 to 200 characters" else planningError(it))
                }
            _planner.value = _planner.value.copy(searching = false)
        }
    }

    fun selectDestination(place: PlaceDto) {
        if (_planner.value.startingTrip) return
        routeJob?.cancel()
        _planner.value = _planner.value.copy(
            destination = place, placeResults = emptyList(), waypoints = emptyList(),
            routes = emptyList(), selectedRouteIndex = 0, loadingRoute = false,
        )
        if (hasFreshOrigin()) recalculateRoutes() else refreshOrigin()
    }

    fun addWaypoint(point: CoordinateDto) {
        val state = _planner.value
        if (state.startingTrip || !PlannerPolicy.canAddWaypoint(state.destination != null, state.waypoints.size)) return
        routeJob?.cancel()
        _planner.value = state.copy(
            waypoints = state.waypoints + point, routes = emptyList(), selectedRouteIndex = 0, loadingRoute = false,
        )
        if (hasFreshOrigin()) recalculateRoutes() else refreshOrigin()
    }

    fun selectRoute(index: Int) {
        _planner.value = _planner.value.selectRoute(index)
    }

    fun beginTrip() {
        val state = _planner.value
        if (state.busy || activeTrip.value != null) return
        if (!app.getSystemService(KeyguardManager::class.java).isDeviceSecure) {
            return updateError("Set a device PIN, pattern, or password before starting protection")
        }
        val destination = state.destination ?: return updateError("Choose a destination")
        val route = state.routes.getOrNull(state.selectedRouteIndex) ?: return updateError("Choose a route")
        _planner.value = state.copy(startingTrip = true, error = null)
        viewModelScope.launch {
            runCatching {
                if (!hasFreshOrigin() && updateOrigin(currentLocation())) {
                    _planner.value = _planner.value.copy(startingTrip = false)
                    return@launch
                }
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

    fun sendManualAlert(repeatConfirmed: Boolean) {
        val trip = activeTrip.value ?: return
        if (trip.serverTripId == null) return
        val requestId = UUID.randomUUID().toString()
        try {
            app.startService(
                Intent(app, TripTrackingService::class.java).setAction(TripTrackingService.ActionSendAlertNow)
                    .putExtra(TripTrackingService.ExtraSosTripId, trip.id)
                    .putExtra(TripTrackingService.ExtraSosRequestId, requestId)
                    .putExtra(TripTrackingService.ExtraSosRepeatConfirmed, repeatConfirmed),
            )
        } catch (_: RuntimeException) {
            viewModelScope.launch { AlertDeliveryWorker.enqueueManualSos(app, trip.id, requestId, repeatConfirmed) }
        }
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
            leavePlanner()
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
                    PlannerPolicy.hasRouteSegment(route.polyline.encodedPolyline)
                }
                check(routes.isEmpty() || validRoutes.isNotEmpty()) { "The route service returned an invalid route" }
                validRoutes
            }
                .onSuccess { routes ->
                    ensureActive()
                    _planner.value = _planner.value.copy(
                        routes = routes,
                        selectedRouteIndex = 0,
                        error = if (routes.isEmpty()) "No driving route found. Check coverage and try a nearby road." else null,
                    )
                }
                .onFailure {
                    ensureActive()
                    updateError(planningError(it))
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
            val request = CurrentLocationRequest.Builder()
                .setPriority(Priority.PRIORITY_HIGH_ACCURACY)
                .setMaxUpdateAgeMillis(5_000)
                .setDurationMillis(12_000)
                .build()
            locationClient.getCurrentLocation(request, tokenSource.token)
                .addOnSuccessListener { location ->
                    val age = location?.let { SystemClock.elapsedRealtime() - it.elapsedRealtimeNanos / 1_000_000 }
                    if (location != null && age != null && age in 0..PlannerOriginMaxAgeMillis) continuation.resume(location)
                    else continuation.resumeWithException(IllegalStateException("No recent location is available"))
                }
                .addOnFailureListener(continuation::resumeWithException)
        }
    }

    private fun planningError(error: Throwable): String? = when {
        !BuildConfig.LOCAL_ALERTS_ONLY -> error.message
        error is retrofit2.HttpException && error.code() == 429 -> "Too many requests. Please try again later."
        else -> "Route planning unavailable. Check your connection and try again."
    }

    private fun updateError(message: String?) {
        _planner.value = _planner.value.copy(error = message ?: "Unknown error")
    }

    private companion object {
        const val PlannerOriginMaxAgeMillis = 30_000L
        const val PlannerOriginMovementMetres = 25.0
    }
}
