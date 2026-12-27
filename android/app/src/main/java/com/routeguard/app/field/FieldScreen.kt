package com.routeguard.app.field

import android.os.SystemClock
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.delay
import java.util.Locale
import kotlin.math.ceil

@Composable
internal fun FieldScreen(allowed: Boolean, chooseMode: () -> Unit, grant: () -> Unit, settings: () -> Unit, start: (String?) -> Unit, stop: () -> Unit) {
    val capture = FieldRecorderService.capture
    Surface(Modifier.fillMaxSize()) {
        Column(
            Modifier.safeDrawingPadding().verticalScroll(rememberScrollState()).padding(20.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
        ) {
            Column(Modifier.widthIn(max = 560.dp).fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text("Drive recorder", Modifier.weight(1f), style = MaterialTheme.typography.headlineMedium,
                        fontWeight = FontWeight.Bold)
                    if (capture == null && !FieldRecorderService.saving) TextButton(chooseMode) { Text("Change mode") }
                }
                Text("Recording only · No protection", color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.titleMedium, fontWeight = FontWeight.Bold)
                Text("This recorder won’t sound alarms, contact anyone, use the camera or upload your drive. Only passengers should use the phone in motion.")
                FieldRecorderService.message?.let { Text(it) }
                if (FieldRecorderService.saving) {
                    Text("Saving drive…")
                    LinearProgressIndicator(Modifier.fillMaxWidth())
                } else if (capture != null) {
                    TripRecording.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
                    Recording(capture, FieldRecorderService.isReference, stop)
                } else {
                    RecordingLibrary(silent = true) { ref ->
                        if (!allowed) {
                            Text("Enable precise location and drive notifications to record. If Android no longer prompts, open app settings.")
                            Button(grant, Modifier.fillMaxWidth()) { Text("Allow location and notifications") }
                            TextButton(settings) { Text("Open app settings") }
                        } else {
                            if (ref != null) Text("Start near the same point and travel in the same direction. Either drive can contain GPS errors.")
                            Button({ start(ref) }, Modifier.fillMaxWidth()) {
                                Text(if (ref == null) "Start drive" else "Start repeat")
                            }
                        }
                    }
                }
            }
        }
    }
}

@Composable
private fun Recording(capture: FieldCapture, reference: Boolean, stop: () -> Unit) {
    val elapsed by produceState(0L, capture) {
        while (true) {
            value = (SystemClock.elapsedRealtimeNanos() - capture.startNs) / 1_000_000
            delay(1_000)
        }
    }
    val latest = capture.latest
    val seconds = elapsed / 1_000
    val clock = String.format(Locale.ROOT, "%02d:%02d:%02d", seconds / 3600, seconds / 60 % 60, seconds % 60)
    val mode = when {
        TripRecording.shadowIssue -> "Standard GPS · Extra sensors interrupted"
        TripRecording.shadowActive -> "High fidelity requested"
        else -> "Standard GPS"
    }
    Text(if (reference) "Recording drive" else "Recording repeat", style = MaterialTheme.typography.titleLarge)
    Text(mode)
    Text("$clock  ·  ${capture.count} fixes", style = MaterialTheme.typography.headlineSmall)
    val age = latest?.let { (elapsed - it.measuredMs).coerceAtLeast(0) / 1_000 }
    Text(if (latest == null) "Waiting for a new GPS fix…"
        else "Last fix $age s ago  ·  ±${ceil(latest.accuracyMetres).toInt()} m")
    if ((age ?: seconds) >= 10) Text("GPS gap · Check that location is on and the phone has a clear view of the sky.",
        color = MaterialTheme.colorScheme.error)
    Button(stop, Modifier.fillMaxWidth()) { Text("Stop and save") }
    StopShadowMode(silent = true)
    Text("Recording can continue while locked. Stop here or from the notification. Automatic stop after eight hours.",
        style = MaterialTheme.typography.bodyMedium)
    DriveAnnotationControls()
}
