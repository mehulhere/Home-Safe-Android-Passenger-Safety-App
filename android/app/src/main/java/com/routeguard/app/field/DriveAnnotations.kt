package com.routeguard.app.field

import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.serialization.Serializable

@Serializable
internal enum class DriveEvent(val title: String) {
    PhoneMoved("Moved phone"), Turn("Vehicle turned"), OffRoute("Left route"),
    Rejoined("Rejoined route"), GpsJump("GPS jumped"), Stopped("Vehicle stopped"),
}

@Serializable
internal data class DriveMarker(val elapsedMs: Long, val event: DriveEvent)

@Serializable
internal enum class Placement(val title: String) {
    Unknown("Unknown"), Hand("In hand"), Mount("Mounted"), Pocket("Pocket or bag"), Mixed("Changed"),
}

@Composable
internal fun DriveAnnotationControls() {
    Text("Mark an event", style = MaterialTheme.typography.titleMedium)
    Text("Passengers only. Tap when it happens to save the time alongside the sensor data.",
        style = MaterialTheme.typography.bodySmall)
    DriveEvent.entries.chunked(2).forEach { pair ->
        Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            pair.forEach { event ->
                OutlinedButton({ TripRecording.mark(event) }, Modifier.weight(1f)) { Text(event.title) }
            }
        }
    }
    TripRecording.lastMarker?.let { Text("Marked “${it.event.title}” at ${it.elapsedMs / 1000} s") }
}

@Composable
internal fun DriveReview(info: RecordingInfo, refresh: () -> Unit) {
    val context = LocalContext.current
    val scope = rememberCoroutineScope()
    var expanded by remember(info.id) { mutableStateOf(false) }
    var failure by remember(info.id) { mutableStateOf(false) }
    fun save(placement: Placement? = null, label: TripLabel? = null) {
        scope.launch {
            failure = !runCatching {
                withContext(TripRecording.io) {
                    TripRecording.archive(context, true).annotate(info.id, placement, label)
                }
            }.isSuccess
            if (!failure) refresh()
        }
    }
    Text("Event markers ${info.markerCount} · GPS gaps over 2.5 s ${info.gpsGaps ?: "unknown"}")
    Box {
        OutlinedButton({ expanded = true }, Modifier.fillMaxWidth()) { Text("Phone placement · ${info.placement.title}  ▾") }
        DropdownMenu(expanded, { expanded = false }) {
            Placement.entries.forEach { place ->
                DropdownMenuItem(text = { Text(place.title) }, onClick = { expanded = false; save(placement = place) })
            }
        }
    }
    if (info.referenceId == null) {
        var menu by remember(info.id) { mutableStateOf(false) }
        val names = listOf("Not labeled", "Followed route", "Planned detour", "Unexpected departure", "GPS error", "Unusable recording")
        Box {
            OutlinedButton({ menu = true }, Modifier.fillMaxWidth()) { Text("Drive · ${names[info.label.ordinal]}  ▾") }
            DropdownMenu(menu, { menu = false }) {
                TripLabel.entries.forEach { label ->
                    DropdownMenuItem(text = { Text(names[label.ordinal]) }, onClick = { menu = false; save(label = label) })
                }
            }
        }
    }
    if (failure) Text("Couldn’t save this label. Try again.", color = MaterialTheme.colorScheme.error)
}
