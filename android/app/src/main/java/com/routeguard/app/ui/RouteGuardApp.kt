package com.routeguard.app.ui

import com.routeguard.app.BuildConfig
import android.content.Intent
import androidx.compose.ui.platform.LocalContext
import com.routeguard.app.field.FieldTestActivity
import androidx.activity.compose.BackHandler
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Security
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.LatLng
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.Marker
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberCameraPositionState
import com.google.maps.android.compose.rememberUpdatedMarkerState
import com.routeguard.app.R
import com.routeguard.app.field.ProtectedRecordingSettings
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.SettingsEntity
import com.routeguard.app.data.TrustedContactEntity
import com.routeguard.app.network.CoordinateDto
import com.routeguard.app.network.PlaceDto
import com.routeguard.app.network.RouteDto

@Composable
fun RouteGuardApp(
    settings: SettingsEntity?,
    contacts: List<TrustedContactEntity>,
    activeTrip: ActiveTripEntity?,
    tripLoaded: Boolean,
    leavePlanner: () -> Unit,
    planner: PlannerState,
    suggestedCountry: String,
    hasPermissions: Boolean,
    requestPermissions: () -> Unit,
    openAppSettings: () -> Unit,
    hasDeviceScreenLock: Boolean,
    openSecuritySettings: () -> Unit,
    saveSetup: (String, String, String, String) -> Unit,
    editSafetySetup: () -> Unit,
    cancelSafetySetupEdit: () -> Unit,
    editDestination: () -> Unit,
    searchPlaces: (String) -> Unit,
    selectDestination: (PlaceDto) -> Unit,
    addWaypoint: (CoordinateDto) -> Unit,
    selectRoute: (Int) -> Unit,
    beginTrip: () -> Unit,
    routePoints: (RouteDto) -> List<GeoPoint>,
    refreshOrigin: () -> Unit,
    callNow: () -> Unit,
    sendManualAlert: (repeatConfirmed: Boolean) -> Unit,
    authenticateAndStop: () -> Unit,
) {
    var safety by rememberSaveable { mutableStateOf(false) }
    val context = LocalContext.current
    val canLeave = !planner.startingTrip && !planner.savingSetup
    val chooseMode = {
        if (canLeave) {
            leavePlanner()
            safety = false
        }
    }
    BackHandler(enabled = activeTrip == null && safety && !planner.editingSafetySetup, onBack = chooseMode)
    when {
        activeTrip != null -> {
            LaunchedEffect(activeTrip.id) { safety = false }
            ActiveTripScreen(activeTrip, callNow, sendManualAlert, authenticateAndStop)
        }
        !tripLoaded -> Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) { CircularProgressIndicator() }
        !safety -> ModeChooser(onSafety = { safety = true }, onRecord = {
            context.startActivity(Intent(context, FieldTestActivity::class.java))
        })
        settings == null || (!BuildConfig.LOCAL_ALERTS_ONLY && contacts.isEmpty()) || planner.editingSafetySetup -> SetupScreen(
            settings, contacts.firstOrNull(), suggestedCountry, planner.setupError, planner.savingSetup,
            if (planner.editingSafetySetup) cancelSafetySetupEdit else null, saveSetup, chooseMode,
        )
        !hasPermissions -> PermissionScreen(requestPermissions, openAppSettings, editSafetySetup, chooseMode)
        else -> PlannerScreen(
            planner = planner,
            chooseMode = chooseMode,
            editDestination = editDestination,
            searchPlaces = searchPlaces,
            selectDestination = selectDestination,
            addWaypoint = addWaypoint,
            selectRoute = selectRoute,
            beginTrip = beginTrip,
            routePoints = routePoints,
            refreshOrigin = refreshOrigin,
            editSafetySetup = editSafetySetup,
            hasDeviceScreenLock = hasDeviceScreenLock,
            openSecuritySettings = openSecuritySettings,
        )
    }
}

