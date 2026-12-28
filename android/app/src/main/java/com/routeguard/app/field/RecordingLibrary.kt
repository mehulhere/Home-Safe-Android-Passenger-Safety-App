package com.routeguard.app.field

import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.unit.dp
import androidx.compose.ui.window.Dialog
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import java.text.DateFormat
import java.util.Date

@Composable
internal fun ProtectedRecordingSettings() {
    var open by remember { mutableStateOf(false) }
    val context = LocalContext.current
    var optedIn by remember { mutableStateOf(TripRecording.optedIn(context, false)) }
    TextButton({ open = true }) {
        Text(if (optedIn) "Trip recording on · Manage" else "Optional trip recording")
    }
    if (open) {
        fun close() {
            optedIn = TripRecording.optedIn(context, false)
            open = false
        }
        Dialog(onDismissRequest = ::close) {
            Surface(shape = MaterialTheme.shapes.extraLarge) {
                Column(Modifier.padding(20.dp)) {
                    Text("Protected trip recordings", style = MaterialTheme.typography.titleLarge)
                    Column(Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState())) {
                        RecordingLibrary(silent = false)
                    }
                    TextButton(::close) { Text("Done") }
                }
            }
        }
    }
}

@Composable
internal fun RecordingLibrary(
    silent: Boolean,
    start: (@Composable (String?) -> Unit)? = null,
) {
    val context = LocalContext.current
    val archive = remember { TripRecording.archive(context, silent) }
    val scope = rememberCoroutineScope()
    var enabled by remember { mutableStateOf(TripRecording.optedIn(context, silent)) }
    var shadow by remember { mutableStateOf(TripRecording.shadowOptedIn(context, silent)) }
    var entries by remember { mutableStateOf(emptyList<RecordingInfo>()) }
    var selected by remember { mutableStateOf<String?>(null) }
    var reference by remember { mutableStateOf<String?>(null) }
    var busy by remember { mutableStateOf(true) }
    var message by remember { mutableStateOf<String?>(null) }
    var prompt by remember { mutableStateOf<String?>(null) }

    fun update(done: String? = null, action: FieldArchive.() -> Unit = {}) {
        busy = true
        scope.launch {
            try {
                var unreadable = 0
                entries = withContext(NonCancellable + TripRecording.io) {
                    check(!TripRecording.active)
                    archive.action()
                    archive.list { unreadable++ }
                }
                message = if (unreadable == 0) done else listOfNotNull(
                    done, "Some recordings have unreadable details and were skipped.",
                ).joinToString(" ")
            } catch (_: Exception) {
                message = "Couldn’t complete this action. Check storage and try again."
            } finally { busy = false }
        }
    }
    LaunchedEffect(Unit) { update { recover() } }
    val create = rememberLauncherForActivityResult(ActivityResultContracts.CreateDocument("application/zip")) { uri ->
        if (uri != null) update("Export saved. Keep the ZIP private.") {
            requireNotNull(context.contentResolver.openOutputStream(uri, "wt")).use { export(it) }
        }
    }
    val references = entries.filter { it.referenceId == null && !it.protectedTrip && !it.interrupted && (it.report?.accepted ?: 0) >= 2 }
    val current = entries.firstOrNull { it.id == selected } ?: entries.firstOrNull()
    var comparison by remember(current?.id) { mutableStateOf<FieldReport?>(null) }
    val date = remember { DateFormat.getDateTimeInstance(DateFormat.SHORT, DateFormat.MEDIUM) }
    fun name(entry: RecordingInfo): String {
        val type = when {
            entry.protectedTrip -> "Protected"
            entry.referenceId == null -> "Reference"
            else -> "Repeat"
        }
        return "$type · ${date.format(Date(entry.startedAtEpochMs))}"
    }
    Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(10.dp)) {
        Text(if (silent) "No route, contacts or connection needed. Save a drive as a reference to compare later trips."
            else "Save every protected trip automatically until you turn recording off. This does not change normal safety sharing.")
        Text("Stores precise routes, times, speed, bearing, accuracy, phone model and detector decisions privately on this phone until deleted. No automatic export.", style = MaterialTheme.typography.bodyMedium)
        Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
            Text(if (enabled) "Recording enabled" else "Allow trip recording", Modifier.weight(1f))
            Switch(enabled, { value ->
                TripRecording.optIn(context, silent, value)
                enabled = value
                if (!value) shadow = false
            }, enabled = !TripRecording.active)
        }
        if (enabled) {
            HorizontalDivider()
            Text(if (!silent) "Shadow mode" else if (shadow) "High fidelity enabled" else "Standard GPS", style = MaterialTheme.typography.titleMedium)
            Text(if (silent) "Both modes request a precise GPS fix every second, even while locked. Actual rate and accuracy vary."
                else "Compare experimental detectors on every trip you record in this mode, even while locked. They can’t trigger or silence alerts.",
                style = MaterialTheme.typography.bodyMedium)
            Text(if (silent) "High fidelity adds available satellite, motion, orientation, magnetic and pressure data, plus detector comparisons on repeats. It can keep the processor awake with the screen off. Uses extra battery and up to 256 MiB more per drive."
                else "Also saves raw satellite and GPS signals, motion, orientation, magnetic field, pressure and test results on this phone until deleted. Uses extra battery and up to 256 MB per trip. Sensor availability varies.",
                style = MaterialTheme.typography.bodyMedium)
            Row(Modifier.fillMaxWidth(), verticalAlignment = androidx.compose.ui.Alignment.CenterVertically) {
                Text(if (silent) "High fidelity" else if (shadow) "Shadow mode enabled" else "Allow shadow mode", Modifier.weight(1f))
                Switch(shadow, { value ->
                    TripRecording.optInShadow(context, silent, value)
                    shadow = TripRecording.shadowOptedIn(context, silent)
                }, enabled = !TripRecording.active)
            }
        }
        TripRecording.error?.let { Text(it, color = MaterialTheme.colorScheme.error) }
        message?.let { Text(it) }
        if (busy) {
            LinearProgressIndicator(Modifier.fillMaxWidth())
        } else {
            if (enabled && silent) {
                if (references.isNotEmpty()) {
                    Picker(references.firstOrNull { it.id == reference }?.let(::name) ?: "New reference",
                        listOf("New reference") + references.map(::name)) { index ->
                        reference = references.getOrNull(index - 1)?.id
                    }
                }
                start?.invoke(reference)
            }
            HorizontalDivider()
            Text(if (entries.size == 1) "1 saved trip" else "${entries.size} saved trips", style = MaterialTheme.typography.titleMedium)
            if (current != null) {
                Picker(name(current), entries.map(::name)) { selected = entries[it].id }
                if (current.emulatorHint == true) Text("Emulator drive · Exclude from real-phone training")
                if (current.report == null) Text("Couldn’t recover this recording. Its files are still on this device.")
                if (current.interrupted) Text("Interrupted recording · partial data")
                current.shadow?.let { study ->
                    val mode = if (silent) "High fidelity" else "Shadow mode"
                    Text("$mode · ${study.counts.values.sum()} sensor records · ${study.comparisons} comparisons")
                    if (study.status != "finished") Text(when (study.status) {
                        "opted_out" -> "$mode was turned off during this trip."
                        else -> "Partial sensor recording. Some data may be missing."
                    })
                    if (silent) {
                        val counts = study.counts
                        Text("Gyro ${counts["gyro"] ?: 0} · Acceleration ${counts["accelerometer"] ?: 0} · Raw GNSS ${counts["gnss"] ?: 0}")
                        Text("Sensor gaps ${study.streamGaps.values.sum()} · Satellite velocity pairs ${study.velocityPairs}")
                    }
                    study.parallelReview?.let { result ->
                        Text("Silent 120 s review · " + when (result.verdict) {
                            "would_clear" -> "Would clear this GPS offset"
                            "review" -> "Incomplete follow-up"
                            else -> "Would keep the alarm"
                        })
                    }
                    if (study.dropped > 0) Text("${study.dropped} sensor records skipped")
                    if (study.comparisons > 0) {
                        Text("${study.withYaw} fixes with rotation · ${study.withMargin} ML scores · ${study.velocityPairs} satellite velocity pairs")
                        if (study.passiveComparisons > 0) {
                            Text("Passive GPS · ${study.passiveComparisons} comparisons · ${study.passiveMargins} ML scores")
                        }
                        val candidates = listOf("GPS" to study.gpsAlarmMs, "Rotation" to study.rotationAlarmMs,
                            "Motion ML" to study.motionAlarmMs, "Satellite" to study.satelliteAlarmMs,
                            "Drift review" to study.conservativeAlarmMs)
                            .mapNotNull { (label, ms) -> ms?.let { "$label at ${it / 1000.0} s" } }
                        Text(if (candidates.isEmpty()) "No simulated alarm recorded. Some detectors may lack data."
                            else "Simulated only · " + candidates.joinToString())
                    }
                }
                current.report?.let { report ->
                    Text("${report.accepted} of ${report.samples} fixes accepted · ${report.durationMs / 1000} s · ${report.outages} GPS outages")
                    if (report.mock) Text("Includes mock locations")
                    if (silent) DriveReview(current) { update() }
                    if (current.protectedTrip || current.referenceId != null) {
                        if (current.referenceId != null) {
                            entries.find { it.id == current.referenceId }?.let { Text("Compared with ${name(it)}") }
                        }
                        fun time(ms: Long?) = ms?.let { "${it / 1000.0} s" } ?: "none"
                        Text("GPS-only replay · alarm ${time(report.alarmMs)} · contact rule met ${time(report.contactEligibleMs)}")
                        Text("Original warning / emergency · ${time(report.earlyMs)} / ${time(report.emergencyMs)}")
                        Text("Trial warning / emergency · ${time(report.trialEarlyMs)} / ${time(report.trialEmergencyMs)}")
                        Text("Replay excludes live sensor fusion. Times do not indicate message delivery.", style = MaterialTheme.typography.bodySmall)
                        val labels = listOf("Not labeled", "Followed route", "Planned detour", "Unexpected departure", "GPS error", "Unusable recording")
                        OutlinedButton({
                            update { comparison = replay(current.id) }
                        }, Modifier.fillMaxWidth()) { Text("Replay locally") }
                        comparison?.let {
                            Text("Current GPS replay · alarm ${time(it.alarmMs)} · trial warning ${time(it.trialEarlyMs)} · trial emergency ${time(it.trialEmergencyMs)}")
                        }
                        Text("What actually happened?")
                        Picker(labels[current.label.ordinal], labels) { index ->
                            update { label(current.id, TripLabel.entries[index]) }
                        }
                    } else if (report.accepted < 2) Text("Too few usable points for a reference.")
                }
                OutlinedButton({ prompt = "export" }, Modifier.fillMaxWidth()) { Text("Export recordings") }
                if (entries.none { it.referenceId == current.id }) {
                    TextButton({ prompt = "one" }) { Text("Delete this recording") }
                } else Text("Delete its repeats first to remove this reference.")
            }
            if (entries.isNotEmpty() || message != null) {
                TextButton({ prompt = "all" }) { Text("Delete all recordings", color = MaterialTheme.colorScheme.error) }
            }
        }
    }

    prompt?.let { which ->
        val exporting = which == "export"
        AlertDialog(
            onDismissRequest = { prompt = null },
            title = { Text(when (which) {
                "export" -> "Export all precise routes?"
                "all" -> "Delete all recordings?"
                else -> "Delete this recording?"
            }) },
            text = { Text(if (exporting) "This unencrypted ZIP includes precise locations, timestamps and any saved sensor data and shadow results. Choose a private local folder. Cloud folders may sync it."
                else "This cannot be undone. Exported files are separate.") },
            confirmButton = { TextButton({
                prompt = null
                when (which) {
                    "export" -> create.launch("home-safe-trips.zip")
                    "all" -> { reference = null; update { deleteAll() } }
                    else -> current?.let { entry ->
                        if (entry.id == reference) reference = null
                        update { delete(entry.id) }
                    }
                }
            }) { Text(if (exporting) "Choose folder" else "Delete") } },
            dismissButton = { TextButton({ prompt = null }) { Text("Cancel") } },
        )
    }
}

@Composable
private fun Picker(label: String, options: List<String>, choose: (Int) -> Unit) {
    var open by remember { mutableStateOf(false) }
    Box {
        OutlinedButton({ open = true }, Modifier.fillMaxWidth()) { Text("$label  ▾") }
        DropdownMenu(open, { open = false }) {
            options.forEachIndexed { index, text ->
                DropdownMenuItem(text = { Text(text) }, onClick = { open = false; choose(index) })
            }
        }
    }
}

@Composable
internal fun StopShadowMode(silent: Boolean, onDark: Boolean = false) {
    val context = LocalContext.current
    if (TripRecording.shadowActive || TripRecording.shadowIssue &&
        TripRecording.shadowOptedIn(context, silent)
    ) {
        TextButton(onClick = { TripRecording.optInShadow(context, silent, false) },
            colors = ButtonDefaults.textButtonColors(
                contentColor = if (onDark) androidx.compose.ui.graphics.Color.White else MaterialTheme.colorScheme.primary,
            )) {
            Text(when {
                silent && TripRecording.shadowActive -> "Switch to standard GPS"
                silent -> "Turn off high fidelity"
                TripRecording.shadowActive -> "Stop shadow mode"
                else -> "Shadow paused · Turn off"
            })
        }
    }
}
