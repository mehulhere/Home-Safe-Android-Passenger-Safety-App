package com.routeguard.app.ui

import android.os.SystemClock
import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.background
import androidx.compose.foundation.focusable
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.outlined.GppGood
import androidx.compose.material.icons.outlined.LocationOff
import androidx.compose.material.icons.outlined.PeopleAlt
import androidx.compose.material.icons.outlined.Schedule
import androidx.compose.material.icons.rounded.Call
import androidx.compose.material.icons.rounded.GpsFixed
import androidx.compose.material.icons.rounded.GpsOff
import androidx.compose.material.icons.rounded.LocationSearching
import androidx.compose.material.icons.rounded.Lock
import androidx.compose.material.icons.rounded.NorthEast
import androidx.compose.material.icons.rounded.Warning
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.drawBehind
import androidx.compose.ui.draw.drawWithCache
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Path
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.graphics.vector.ImageVector
import androidx.compose.ui.input.key.*
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import com.routeguard.app.R
import com.routeguard.app.data.ActiveTripEntity
import com.routeguard.app.data.requiresSosConfirmation
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlin.math.cos
import kotlin.math.sin

@Composable
internal fun ActiveTripScreen(
    trip: ActiveTripEntity,
    callNow: () -> Unit,
    sendManualAlert: (repeatConfirmed: Boolean) -> Unit,
    authenticateAndStop: () -> Unit,
) {
    var confirmRepeat by rememberSaveable(trip.id) { mutableStateOf(false) }
    if (confirmRepeat) {
        AlertDialog(
            onDismissRequest = { confirmRepeat = false },
            title = { Text("Send another SOS?") },
            text = { Text("This will send another alert to your emergency contacts.") },
            confirmButton = {
                TextButton(onClick = {
                    confirmRepeat = false
                    sendManualAlert(true)
                }) { Text("Send SOS") }
            },
            dismissButton = { TextButton(onClick = { confirmRepeat = false }) { Text("Cancel") } },
        )
    }
    val status = remember(trip) { trip.tripStatus() }
    val colors = when {
        status.urgent -> listOf(Color(0xFF90182E), Color(0xFFB6263D))
        status.caution -> listOf(Color(0xFF734007), Color(0xFF995608))
        else -> listOf(Color(0xFF103893), Color(0xFF1554CE))
    }
    val fontScale = LocalDensity.current.fontScale
    val onAlert = { if (trip.requiresSosConfirmation) confirmRepeat = true else sendManualAlert(false) }
    key(trip.id) {
        BoxWithConstraints(Modifier.fillMaxSize().background(colors.first()).safeDrawingPadding()) {
            val landscape = maxWidth > maxHeight && maxWidth >= 540.dp
            val compact = maxWidth < 366.dp || maxHeight < 715.dp
            val scrollPage = maxHeight < 540.dp || fontScale > 1.25f
            val prioritizeControls = maxHeight < 490.dp || (fontScale > 1.5f && maxHeight < 730.dp)
            val header: @Composable () -> Unit = { TripHeader(trip, status, colors, compact) }
            val map: @Composable (Modifier) -> Unit = { modifier ->
                Box(modifier.background(Brush.horizontalGradient(colors))) {
                    Box(Modifier.fillMaxSize().clip(RoundedCornerShape(topStart = 23.dp, topEnd = 23.dp))
                        .background(MapPaper)) {
                        TripRoute(trip, status.incident)
                    }
                }
            }
            val actions: @Composable () -> Unit = {
                TripActions(trip, status, compact, callNow, onAlert, authenticateAndStop)
            }
            if (landscape) {
                Row(Modifier.fillMaxSize().background(Color.White)) {
                    Column(Modifier.weight(1f)) {
                        header()
                        map(Modifier.weight(1f).fillMaxWidth())
                    }
                    Column(Modifier.fillMaxHeight().width((this@BoxWithConstraints.maxWidth * .45f).coerceIn(280.dp, 415.dp))
                        .verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.Center) { actions() }
                }
            } else if (scrollPage) {
                Column(Modifier.fillMaxSize().background(Color.White).verticalScroll(rememberScrollState())) {
                    header()
                    val mapSize = Modifier.fillMaxWidth()
                        .height((this@BoxWithConstraints.maxHeight * .32f).coerceIn(200.dp, 290.dp))
                    if (!prioritizeControls) map(mapSize)
                    actions()
                    if (prioritizeControls) map(mapSize)
                }
            } else {
                Column(Modifier.fillMaxSize()) {
                    header()
                    map(Modifier.weight(1f).fillMaxWidth())
                    actions()
                }
            }
        }
    }
}