@Composable
private fun SetupScreen(
    settings: SettingsEntity?,
    contact: TrustedContactEntity?,
    suggestedCountry: String,
    error: String?,
    saving: Boolean,
    cancelEditing: (() -> Unit)?,
    saveSetup: (String, String, String, String) -> Unit,
    chooseMode: () -> Unit,
) {
    var passengerName by rememberSaveable { mutableStateOf(settings?.passengerName.orEmpty()) }
    var contactName by rememberSaveable { mutableStateOf(contact?.displayName.orEmpty()) }
    var contactPhone by rememberSaveable { mutableStateOf(contact?.phoneNumberE164.orEmpty()) }
    var country by rememberSaveable { mutableStateOf(settings?.countryCode ?: suggestedCountry) }
    if (cancelEditing != null) BackHandler(enabled = !saving, onBack = cancelEditing)
    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(painterResource(R.drawable.ic_home_mark), contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
            Text(
                if (cancelEditing == null) "Set up Home Safe" else "Safety settings",
                style = MaterialTheme.typography.headlineLarge,
                fontWeight = FontWeight.Bold,
            )
            if (cancelEditing == null) TextButton(chooseMode, enabled = !saving) { Text("Change mode") }
            if (BuildConfig.LOCAL_ALERTS_ONLY) {
                Text("Delhi NCR · Emergency dialer 112", fontWeight = FontWeight.SemiBold)
                Text("Home Safe sounds an alarm on this phone. SMS alerts and photo sharing are unavailable. You decide whether to call 112.")
                Text("Planning sends your installation ID, search, start and destination to api.mehulpahuja.dev. Once you start, monitoring stays on this phone.")
            } else if (cancelEditing == null) {
                Text("Starting a trip shares its route and destination with the service. Location updates are shared during a safety alarm or after you send an SOS.")
            }
            Text("During protection, Home Safe also checks motion and satellite signals for missed departures. These signals stay in memory unless you enable shadow recording.",
                style = MaterialTheme.typography.bodyMedium)
            if (!BuildConfig.LOCAL_ALERTS_ONLY) {
                OutlinedTextField(passengerName, { passengerName = it }, label = { Text("Passenger name") }, modifier = Modifier.fillMaxWidth())
                Text("Emergency country", fontWeight = FontWeight.SemiBold)
                Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    FilterChip(selected = country == "IN", onClick = { country = "IN" }, label = { Text("India · 112") })
                    FilterChip(selected = country == "US", onClick = { country = "US" }, label = { Text("United States · 911") })
                }
                OutlinedTextField(contactName, { contactName = it }, label = { Text("Trusted contact name") }, modifier = Modifier.fillMaxWidth())
                OutlinedTextField(
                    contactPhone,
                    { contactPhone = it },
                    label = { Text("Phone number, e.g. +919876543210") },
                    keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Phone),
                    modifier = Modifier.fillMaxWidth(),
                )
            }
            ProtectedRecordingSettings()
            if (!BuildConfig.LOCAL_ALERTS_ONLY) Text("Automatic contact messages require stronger GPS evidence during this trial. Use Alert contacts for immediate help.")
            Text("Ending a protected trip requires biometrics or your device screen lock.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = { saveSetup(passengerName, country, contactName, contactPhone) },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text("Save safety setup") }
            if (cancelEditing != null) {
                OutlinedButton(cancelEditing, enabled = !saving, modifier = Modifier.fillMaxWidth()) { Text("Cancel") }
            }
        }
    }
}

