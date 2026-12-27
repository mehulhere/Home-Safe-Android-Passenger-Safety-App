package com.routeguard.app.ui

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.background
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.BoxScope
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.MyLocation
import androidx.compose.material3.FilledIconButton
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButtonDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.SideEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.CornerRadius
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.StrokeJoin
import androidx.compose.ui.graphics.drawscope.DrawScope
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.drawscope.rotate
import androidx.compose.ui.layout.onSizeChanged
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.dp
import com.google.android.gms.common.ConnectionResult
import com.google.android.gms.common.GoogleApiAvailability
import com.google.android.gms.maps.CameraUpdateFactory
import com.google.android.gms.maps.model.CameraPosition
import com.google.android.gms.maps.model.Dash
import com.google.android.gms.maps.model.Gap
import com.google.android.gms.maps.model.JointType
import com.google.android.gms.maps.model.LatLng
import com.google.android.gms.maps.model.LatLngBounds
import com.google.android.gms.maps.model.MapStyleOptions
import com.google.android.gms.maps.model.RoundCap
import com.google.maps.android.compose.GoogleMap
import com.google.maps.android.compose.MapProperties
import com.google.maps.android.compose.MapUiSettings
import com.google.maps.android.compose.MarkerComposable
import com.google.maps.android.compose.Polyline
import com.google.maps.android.compose.rememberCameraPositionState
import com.google.maps.android.compose.rememberUpdatedMarkerState
import com.routeguard.app.BuildConfig
import com.routeguard.app.R
import com.routeguard.app.core.GeoPoint
import com.routeguard.app.core.RouteGeometry
import com.routeguard.app.data.ActiveTripEntity
import kotlinx.coroutines.delay
import kotlin.math.cos

internal val RouteBlue = Color(0xFF1E54D8)
internal val MapPaper = Color(0xFFE9EDF4)
private val DetourRed = Color(0xFFBF3041)
private val DetourAmber = Color(0xFFA45B06)

/** Loading and a working map are different states. Ignore late callbacks after a timeout. */
internal class StreetMapState(private val configured: Boolean) {
    var loading by mutableStateOf(configured)
        private set
    var ready by mutableStateOf(false)
        private set
    val showMap get() = loading || ready
    val canRetry get() = configured && !showMap

    fun loaded() {
        if (!loading) return
        ready = true
        loading = false
    }

    fun timedOut() { loading = false }
    fun retry() { if (canRetry) loading = true }
}

@Composable
internal fun rememberStreetMapState(): StreetMapState {
    val context = LocalContext.current
    val state = remember(context) {
        StreetMapState(BuildConfig.MAPS_CONFIGURED &&
            GoogleApiAvailability.getInstance().isGooglePlayServicesAvailable(context) == ConnectionResult.SUCCESS)
    }
    LaunchedEffect(state, state.loading) {
        if (state.loading) {
            delay(12_000)
            state.timedOut()
        }
    }
    return state
}

@Composable
internal fun OsmAttribution(modifier: Modifier) {
    val uriHandler = androidx.compose.ui.platform.LocalUriHandler.current
    TextButton(
        onClick = { uriHandler.openUri("https://www.openstreetmap.org/copyright") },
        modifier = modifier.background(MaterialTheme.colorScheme.surface),
    ) {
        Text("© OpenStreetMap contributors", style = MaterialTheme.typography.labelSmall)
    }
}

@Composable
internal fun MapStatusBadge(state: StreetMapState, modifier: Modifier) {
    val badge = modifier.padding(12.dp).background(SignalInk, CircleShape)
    if (state.canRetry) {
        TextButton(onClick = state::retry, modifier = badge) { Text("Retry map", color = Color.White) }
    } else {
        Text(if (state.loading) "Loading map" else "Route only",
            badge.padding(horizontal = 13.dp, vertical = 8.dp),
            color = Color.White, style = MaterialTheme.typography.labelMedium)
    }
}

@Composable
internal fun rememberTripMapStyle(): MapStyleOptions {
    val context = LocalContext.current
    return remember(context) { MapStyleOptions.loadRawResourceStyle(context, R.raw.home_safe_map) }
}