@Composable
internal fun SignalText(
    text: String,
    size: Int,
    color: Color,
    weight: FontWeight = FontWeight.Medium,
    tracking: Double = -.2,
    modifier: Modifier = Modifier,
    maxLines: Int = Int.MAX_VALUE,
) {
    Text(
        text, modifier = modifier, fontFamily = SignalFont, fontSize = size.sp, color = color,
        fontWeight = weight, letterSpacing = tracking.sp, lineHeight = (size * 1.2).sp,
        overflow = TextOverflow.Ellipsis, maxLines = maxLines,
    )
}

private fun Modifier.signalContours() = drawWithCache {
    val center = Offset(size.width * .94f, size.height * 1.34f)
    val lines = Path().apply {
        repeat(16) { index ->
            val radius = (52 + index * 11).dp.toPx()
            for (n in 0..88) {
                val angle = Math.PI * 2 * n / 88
                val drift = 1 + .04 * sin(4 * angle + index * .09) + .126 * cos(3 * angle)
                val x = (center.x + 1.14 * radius * cos(angle) * drift).toFloat()
                val y = (center.y + radius * sin(angle) * drift).toFloat()
                if (n == 0) moveTo(x, y) else lineTo(x, y)
            }
        }
    }
    onDrawBehind { drawPath(lines, Color.White.copy(alpha = .072f), style = Stroke(.8.dp.toPx())) }
}

@Composable
private fun FixAge(trip: ActiveTripEntity) {
    val stamp = trip.latestFixAtEpochMillis
    val missing = trip.mapPosition() == null
    val label by produceState(fixLabel(stamp, System.currentTimeMillis(), missing), stamp, missing) {
        do {
            value = fixLabel(stamp, System.currentTimeMillis(), missing)
            if (stamp == null) break
            delay(1_000)
        } while (true)
    }
    Icon(if (missing) Icons.Rounded.GpsOff else Icons.Rounded.GpsFixed, null, Modifier.size(15.dp), Color.White)
    Spacer(Modifier.width(6.dp))
    SignalText(label, 13, Color.White, tracking = -.12)
}

@Composable
private fun TripHeader(trip: ActiveTripEntity, status: TripStatus, colors: List<Color>, compact: Boolean) {
    val largeText = LocalDensity.current.fontScale > 1.25f
    val white = Color.White
    Column(
        Modifier.fillMaxWidth().clip(androidx.compose.ui.graphics.RectangleShape)
            .background(Brush.linearGradient(colors)).signalContours()
            .padding(horizontal = if (compact) 17.dp else 22.dp),
    ) {
        Row(Modifier.fillMaxWidth().heightIn(min = if (compact) 45.dp else 53.dp),
            verticalAlignment = Alignment.CenterVertically) {
            Icon(painterResource(R.drawable.ic_home_mark), null, Modifier.size(23.dp), white)
            if (com.routeguard.app.field.TripRecording.shadowActive || com.routeguard.app.field.TripRecording.shadowIssue) {
                com.routeguard.app.field.StopShadowMode(silent = false, onDark = true)
            } else if (!largeText) {
                Spacer(Modifier.width(7.dp))
                SignalText("Home Safe", 16, white, FontWeight.SemiBold, -.45)
            }
            Spacer(Modifier.weight(1f))
            FixAge(trip)
        }
        HorizontalDivider(thickness = .8.dp, color = white.copy(alpha = .21f))
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (compact) 82.dp else 97.dp).padding(vertical = 6.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Column(Modifier.weight(1f)) {
                val size = when {
                    largeText || status.heading.length > 17 -> if (compact) 21 else 26
                    status.heading.length > 11 -> if (compact) 24 else 30
                    compact -> 31
                    else -> 36
                }
                SignalText(status.heading, size, white, FontWeight.Bold, -1.2,
                    Modifier.semantics {
                        heading()
                        liveRegion = if (status.urgent) LiveRegionMode.Assertive else LiveRegionMode.Polite
                    })
                Spacer(Modifier.height(3.dp))
                SignalText("To " + trip.destinationLabel, if (compact) 15 else 17, white.copy(alpha = .95f),
                    tracking = -.32, maxLines = 2)
            }
            if (status.speedKmh != null && !largeText) {
                Spacer(Modifier.width(7.dp))
                Surface(
                    modifier = Modifier.size(if (compact) 57.dp else 68.dp)
                        .clearAndSetSemantics { contentDescription = status.speedKmh.toString() + " km/h" },
                    shape = CircleShape, color = androidx.compose.ui.graphics.lerp(colors.last(), white, .085f),
                    border = BorderStroke(1.dp, white.copy(alpha = .42f)),
                ) {
                    Column(horizontalAlignment = Alignment.CenterHorizontally, verticalArrangement = Arrangement.Center) {
                        val small = compact || status.speedKmh >= 100
                        SignalText(status.speedKmh.toString(), if (small) 22 else 27, white, FontWeight.SemiBold, -1.1)
                        SignalText("km/h", 12, white)
                    }
                }
            } else if (trip.mapPosition() == null && !largeText) {
                Icon(Icons.Outlined.LocationOff, null, Modifier.size(32.dp), white.copy(alpha = .88f))
            }
        }
    }
}

