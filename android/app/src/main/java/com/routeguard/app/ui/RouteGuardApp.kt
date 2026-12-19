package com.routeguard.app.ui

import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Call
import androidx.compose.material.icons.filled.LocationOn
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material.icons.filled.Security
import androidx.compose.material.icons.filled.Send
import androidx.compose.material3.Button
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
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
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.foundation.text.KeyboardOptions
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
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.SettingsEntity
import com.routeguard.app.data.TrustedContactEntity
import com.routeguard.app.network.CoordinateDto
import com.routeguard.app.network.PlaceDto
import com.routeguard.app.network.RouteDto
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.roundToInt

@Composable
fun RouteGuardApp(
    settings: SettingsEntity?,
    contacts: List<TrustedContactEntity>,
    activeTrip: ActiveTripEntity?,
    planner: PlannerState,
    suggestedCountry: String,
    hasPermissions: Boolean,
    requestPermissions: () -> Unit,
    saveSetup: (String, String, String, String) -> Unit,
    searchPlaces: (String) -> Unit,
    selectDestination: (PlaceDto) -> Unit,
    addWaypoint: (CoordinateDto) -> Unit,
    selectRoute: (Int) -> Unit,
    beginTrip: () -> Unit,
    routePoints: (RouteDto) -> List<GeoPoint>,
    refreshOrigin: () -> Unit,
    callNow: () -> Unit,
    sendManualAlert: () -> Unit,
    authenticateAndStop: () -> Unit,
) {
    when {
        activeTrip != null -> ActiveTripScreen(activeTrip, callNow, sendManualAlert, authenticateAndStop)
        settings == null || contacts.isEmpty() -> SetupScreen(suggestedCountry, planner.error, planner.savingSetup, saveSetup)
        !hasPermissions -> PermissionScreen(requestPermissions)
        else -> PlannerScreen(
            planner = planner,
            searchPlaces = searchPlaces,
            selectDestination = selectDestination,
            addWaypoint = addWaypoint,
            selectRoute = selectRoute,
            beginTrip = beginTrip,
            routePoints = routePoints,
            refreshOrigin = refreshOrigin,
        )
    }
}

@Composable
private fun SetupScreen(
    suggestedCountry: String,
    error: String?,
    saving: Boolean,
    saveSetup: (String, String, String, String) -> Unit,
) {
    var passengerName by remember { mutableStateOf("") }
    var contactName by remember { mutableStateOf("") }
    var contactPhone by remember { mutableStateOf("") }
    var country by remember { mutableStateOf(suggestedCountry) }
    Scaffold { padding ->
        Column(
            Modifier.fillMaxSize().padding(padding).padding(24.dp).verticalScroll(rememberScrollState()),
            verticalArrangement = Arrangement.spacedBy(16.dp),
        ) {
            Icon(Icons.Default.Security, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(48.dp))
            Text("Set up RouteGuard", style = MaterialTheme.typography.headlineLarge, fontWeight = FontWeight.Bold)
            Text("Starting a trip shares its route and destination with the service. Ordinary location readings stay on this phone. Contacts receive incident information when an alert is sent.")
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
            Text("Ending a protected trip requires biometrics or your device PIN. RouteGuard does not store that credential.")
            error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            Button(
                onClick = { saveSetup(passengerName, country, contactName, contactPhone) },
                enabled = !saving,
                modifier = Modifier.fillMaxWidth().height(56.dp),
            ) { Text("Save safety setup") }
        }
    }
}