@Composable
internal fun BoxScope.TripRoute(trip: ActiveTripEntity, alarm: Boolean) {
    val route = remember(trip.encodedPolyline) {
        try {
            RouteGeometry.decodePolyline(trip.encodedPolyline)
        } catch (_: IllegalArgumentException) {
            emptyList()
        }
    }
    if (route.size < 2) {
        Text("Route preview unavailable", Modifier.align(Alignment.Center), color = SignalInk)
        return
    }
    val streets = rememberStreetMapState()
    val checking = trip.state == "SuspectedDeviation"
    val marker = when {
        alarm -> DetourRed
        checking -> DetourAmber
        else -> RouteBlue
    }
    var previous by remember(trip.id) { mutableStateOf(TripMapTrace()) }
    val trace = previous.advance(trip.mapPosition(), alarm || checking)
    SideEffect { previous = trace }
    if (streets.showMap) {
        GoogleTripMap(route, trace, marker, trip.destinationLabel, streets)
    }
    if (!streets.ready) {
        SavedRoute(route, trace, marker)
        if (BuildConfig.LOCAL_ALERTS_ONLY) OsmAttribution(Modifier.align(Alignment.BottomStart))
        val separate = trace.deviation.size > 1 && LocalDensity.current.fontScale > 1.25f
        MapStatusBadge(streets, Modifier.align(if (separate) Alignment.BottomEnd else Alignment.TopEnd))
    }
    if (trace.deviation.size > 1) {
        RouteLegend(marker, Modifier.align(Alignment.TopStart).padding(12.dp))
    }
}

@Composable
private fun RouteLegend(marker: Color, modifier: Modifier) {
    Surface(modifier = modifier, color = Color.White, shadowElevation = 3.dp, shape = RoundedCornerShape(12.dp)) {
        Column(Modifier.padding(horizontal = 13.dp, vertical = 10.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            RouteKey("Planned route", RouteBlue, true)
            RouteKey("Path taken", marker, false)
        }
    }
}

@Composable
private fun RouteKey(label: String, color: Color, dashed: Boolean) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(9.dp)) {
        Canvas(Modifier.size(22.dp, 8.dp)) {
            drawLine(color, Offset(0f, center.y), Offset(size.width, center.y), 3.dp.toPx(), StrokeCap.Round,
                pathEffect = if (dashed) PathEffect.dashPathEffect(floatArrayOf(5.dp.toPx(), 5.dp.toPx())) else null)
        }
        SignalText(label, 12, SignalInk, FontWeight.SemiBold)
    }
}

private fun GeoPoint.latLng() = LatLng(latitude, longitude)

@Composable
private fun BoxScope.GoogleTripMap(
    route: List<GeoPoint>,
    trace: TripMapTrace,
    marker: Color,
    destination: String,
    streets: StreetMapState,
) {
    val path = remember(route) { route.map { it.latLng() } }
    val routeBounds = remember(path) { LatLngBounds.builder().apply { path.forEach { include(it) } }.build() }
    val position = trace.position?.latLng()
    val camera = rememberCameraPositionState {
        this.position = CameraPosition.fromLatLngZoom(position ?: path.first(), 15f)
    }
    val density = LocalDensity.current.density
    var size by remember { mutableStateOf(IntSize.Zero) }
    val loaded = streets.ready
    var refit by remember { mutableStateOf(0) }
    // Respect manual panning. Refit on a new fix only if the passenger is
    // outside the viewport, or when an off-route check begins.
    val topInset = if (trace.deviation.size > 1) 66.dp else 16.dp
    val bottomInset = 24.dp
    var fitted by remember(size, routeBounds, topInset, refit) { mutableStateOf(false) }
    LaunchedEffect(size, loaded, routeBounds, position, topInset, refit) {
        val available = minOf(size.width, size.height - ((topInset + bottomInset).value * density).toInt())
        if (!loaded || available < 4) return@LaunchedEffect
        if (fitted) {
            if (position == null ||
                camera.cameraMoveStartedReason == com.google.maps.android.compose.CameraMoveStartedReason.GESTURE
            ) return@LaunchedEffect
            // The visible region also contains the areas behind overlays. Keep
            // the entire position marker inside the unobstructed map.
            val pixel = camera.projection?.toScreenLocation(position)
            val margin = minOf(32f * density, available / 4f)
            if (pixel != null && pixel.x >= margin && pixel.x <= size.width - margin &&
                pixel.y >= topInset.value * density + margin &&
                pixel.y <= size.height - bottomInset.value * density - margin
            ) return@LaunchedEffect
        }
        val bounds = trace.deviation.fold(position?.let { routeBounds.including(it) } ?: routeBounds) { bounds, fix ->
            bounds.including(fix.latLng())
        }
        val padding = minOf((36 * density).toInt(), available / 4)
        camera.move(CameraUpdateFactory.newLatLngBounds(bounds, padding))
        fitted = true
    }
    val style = rememberTripMapStyle()
    GoogleMap(
        modifier = Modifier.fillMaxSize().onSizeChanged { size = it },
        cameraPositionState = camera,
        onMapLoaded = streets::loaded,
        properties = MapProperties(mapStyleOptions = style, isBuildingEnabled = false),
        contentPadding = PaddingValues(top = topInset, bottom = bottomInset),
        uiSettings = MapUiSettings(
            myLocationButtonEnabled = false, zoomControlsEnabled = false, mapToolbarEnabled = false,
            tiltGesturesEnabled = false, rotationGesturesEnabled = false, compassEnabled = false,
        ),
    ) {
        val deviated = trace.deviation.size > 1
        Polyline(points = path, color = Color.White, width = 10f * density, jointType = JointType.ROUND)
        Polyline(
            points = path, color = RouteBlue, width = 5.6f * density, zIndex = 1f,
            pattern = if (deviated) listOf(Dash(7f * density), Gap(9f * density)) else null,
            startCap = RoundCap(), endCap = RoundCap(), jointType = JointType.ROUND,
        )
        if (deviated) {
            val detour = trace.deviation.map { it.latLng() }
            Polyline(points = detour, color = Color.White, width = 10f * density, zIndex = 2f, jointType = JointType.ROUND)
            Polyline(points = detour, color = marker, width = 5.5f * density, zIndex = 3f,
                startCap = RoundCap(), endCap = RoundCap(), jointType = JointType.ROUND)
            MarkerComposable(
                marker, state = rememberUpdatedMarkerState(detour.first()), anchor = Offset(.5f, .5f),
                title = "Start of recorded detour", contentDescription = "Start of recorded detour",
            ) { Canvas(Modifier.size(16.dp)) { drawJunction(center, marker) } }
        }
        MarkerComposable(
            state = rememberUpdatedMarkerState(path.first()), anchor = Offset(0.5f, 0.5f),
            title = "Start", contentDescription = "Start of route",
        ) { Canvas(Modifier.size(20.dp)) { drawOrigin(center) } }
        MarkerComposable(
            state = rememberUpdatedMarkerState(path.last()), anchor = Offset(0.5f, 1f),
            title = destination, contentDescription = "Destination, $destination",
        ) { Canvas(Modifier.size(34.dp)) { drawDestination(Offset(center.x, this.size.height)) } }
        if (position != null) {
            MarkerComposable(
                marker, trace.bearing ?: -1f,
                state = rememberUpdatedMarkerState(position), anchor = Offset(0.5f, 0.5f),
                title = "Last position", contentDescription = "Last position", zIndex = 3f,
            ) { Canvas(Modifier.size(76.dp)) { drawPassenger(center, marker, trace.bearing) } }
        }
    }
    if (loaded) RecenterRoute { refit++ }
}