@Composable
private fun TripActions(
    trip: ActiveTripEntity, status: TripStatus, compact: Boolean,
    call: () -> Unit, alert: () -> Unit, stop: () -> Unit,
) {
    val accent = when {
        status.urgent -> SignalRed
        status.caution -> SignalAmber
        else -> SignalBlue
    }
    val icon = when {
        status.incident || trip.failedAlerts != 0 || trip.unconfirmedAlerts != 0 -> Icons.Rounded.Warning
        trip.queuedAlerts != 0 -> Icons.Outlined.Schedule
        status.caution -> Icons.Rounded.LocationSearching
        else -> Icons.Outlined.GppGood
    }
    Column(Modifier.fillMaxWidth().background(Color.White).padding(horizontal = if (compact) 15.dp else 20.dp)) {
        Row(
            Modifier.fillMaxWidth().heightIn(min = if (compact) 45.dp else 52.dp, max = 128.dp)
                .verticalScroll(key(status.details) { rememberScrollState() }).padding(vertical = 8.dp)
                .semantics(mergeDescendants = true) {
                    liveRegion = if (status.urgent) LiveRegionMode.Assertive else LiveRegionMode.Polite
                },
            verticalAlignment = Alignment.CenterVertically,
        ) {
            Icon(icon, null, Modifier.size(21.dp), accent)
            Spacer(Modifier.width(8.dp))
            Column(verticalArrangement = Arrangement.spacedBy(4.dp)) {
                status.details.forEachIndexed { index, message ->
                    SignalText(
                        message, if (compact) 14 else if (index == 0 && status.incident) 17 else 15,
                        if (status.urgent || status.caution) accent else SignalInk, FontWeight.SemiBold, -.24,
                    )
                }
            }
        }
        TripAction(
            "Call " + trip.emergencyNumber, "Opens your phone’s dialer", Icons.Rounded.Call,
            phone = true, filled = status.urgent, compact = compact, onClick = call,
        )
        if (trip.serverTripId != null) {
            Spacer(Modifier.height(if (compact) 8.dp else 10.dp))
            TripAction(
                if (trip.requiresSosConfirmation) "New SOS…" else "Alert contacts",
                when {
                    trip.requiresSosConfirmation -> "Confirm before sending again"
                    trip.mapPosition() == null -> "Send SOS · Location may be unavailable"
                    else -> "Send an SOS with a location link"
                },
                Icons.Outlined.PeopleAlt, phone = false, filled = !status.urgent, compact = compact, onClick = alert,
            )
        }
        HoldToConfirmButton(stop)
    }
}

@Composable
private fun TripAction(
    title: String, subtitle: String, icon: ImageVector, phone: Boolean, filled: Boolean,
    compact: Boolean, onClick: () -> Unit,
) {
    val accent = if (phone) SignalRed else SignalBlue
    val ink = if (filled) Color.White else accent
    val secondary = if (filled) Color.White else if (phone) Color(0xFF754253) else Color(0xFF314F84)
    val fill = if (filled) accent else if (phone) Color(0xFFFFF7F7) else Color(0xFFEFF4FF)
    val edge = if (phone) Color(0xFFEFD0D6) else Color(0xFFD6E2FA)
    Button(
        onClick = onClick,
        modifier = Modifier.fillMaxWidth().heightIn(min = if (compact) 56.dp else 62.dp),
        shape = RoundedCornerShape(if (compact) 13.dp else 16.dp),
        colors = ButtonDefaults.buttonColors(containerColor = fill, contentColor = ink),
        border = if (filled) null else BorderStroke(1.dp, edge),
        contentPadding = PaddingValues(horizontal = if (compact) 14.dp else 19.dp, vertical = 7.dp),
    ) {
        Icon(icon, null, Modifier.size(24.dp))
        Spacer(Modifier.width(if (compact) 12.dp else 15.dp))
        Column(Modifier.weight(1f)) {
            SignalText(title, if (compact) 16 else 17, ink, FontWeight.SemiBold, -.36)
            Spacer(Modifier.height(1.dp))
            SignalText(subtitle, if (compact) 12 else 13, secondary, tracking = -.1)
        }
        if (phone) Icon(Icons.Rounded.NorthEast, null, Modifier.size(19.dp))
    }
}