@Composable
private fun PermissionScreen(
    requestPermissions: () -> Unit,
    openAppSettings: () -> Unit,
    editSafetySetup: () -> Unit,
    chooseMode: () -> Unit,
) {
    Box(Modifier.fillMaxSize().verticalScroll(rememberScrollState()).padding(32.dp), contentAlignment = Alignment.Center) {
        Card {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Protection needs access", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text(if (BuildConfig.LOCAL_ALERTS_ONLY)
                    "Allow precise location to check your route and notifications to see monitoring while the screen is locked."
                else "Precise location monitors the route. Camera access starts only after confirmed deviation. Notifications keep monitoring visible while the screen is locked.")
                TextButton(chooseMode) { Text("Change mode") }
                Button(requestPermissions, modifier = Modifier.fillMaxWidth()) { Text("Grant required permissions") }
                OutlinedButton(openAppSettings, modifier = Modifier.fillMaxWidth()) { Text("Open app settings") }
                OutlinedButton(editSafetySetup, modifier = Modifier.fillMaxWidth()) { Text("Safety settings") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlannerScreen(
    planner: PlannerState,
    chooseMode: () -> Unit,
    editDestination: () -> Unit,
    searchPlaces: (String) -> Unit,
    selectDestination: (PlaceDto) -> Unit,
    addWaypoint: (CoordinateDto) -> Unit,
    selectRoute: (Int) -> Unit,
    beginTrip: () -> Unit,
    routePoints: (RouteDto) -> List<GeoPoint>,
    refreshOrigin: () -> Unit,
    editSafetySetup: () -> Unit,
    hasDeviceScreenLock: Boolean,
    openSecuritySettings: () -> Unit,
) {
    LifecycleResumeEffect(Unit) {
        refreshOrigin()
        onPauseOrDispose { }
    }
    var query by rememberSaveable { mutableStateOf(planner.destination?.displayName?.text.orEmpty()) }
    val origin = planner.origin
    val streets = rememberStreetMapState()
    val cameraState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(
            origin?.let { LatLng(it.latitude, it.longitude) } ?: LatLng(28.6139, 77.2090),
            13f,
        )
    }
    LaunchedEffect(origin, streets.ready) {
        if (streets.ready) origin?.let { cameraState.animate(CameraUpdateFactory.newLatLngZoom(LatLng(it.latitude, it.longitude), 14f)) }
    }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Row(
                    Modifier.fillMaxWidth(),
                    horizontalArrangement = Arrangement.SpaceBetween,
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text("Choose the exact route", modifier = Modifier.weight(1f), style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                    TextButton(editSafetySetup, enabled = !planner.startingTrip) { Text("Safety settings") }
                }
                Row(verticalAlignment = Alignment.CenterVertically) {
                    TextButton(chooseMode, enabled = !planner.startingTrip) { Text("Change mode") }
                    if (BuildConfig.LOCAL_ALERTS_ONLY) Text("Delhi NCR · Local alarms only", style = MaterialTheme.typography.bodySmall)
                }
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = {
                            if (it != query) editDestination()
                            query = it
                        },
                        enabled = !planner.startingTrip,
                        label = { Text("Destination") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = { searchPlaces(query) }, enabled = !planner.busy) { Text("Search") }
                }
                if (planner.placeResults.isNotEmpty()) Column(Modifier.heightIn(max = 180.dp).verticalScroll(rememberScrollState())) {
                    planner.placeResults.forEach { place ->
                        OutlinedButton(onClick = {
                            query = place.displayName.text
                            selectDestination(place)
                        }, modifier = Modifier.fillMaxWidth()) {
                            Column(Modifier.fillMaxWidth()) {
                                Text(place.displayName.text, fontWeight = FontWeight.SemiBold)
                                Text(place.formattedAddress, style = MaterialTheme.typography.bodySmall)
                            }
                        }
                    }
                }
                planner.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                if (streets.showMap) {
                    GoogleMap(
                        modifier = Modifier.fillMaxSize(),
                        cameraPositionState = cameraState,
                        onMapLoaded = streets::loaded,
                        properties = MapProperties(isMyLocationEnabled = origin != null, mapStyleOptions = rememberTripMapStyle()),
                        uiSettings = MapUiSettings(myLocationButtonEnabled = false, compassEnabled = true),
                        onMapLongClick = { if (streets.ready) addWaypoint(CoordinateDto(it.latitude, it.longitude)) },
                    ) {
                        planner.destination?.let {
                            Marker(
                                state = rememberUpdatedMarkerState(LatLng(it.location.latitude, it.location.longitude)),
                                title = it.displayName.text,
                            )
                        }
                        planner.waypoints.forEachIndexed { index, point ->
                            Marker(
                                state = rememberUpdatedMarkerState(LatLng(point.latitude, point.longitude)),
                                title = "Must-pass waypoint ${index + 1}",
                            )
                        }
                        planner.routes.forEachIndexed { index, route ->
                            Polyline(
                                points = remember(route, routePoints) {
                                    routePoints(route).map { LatLng(it.latitude, it.longitude) }
                                },
                                color = if (index == planner.selectedRouteIndex) RouteBlue else Color(0xFF8D9BB5),
                                width = if (index == planner.selectedRouteIndex) 16f else 9f,
                                zIndex = if (index == planner.selectedRouteIndex) 2f else 1f,
                                clickable = true,
                                onClick = { selectRoute(index) },
                            )
                        }
                    }
                }
                if (!streets.ready) {
                    val selected = planner.routes.getOrNull(planner.selectedRouteIndex)
                    val points = remember(selected, routePoints) { selected?.let(routePoints).orEmpty() }
                    if (points.size > 1) {
                        SavedRoute(points, TripMapTrace(position = origin?.let { GeoPoint(it.latitude, it.longitude) }), RouteBlue)
                    } else {
                        Box(Modifier.fillMaxSize().background(MaterialTheme.colorScheme.surface), contentAlignment = Alignment.Center) {
                            Text(if (streets.loading) "Loading street map…" else if (BuildConfig.LOCAL_ALERTS_ONLY) "Search for a destination to preview your route" else "Street map unavailable")
                        }
                    }
                    if (streets.canRetry || points.size > 1) MapStatusBadge(streets, Modifier.align(Alignment.TopStart))
                }
                Button(
                    onClick = refreshOrigin,
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                    contentPadding = PaddingValues(12.dp),
                ) { Icon(Icons.Default.MyLocation, contentDescription = "Refresh current location") }
                if (BuildConfig.LOCAL_ALERTS_ONLY) OsmAttribution(Modifier.align(Alignment.BottomEnd))
                if (planner.busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
            Surface(shadowElevation = 8.dp) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (planner.routes.isNotEmpty()) {
                        Text(if (streets.ready) "Tap a route or long-press the map to add must-pass waypoints."
                            else "Choose a route by distance to see its path.")
                        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                            planner.routes.take(4).forEachIndexed { index, route ->
                                FilterChip(
                                    selected = index == planner.selectedRouteIndex,
                                    onClick = { selectRoute(index) },
                                    label = { Text("${(route.distanceMeters / 1000.0).let { "%.1f".format(it) }} km") },
                                )
                            }
                        }
                    }
                    if (!hasDeviceScreenLock) {
                        Text("Set a device screen lock so you can end a protected trip.")
                        TextButton(openSecuritySettings) { Text("Open screen lock settings") }
                    }
                    Button(
                        onClick = beginTrip,
                        enabled = hasDeviceScreenLock && planner.routes.isNotEmpty() && !planner.busy,
                        modifier = Modifier.fillMaxWidth().height(56.dp),
                    ) {
                        Icon(Icons.Default.Security, contentDescription = null)
                        Spacer(Modifier.size(8.dp))
                        Text("Begin protected trip")
                    }
                }
            }
        }
    }
}
