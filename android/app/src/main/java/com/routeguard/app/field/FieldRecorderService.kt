package com.routeguard.app.field

import android.Manifest
import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.app.Service
import android.content.Intent
import android.content.pm.PackageManager
import android.content.pm.ServiceInfo
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.app.NotificationCompat
import androidx.core.app.ServiceCompat
import com.google.android.gms.location.LocationRequest
import com.google.android.gms.location.LocationServices
import com.google.android.gms.location.Priority
import com.routeguard.app.R
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext

/** Runs only after a visible user action, in the private drive recorder process. Never dispatches detector effects. */
class FieldRecorderService : Service() {
    private val client by lazy { LocationServices.getFusedLocationProviderClient(this) }
    private val handler = Handler(Looper.getMainLooper())
    private val scope = CoroutineScope(Dispatchers.Main.immediate)

    override fun onBind(intent: Intent?) = null

    override fun onStartCommand(intent: Intent?, flags: Int, startId: Int): Int {
        if (saving) return START_NOT_STICKY
        if (intent?.action == Stop) {
            if (capture == null) stopSelf() else finish()
            return START_NOT_STICKY
        }
        if (capture != null) return START_NOT_STICKY
        val notifications = getSystemService(NotificationManager::class.java)
        val channel = NotificationChannel(ChannelId, "Drive recording", NotificationManager.IMPORTANCE_LOW)
        notifications.createNotificationChannel(channel)
        if (!TripRecording.optedIn(this, true) || !notifications.areNotificationsEnabled() ||
            notifications.getNotificationChannel(channel.id).importance == NotificationManager.IMPORTANCE_NONE ||
            checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) != PackageManager.PERMISSION_GRANTED
        ) {
            finish("Check recording consent, precise location and notification permissions.")
            return START_NOT_STICKY
        }
        val open = PendingIntent.getActivity(this, 0, Intent(this, FieldTestActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP), PendingIntent.FLAG_IMMUTABLE)
        val stop = PendingIntent.getService(this, 1, Intent(this, FieldRecorderService::class.java).setAction(Stop), PendingIntent.FLAG_IMMUTABLE)
        val notification = NotificationCompat.Builder(this, channel.id).setSmallIcon(R.drawable.ic_home_mark)
            .setContentTitle("Drive recorder · no protection").setContentText("Saving precise location on this phone.")
            .setForegroundServiceBehavior(NotificationCompat.FOREGROUND_SERVICE_IMMEDIATE)
            .setOngoing(true).setSilent(true).setContentIntent(open)
            .addAction(android.R.drawable.ic_media_pause, "Stop and save", stop).build()
        try {
            ServiceCompat.startForeground(this, 8125, notification,
                if (Build.VERSION.SDK_INT >= 29) ServiceInfo.FOREGROUND_SERVICE_TYPE_LOCATION else 0)
            val ref = intent?.getStringExtra(Reference)
            val session = FieldCapture(SystemClock.elapsedRealtimeNanos(), TripRecording::samples)
            isReference = ref == null
            message = null
            capture = session
            TripRecording.start(this, session.startNs, referenceId = ref)
            check(TripRecording.active)
            val request = LocationRequest.Builder(Priority.PRIORITY_HIGH_ACCURACY, 1_000L)
                .setMinUpdateIntervalMillis(750L).setMaxUpdateDelayMillis(0)
                .setDurationMillis(LimitMs).setMaxUpdateAgeMillis(0).setWaitForAccurateLocation(false).build()
            client.requestLocationUpdates(request, session, mainLooper)
                .addOnFailureListener { if (capture === session) finish("GPS subscription failed.") }
            checkRecording(session)
        } catch (_: RuntimeException) {
            finish("Recording could not start. Check location and Google Play services.")
        }
        return START_NOT_STICKY
    }

    private fun checkRecording(session: FieldCapture) {
        if (capture !== session || saving) return
        val elapsed = (SystemClock.elapsedRealtimeNanos() - session.startNs) / 1_000_000
        when {
            TripRecording.error != null -> finish("Drive stopped because recording failed.")
            elapsed >= LimitMs -> finish("Recording stopped at the eight-hour limit.")
            else -> handler.postDelayed({ checkRecording(session) }, minOf(5_000L, LimitMs - elapsed))
        }
    }

    private fun finish(note: String? = null) {
        if (saving) return
        val session = capture
        message = note
        if (session == null) {
            stopSelf()
            return
        }
        saving = true
        release(session, interrupted = TripRecording.error != null)
        // Keep the foreground service alive until the serial writer has sealed the archive.
        scope.launch {
            withContext(TripRecording.io) { Unit }
            if (TripRecording.error == null) {
                val result = if (session.count == 0) "No GPS fixes to save." else "Saved ${session.count} GPS fixes."
                message = listOfNotNull(note, result).joinToString(" ")
            }
            capture = null
            saving = false
            stopForeground(STOP_FOREGROUND_REMOVE)
            stopSelf()
        }
    }

    private fun release(session: FieldCapture, interrupted: Boolean) {
        handler.removeCallbacksAndMessages(null)
        session.finish()
        runCatching { client.removeLocationUpdates(session) }
        TripRecording.finish(interrupted)
    }

    override fun onDestroy() {
        scope.cancel()
        if (!saving) capture?.let { release(it, interrupted = true) }
        capture = null
        saving = false
        super.onDestroy()
    }

    companion object {
        internal const val ChannelId = "field-test"
        internal const val LimitMs = 8 * 60 * 60_000L
        internal var saving by mutableStateOf(false)
            private set
        const val Stop = "com.routeguard.app.field.STOP"
        const val Reference = "reference"
        internal var capture by mutableStateOf<FieldCapture?>(null)
            private set
        internal var isReference = true
            private set
        internal var message by mutableStateOf<String?>(null)
    }
}