@Composable
internal fun HoldToConfirmButton(onHeld: () -> Unit) {
    var progress by remember { mutableFloatStateOf(0f) }
    val scope = rememberCoroutineScope()
    var hold by remember { mutableStateOf<Job?>(null) }
    var heldKey by remember { mutableStateOf<Key?>(null) }
    var confirmAccessibleHold by remember { mutableStateOf(false) }
    val complete by rememberUpdatedState(onHeld)
    fun startHold(key: Key? = null) {
        if (hold != null) return
        heldKey = key
        // Measure from the input event, independently of recomposition or animation scale.
        val startedAt = SystemClock.uptimeMillis()
        hold = scope.launch(Dispatchers.Main.immediate) {
            while (true) {
                val elapsed = SystemClock.uptimeMillis() - startedAt
                progress = (elapsed / 3_000f).coerceIn(0f, 1f)
                if (elapsed >= 3_000L) break
                delay(minOf(16L, 3_000L - elapsed))
            }
            complete()
        }
    }
    fun release() {
        hold?.cancel()
        hold = null
        heldKey = null
        progress = 0f
    }
    if (confirmAccessibleHold) {
        // An accessibility long-click has no press/release stream. Require an
        // explicit confirmation after the same delay, then device authentication.
        var ready by remember { mutableStateOf(false) }
        LaunchedEffect(Unit) { delay(3_000); ready = true }
        AlertDialog(
            onDismissRequest = { confirmAccessibleHold = false },
            title = { Text("End this trip?") },
            text = { Text("Monitoring continues until you confirm with biometrics or your screen lock.") },
            confirmButton = {
                TextButton(enabled = ready, onClick = {
                    confirmAccessibleHold = false
                    complete()
                }) { Text(if (ready) "Authenticate" else "Please wait…") }
            },
            dismissButton = { TextButton(onClick = { confirmAccessibleHold = false }) { Text("Cancel") } },
        )
    }
    Box(
        modifier = Modifier.fillMaxWidth().heightIn(min = 54.dp)
            .clip(RoundedCornerShape(16.dp))
            .drawBehind {
                drawRect(SignalBlue.copy(alpha = .16f), size = size.copy(width = size.width * progress))
            }
            .onFocusChanged { if (!it.isFocused && heldKey != null) release() }
            .onKeyEvent { event ->
                when (event.key) {
                    Key.Enter, Key.NumPadEnter, Key.Spacebar, Key.DirectionCenter -> {
                        if (event.type == KeyEventType.KeyDown && event.nativeKeyEvent.repeatCount == 0) startHold(event.key)
                        if (event.type == KeyEventType.KeyUp && heldKey == event.key) release()
                        true
                    }
                    else -> false
                }
            }
            .focusable()
            .clearAndSetSemantics {
                role = Role.Button
                contentDescription = "Hold for 3 seconds, then authenticate to end the trip"
                onLongClick(label = "Request trip end") {
                    if (hold == null) confirmAccessibleHold = true
                    true
                }
            }
            .pointerInput(Unit) {
                detectTapGestures(onPress = {
                    if (hold == null) {
                        startHold()
                        try {
                            tryAwaitRelease()
                        } finally {
                            release()
                        }
                    }
                })
            },
        contentAlignment = Alignment.Center,
    ) {
        Row(
            Modifier.padding(vertical = 8.dp), verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(7.dp),
        ) {
            val tint = SignalMuted
            Icon(Icons.Rounded.Lock, contentDescription = null, tint = tint, modifier = Modifier.size(16.dp))
            Text(
                if (hold != null) "Keep holding to authenticate" else "Hold 3s to end trip",
                color = tint, fontFamily = SignalFont, fontWeight = FontWeight.Medium, fontSize = 14.sp, textAlign = TextAlign.Center,
            )
        }
    }
}