@Composable
private fun PermissionScreen(requestPermissions: () -> Unit) {
    Box(Modifier.fillMaxSize().padding(32.dp), contentAlignment = Alignment.Center) {
        Card {
            Column(Modifier.padding(24.dp), verticalArrangement = Arrangement.spacedBy(16.dp)) {
                Text("Protection needs access", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Text("Precise location monitors the route. Camera access starts only after confirmed deviation. Notifications keep monitoring visible while the screen is locked.")
                Button(requestPermissions, modifier = Modifier.fillMaxWidth()) { Text("Grant required permissions") }
            }
        }
    }
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
private fun PlannerScreen(
    planner: PlannerState,
    searchPlaces: (String) -> Unit,
    selectDestination: (PlaceDto) -> Unit,
    addWaypoint: (CoordinateDto) -> Unit,
    selectRoute: (Int) -> Unit,
    beginTrip: () -> Unit,
    routePoints: (RouteDto) -> List<GeoPoint>,
    refreshOrigin: () -> Unit,
) {
    var query by remember { mutableStateOf("") }
    val origin = planner.origin
    val cameraState = rememberCameraPositionState {
        position = CameraPosition.fromLatLngZoom(
            origin?.let { LatLng(it.latitude, it.longitude) } ?: LatLng(28.6139, 77.2090),
            13f,
        )
    }
    LaunchedEffect(origin) {
        origin?.let { cameraState.animate(CameraUpdateFactory.newLatLngZoom(LatLng(it.latitude, it.longitude), 14f)) }
    }
    Scaffold { padding ->
        Column(Modifier.fillMaxSize().padding(padding)) {
            Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                Text("Choose the exact route", style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.Bold)
                Row(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                    OutlinedTextField(
                        value = query,
                        onValueChange = { query = it },
                        label = { Text("Destination") },
                        singleLine = true,
                        modifier = Modifier.weight(1f),
                    )
                    Button(onClick = { searchPlaces(query) }, enabled = !planner.busy) { Text("Search") }
                }
                planner.placeResults.forEach { place ->
                    OutlinedButton(onClick = { selectDestination(place) }, modifier = Modifier.fillMaxWidth()) {
                        Column(Modifier.fillMaxWidth()) {
                            Text(place.displayName.text, fontWeight = FontWeight.SemiBold)
                            Text(place.formattedAddress, style = MaterialTheme.typography.bodySmall)
                        }
                    }
                }
                planner.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
            }
            Box(Modifier.weight(1f).fillMaxWidth()) {
                GoogleMap(
                    modifier = Modifier.fillMaxSize(),
                    cameraPositionState = cameraState,
                    properties = MapProperties(isMyLocationEnabled = origin != null),
                    uiSettings = MapUiSettings(myLocationButtonEnabled = false, compassEnabled = true),
                    onMapLongClick = { addWaypoint(CoordinateDto(it.latitude, it.longitude)) },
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
                            points = routePoints(route).map { LatLng(it.latitude, it.longitude) },
                            color = if (index == planner.selectedRouteIndex) MaterialTheme.colorScheme.primary else Color(0xFF8A9590),
                            width = if (index == planner.selectedRouteIndex) 16f else 9f,
                            zIndex = if (index == planner.selectedRouteIndex) 2f else 1f,
                            clickable = true,
                            onClick = { selectRoute(index) },
                        )
                    }
                }
                Button(
                    onClick = refreshOrigin,
                    modifier = Modifier.align(Alignment.TopEnd).padding(12.dp),
                    contentPadding = PaddingValues(12.dp),
                ) { Icon(Icons.Default.MyLocation, contentDescription = "Refresh current location") }
                if (planner.busy) CircularProgressIndicator(Modifier.align(Alignment.Center))
            }
            Surface(shadowElevation = 8.dp) {
                Column(Modifier.fillMaxWidth().padding(16.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
                    if (planner.routes.isNotEmpty()) {
                        Text("Tap a route or long-press the map to add must-pass waypoints.")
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
                    Button(
                        onClick = beginTrip,
                        enabled = planner.routes.isNotEmpty() && !planner.busy,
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

@Composable
private fun ActiveTripScreen(
    trip: ActiveTripEntity,
    callNow: () -> Unit,
    sendManualAlert: () -> Unit,
    authenticateAndStop: () -> Unit,
) {
    val trackingFailed = trip.state == "TrackingFailure"
    val alarm = trip.state !in setOf("ArmedOnRoute", "SuspectedDeviation", "TrackingFailure")
    val background = if (alarm) Color(0xFF3B0707) else MaterialTheme.colorScheme.background
    Column(
        Modifier.fillMaxSize().background(background).padding(24.dp),
        verticalArrangement = Arrangement.spacedBy(18.dp),
    ) {
        Icon(Icons.Default.Security, contentDescription = null, tint = if (alarm) Color(0xFFFF7676) else MaterialTheme.colorScheme.primary, modifier = Modifier.size(52.dp))
        Text(
            when {
                trackingFailed -> "Trip tracking unavailable"
                alarm -> "Safety escalation active"
                else -> "Protection active"
            },
            style = MaterialTheme.typography.headlineLarge,
            fontWeight = FontWeight.Bold,
        )
        Text("Destination: ${trip.destinationLabel}", style = MaterialTheme.typography.titleMedium)
        if (trackingFailed) Text("End this trip and start protection again after restoring precise location access.")
        StatusCard("Current state", trip.state)
        StatusCard(
            "Vehicle speed",
            trip.latestSpeedMetresPerSecond?.let { "${(it * 3.6).roundToInt()} km/h" } ?: "Waiting for reliable speed",
        )
        StatusCard("Emergency number", trip.emergencyNumber)
        Spacer(Modifier.weight(1f))
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            Button(callNow, modifier = Modifier.weight(1f), colors = ButtonDefaults.buttonColors(containerColor = Color(0xFFD22D2D))) {
                Icon(Icons.Default.Call, contentDescription = null)
                Text(" Call now")
            }
            Button(sendManualAlert, modifier = Modifier.weight(1f)) {
                Icon(Icons.Default.Send, contentDescription = null)
                Text(" Alert contacts")
            }
        }
        HoldToConfirmButton(authenticateAndStop)
    }
}

@Composable
private fun StatusCard(label: String, value: String) {
    Card(
        Modifier.fillMaxWidth(),
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surface.copy(alpha = 0.88f)),
    ) {
        Column(Modifier.padding(16.dp)) {
            Text(label, style = MaterialTheme.typography.labelMedium)
            Text(value, style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.SemiBold)
        }
    }
}

@Composable
private fun HoldToConfirmButton(onHeld: () -> Unit) {
    Surface(
        color = MaterialTheme.colorScheme.surfaceVariant,
        shape = RoundedCornerShape(16.dp),
        modifier = Modifier
            .fillMaxWidth()
            .height(58.dp)
            .pointerInput(onHeld) {
                detectTapGestures(
                    onPress = {
                        coroutineScope {
                            val hold = launch {
                                delay(3_000)
                                onHeld()
                            }
                            tryAwaitRelease()
                            hold.cancel()
                        }
                    },
                )
            },
    ) {
        Box(contentAlignment = Alignment.Center) {
            Text("Hold 3 seconds to end · then authenticate", fontWeight = FontWeight.SemiBold)
        }
    }
}