@Composable
private fun BoxScope.RecenterRoute(onClick: () -> Unit) {
    FilledIconButton(
        onClick = onClick,
        modifier = Modifier.align(Alignment.BottomEnd).padding(16.dp).size(48.dp),
        colors = IconButtonDefaults.filledIconButtonColors(containerColor = Color.White, contentColor = SignalInk),
    ) { Icon(Icons.Default.MyLocation, contentDescription = "Fit route and last position") }
}

private fun DrawScope.drawOrigin(at: Offset) {
    drawCircle(Color.White, 10.dp.toPx(), at)
    drawCircle(RouteBlue, 8.dp.toPx(), at)
    drawCircle(Color.White, 4.dp.toPx(), at)
}

private fun DrawScope.drawJunction(at: Offset, marker: Color) {
    val d = density
    val corner = CornerRadius(3 * d)
    drawRoundRect(Color.White, at - Offset(7 * d, 7 * d), Size(14 * d, 14 * d), corner)
    drawRoundRect(marker, at - Offset(5 * d, 5 * d), Size(10 * d, 10 * d), corner)
    drawRect(Color.White, at - Offset(2 * d, 2 * d), Size(4 * d, 4 * d))
}

private fun DrawScope.drawDestination(at: Offset) {
    val d = density
    val flag = at - Offset(0f, 17 * d)
    drawPath(Path().apply {
        moveTo(at.x, at.y)
        lineTo(at.x - 13 * d, flag.y + 8 * d)
        lineTo(at.x + 13 * d, flag.y + 8 * d)
        close()
    }, SignalInk)
    drawCircle(SignalInk, 16 * d, flag)
    val x = flag.x - 5 * d
    drawLine(Color.White, Offset(x, flag.y - 7 * d), Offset(x, flag.y + 7 * d), 2 * d, StrokeCap.Round)
    drawPath(Path().apply {
        moveTo(x, flag.y - 7 * d)
        lineTo(x + 11 * d, flag.y - 7 * d)
        lineTo(x + 9 * d, flag.y - 3 * d)
        lineTo(x + 11 * d, flag.y + d)
        lineTo(x, flag.y + d)
        close()
    }, Color.White)
}

