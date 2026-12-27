package com.routeguard.app.field

import android.Manifest
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.location.LocationManager
import android.net.Uri
import android.os.Build
import android.os.Bundle
import android.os.SystemClock
import android.provider.Settings
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.compose.BackHandler
import com.routeguard.app.MainActivity
import androidx.activity.enableEdgeToEdge
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.core.location.LocationManagerCompat
import com.google.android.gms.location.LocationCallback
import com.google.android.gms.location.LocationResult
import com.routeguard.app.ui.RouteGuardTheme

class FieldTestActivity : ComponentActivity() {
    private var allowed by mutableStateOf(false)
    private val permission = registerForActivityResult(ActivityResultContracts.RequestMultiplePermissions()) {
        allowed = canRecord()
    }

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        setContent {
            RouteGuardTheme {
                val recording = FieldRecorderService.capture != null || FieldRecorderService.saving
                BackHandler {
                    if (recording) moveTaskToBack(true) else chooseMode()
                }
                FieldScreen(allowed, chooseMode = ::chooseMode, grant = {
                    permission.launch(buildList {
                        add(Manifest.permission.ACCESS_FINE_LOCATION)
                        add(Manifest.permission.ACCESS_COARSE_LOCATION)
                        if (Build.VERSION.SDK_INT >= 33) add(Manifest.permission.POST_NOTIFICATIONS)
                    }.toTypedArray())
                }, settings = {
                    startActivity(Intent(Settings.ACTION_APPLICATION_DETAILS_SETTINGS, Uri.parse("package:$packageName")))
                }, start = ::startRecording, stop = {
                    startService(Intent(this, FieldRecorderService::class.java).setAction(FieldRecorderService.Stop))
                })
            }
        }
    }

    private fun chooseMode() {
        if (isTaskRoot) startActivity(Intent(this, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_CLEAR_TOP))
        finish()
    }

    override fun onResume() {
        super.onResume()
        allowed = canRecord()
    }

    private fun canRecord(): Boolean {
        val notifications = getSystemService(NotificationManager::class.java)
        return checkSelfPermission(Manifest.permission.ACCESS_FINE_LOCATION) == PackageManager.PERMISSION_GRANTED &&
            notifications.areNotificationsEnabled() &&
            notifications.getNotificationChannel(FieldRecorderService.ChannelId)?.importance != NotificationManager.IMPORTANCE_NONE
    }

    private fun startRecording(referenceId: String?) {
        if (!canRecord()) {
            allowed = false
            return
        }
        if (!LocationManagerCompat.isLocationEnabled(getSystemService(LocationManager::class.java))) {
            FieldRecorderService.message = "Turn on Location in Android settings, then try again."
            return
        }
        try {
            startForegroundService(Intent(this, FieldRecorderService::class.java)
                .putExtra(FieldRecorderService.Reference, referenceId))
        } catch (_: RuntimeException) {
            FieldRecorderService.message = "Couldn’t start recording. Check permissions and try again."
        }
    }
}

internal class FieldCapture(val startNs: Long, private val persist: ((List<FieldReading>) -> Unit)? = null) : LocationCallback() {
    private val readings = mutableListOf<FieldReading>()
    private var finished = false
    var count by mutableIntStateOf(0)
        private set
    var latest by mutableStateOf<FieldReading?>(null)
        private set

    override fun onLocationResult(result: LocationResult) {
        if (finished) return
        val now = SystemClock.elapsedRealtimeNanos()
        val batch = mutableListOf<FieldReading>()
        for (location in result.locations) {
            val reading = location.fieldReading(startNs, now) ?: continue
            batch.add(reading)
            latest = reading
        }
        if (persist == null) readings.addAll(batch) else persist.invoke(batch)
        count += batch.size
    }

    fun finish(): FieldTrace {
        finished = true
        return FieldTrace((SystemClock.elapsedRealtimeNanos() - startNs) / 1_000_000, readings)
    }
}
