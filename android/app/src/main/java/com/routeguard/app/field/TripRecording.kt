package com.routeguard.app.field

import android.content.Context
import android.location.Location
import android.os.Build
import android.os.SystemClock
import androidx.core.content.edit
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import com.routeguard.app.core.AutomaticContactPolicy
import com.routeguard.app.core.SafetySnapshot
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.launch
import java.io.File

/** One writer per Android process. Protected and silent trips have separate consent and files. */
internal object TripRecording {
    val io = Dispatchers.IO.limitedParallelism(1)
    private val writer = CoroutineScope(SupervisorJob() + io)
    var active by mutableStateOf(false)
        private set
    var error by mutableStateOf<String?>(null)
        private set
    var shadowActive by mutableStateOf(false)
        private set
    var shadowIssue by mutableStateOf(false)
        private set
    var lastMarker by mutableStateOf<DriveMarker?>(null)
        private set
    private var silentMode = false
    @Volatile private var gate: ShadowGate? = null
    // Owned exclusively by the serial writer.
    private var shadow: ShadowSession? = null
    private var current: String? = null
    @Volatile private var sessionToken = Any()
    private var startedNs = 0L
    private var archive: FieldArchive? = null

    private fun name(silent: Boolean) = if (silent) "gps-field" else "gps-protected"
    fun archive(context: Context, silent: Boolean) = FieldArchive(File(context.noBackupFilesDir, name(silent)))
    fun optedIn(context: Context, silent: Boolean) =
        context.getSharedPreferences(name(silent), Context.MODE_PRIVATE).getBoolean("recordTrips", false)

    fun optIn(context: Context, silent: Boolean, value: Boolean) {
        context.getSharedPreferences(name(silent), Context.MODE_PRIVATE).edit {
            putBoolean("recordTrips", value)
            if (!value) remove("shadowV1")
        }
        if (!value && active && silentMode == silent) finish()
    }

    fun shadowOptedIn(context: Context, silent: Boolean) = optedIn(context, silent) &&
        context.getSharedPreferences(name(silent), Context.MODE_PRIVATE).getBoolean("shadowV1", false)

    fun optInShadow(context: Context, silent: Boolean, value: Boolean) {
        if (value && (!optedIn(context, silent) || active)) return
        context.getSharedPreferences(name(silent), Context.MODE_PRIVATE).edit { putBoolean("shadowV1", value) }
        if (!value && active && silentMode == silent) {
            gate?.stop()
            shadowIssue = false
            shadowActive = false
            enqueue { closeShadow("opted_out") }
        }
    }

    private fun closeShadow(reason: String) {
        val session = shadow ?: return
        shadow = null
        try {
            session.close(reason)
        } catch (_: Exception) {
            if (gate === session.gate) shadowIssue = true
        }
    }

    private fun observe(action: (ShadowSession) -> Unit) {
        val session = shadow ?: return
        try {
            action(session)
        } catch (_: Exception) {
            session.gate.stop()
            if (gate === session.gate) {
                shadowActive = false
                shadowIssue = true
            }
            closeShadow("interrupted")
        }
    }

    // Never block tracking, camera work, or an alert on disk IO, storage failure or replay.
    private fun enqueue(action: () -> Unit) {
        val token = sessionToken
        writer.launch {
            try {
                action()
            } catch (_: Exception) {
                closeShadow("interrupted")
                current = null
                synchronized(this@TripRecording) {
                    if (token === sessionToken) {
                        shadowActive = false
                        error = "Recording interrupted. Check storage and review saved trips."
                    }
                }
            }
        }
    }

    fun start(context: Context, startNs: Long, plan: String? = null, referenceId: String? = null) {
        val silent = plan == null
        if (active || !optedIn(context, silent)) return
        val storage = archive(context, silent)
        val epoch = System.currentTimeMillis()
        val app = context.applicationContext
        val permission = if (shadowOptedIn(context, silent)) ShadowGate(startNs) else null
        synchronized(this) { sessionToken = Any() }
        lastMarker = null
        silentMode = silent
        gate = permission
        shadowIssue = false
        shadowActive = permission != null
        active = true
        error = null
        startedNs = startNs
        enqueue {
            archive = storage
            storage.recover()
            val model = "${Build.MANUFACTURER} ${Build.MODEL}"
            // Emulator geo commands can arrive as ordinary GPS with Location.isMock == false.
            val virtual = Build.HARDWARE in setOf("ranchu", "goldfish") ||
                Build.PRODUCT.startsWith("sdk_gphone") || Build.FINGERPRINT.startsWith("generic/")
            current = if (plan != null) storage.beginProtected(epoch, model, Build.VERSION.SDK_INT, plan, virtual)
                else storage.begin(referenceId, epoch, model, Build.VERSION.SDK_INT, emulatorHint = virtual)
            if (permission != null) {
                val id = checkNotNull(current)
                // Neither model nor sensor failures may interrupt ordinary GPS recording.
                try {
                    shadow = ShadowSession(storage, id, permission, silent) {
                        enqueue { observe { if (it.gate === permission) it.drain() } }
                    }
                    observe { it.start(app) }
                } catch (_: Exception) {
                    permission.stop()
                    if (gate === permission) {
                        shadowActive = false
                        shadowIssue = true
                    }
                    closeShadow("interrupted")
                }
            }
        }
    }

    fun mark(event: DriveEvent) {
        if (!active || !silentMode || error != null) return
        val marker = DriveMarker((SystemClock.elapsedRealtimeNanos() - startedNs) / 1_000_000, event)
        enqueue {
            val id = current ?: return@enqueue
            archive?.mark(id, marker)
            lastMarker = marker
        }
    }

    fun samples(batch: List<FieldReading>) {
        if (!active || batch.isEmpty()) return
        enqueue {
            current?.let { archive?.append(it, batch) }
            observe { session -> batch.forEach { session.fix(it, null) } }
        }
    }

    fun protectedFix(location: Location, receivedNs: Long, result: SafetySnapshot, accepted: Boolean, policy: AutomaticContactPolicy) {
        if (!active) return
        val reading = location.fieldReading(startedNs, receivedNs) ?: return
        val decision = result.decision(reading.receivedMs, accepted, policy)
        enqueue {
            current?.let {
                archive?.append(it, listOf(reading))
                archive?.live(it, decision)
                observe { session -> session.fix(reading, decision) }
            }
        }
    }

    fun tick(snapshot: SafetySnapshot, now: Long, policy: AutomaticContactPolicy) {
        if (!active || snapshot.effects.isEmpty()) return
        val event = snapshot.decision(now - startedNs / 1_000_000, null, policy)
        enqueue { current?.let { archive?.live(it, event) } }
    }

    fun finish(interrupted: Boolean = false) {
        if (!active) return
        gate?.stop()
        shadowActive = false
        active = false
        val duration = (SystemClock.elapsedRealtimeNanos() - startedNs) / 1_000_000
        enqueue {
            closeShadow(if (interrupted) "interrupted" else "finished")
            val id = current
            current = null
            if (id != null) archive?.finish(id, duration, interrupted)
            archive = null
        }
    }
}