private fun DrawScope.drawPassenger(at: Offset, color: Color, bearing: Float?) {
    drawCircle(color.copy(alpha = .14f), 37.dp.toPx(), at)
    drawCircle(color.copy(alpha = .42f), 37.dp.toPx(), at, style = Stroke(1.dp.toPx()))
    drawCircle(SignalInk.copy(alpha = .14f), 23.dp.toPx(), at + Offset(0f, 2.dp.toPx()))
    drawCircle(Color.White, 21.5.dp.toPx(), at)
    drawCircle(color, 17.5.dp.toPx(), at)
    if (bearing == null) {
        drawCircle(Color.White, 4.dp.toPx(), at)
        return
    }
    rotate(bearing, pivot = at) {
        val arrow = Path().apply {
            moveTo(at.x, at.y - 10.dp.toPx())
            lineTo(at.x + 8.5.dp.toPx(), at.y + 8.dp.toPx())
            lineTo(at.x, at.y + 4.dp.toPx())
            lineTo(at.x - 8.5.dp.toPx(), at.y + 8.dp.toPx())
            close()
        }
        drawPath(arrow, Color.White)
    }
}

// Never fabricate streets in the fallback. Draw only the stored route and fixes.
@Composable
internal fun SavedRoute(route: List<GeoPoint>, trace: TripMapTrace, marker: Color) {
    val origin = route.first()
    val scaleX = cos(Math.toRadians(origin.latitude))
    fun east(point: GeoPoint) = ((point.longitude - origin.longitude + 540.0) % 360.0 - 180.0) * scaleX
    fun north(point: GeoPoint) = point.latitude - origin.latitude
    val bounds = remember(route) {
        listOf(route.minOf(::east), route.maxOf(::east), route.minOf(::north), route.maxOf(::north))
    }
    Canvas(Modifier.fillMaxSize().background(MapPaper).padding(top = if (trace.deviation.size > 1) 76.dp else 46.dp, bottom = 18.dp)
        .semantics { contentDescription = "Street map unavailable. Showing the saved route." }) {
        val position = trace.position
        val trail = trace.deviation.ifEmpty { listOfNotNull(position) }
        val xMin = minOf(bounds[0], trail.minOfOrNull(::east) ?: bounds[0])
        val xMax = maxOf(bounds[1], trail.maxOfOrNull(::east) ?: bounds[1])
        val yMin = minOf(bounds[2], trail.minOfOrNull(::north) ?: bounds[2])
        val yMax = maxOf(bounds[3], trail.maxOfOrNull(::north) ?: bounds[3])
        val margin = minOf(72.dp.toPx(), size.minDimension * .45f)
        val factor = minOf(
            (size.width - margin) / (xMax - xMin).coerceAtLeast(1e-7),
            (size.height - margin) / (yMax - yMin).coerceAtLeast(1e-7),
        )
        fun point(p: GeoPoint) = Offset(
            center.x + ((east(p) - (xMin + xMax) / 2) * factor).toFloat(),
            center.y - ((north(p) - (yMin + yMax) / 2) * factor).toFloat(),
        )
        val step = 17.dp.toPx()
        for (x in 0..(size.width / step).toInt()) for (y in 0..(size.height / step).toInt()) {
            drawCircle(SignalMuted.copy(alpha = .16f), .85.dp.toPx(), Offset(x * step, y * step))
        }
        drawTripPaths(route, trace, marker, ::point)
    }
}

private fun DrawScope.drawTripPaths(
    route: List<GeoPoint>, trace: TripMapTrace, marker: Color, point: (GeoPoint) -> Offset,
) {
    fun path(points: List<GeoPoint>) = Path().apply {
        points.forEachIndexed { index, p ->
            val at = point(p)
            if (index == 0) moveTo(at.x, at.y) else lineTo(at.x, at.y)
        }
    }
    val planned = path(route)
    val deviated = trace.deviation.size > 1
    val casing = Stroke(10.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round)
    drawPath(planned, Color.White, style = casing)
    drawPath(planned, RouteBlue, style = Stroke(5.6.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round,
        pathEffect = if (deviated) PathEffect.dashPathEffect(floatArrayOf(7.dp.toPx(), 9.dp.toPx())) else null))
    drawOrigin(point(route.first()))
    drawDestination(point(route.last()))
    if (deviated) {
        val detour = path(trace.deviation)
        drawPath(detour, Color.White, style = casing)
        drawPath(detour, marker, style = Stroke(5.5.dp.toPx(), cap = StrokeCap.Round, join = StrokeJoin.Round))
        drawJunction(point(trace.deviation.first()), marker)
    }
    trace.position?.let { drawPassenger(point(it), marker, trace.bearing) }
}
