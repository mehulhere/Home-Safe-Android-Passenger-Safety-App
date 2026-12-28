package com.routeguard.app.alerts

import android.app.PendingIntent
import android.content.ActivityNotFoundException
import android.content.Context
import android.content.Intent
import android.media.AudioAttributes
import android.media.AudioFocusRequest
import android.media.AudioManager
import android.media.ToneGenerator
import android.net.Uri
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.VibrationEffect
import android.os.Vibrator
import android.os.VibratorManager
import android.speech.tts.TextToSpeech
import android.widget.Toast
import androidx.core.app.NotificationCompat
import com.routeguard.app.MainActivity
import com.routeguard.app.tracking.TripTrackingService
import java.util.Locale

class SafetyAlertController(private val context: Context) : TextToSpeech.OnInitListener {
    private val audioManager = context.getSystemService(AudioManager::class.java)
    private val toneGenerator = runCatching { ToneGenerator(AudioManager.STREAM_ALARM, 100) }.getOrNull()
    private val mainHandler = Handler(Looper.getMainLooper())
    private val pendingSpeech = ArrayDeque<String>()
    private var released = false
    private val textToSpeech = TextToSpeech(context, this)
    private val vibrator: Vibrator = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
        context.getSystemService(VibratorManager::class.java).defaultVibrator
    } else {
        @Suppress("DEPRECATION")
        context.getSystemService(Context.VIBRATOR_SERVICE) as Vibrator
    }
    private var ttsReady = false
    private val audioFocusRequest = AudioFocusRequest.Builder(AudioManager.AUDIOFOCUS_GAIN_TRANSIENT_EXCLUSIVE)
        .setAudioAttributes(
            AudioAttributes.Builder()
                .setUsage(AudioAttributes.USAGE_ALARM)
                .setContentType(AudioAttributes.CONTENT_TYPE_SPEECH)
                .build(),
        )
        .build()

    override fun onInit(status: Int) {
        mainHandler.post {
            if (released) return@post
            ttsReady = status == TextToSpeech.SUCCESS
            if (ttsReady) {
                textToSpeech.language = Locale.getDefault()
                textToSpeech.setSpeechRate(0.9f)
                pendingSpeech.forEach { speak(it, flush = false) }
            }
            pendingSpeech.clear()
        }
    }

    fun startAlarm() {
        audioManager.requestAudioFocus(audioFocusRequest)
        toneGenerator?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 10_000)
        vibrateAlarm()
    }

    fun repeatAlarmTone() {
        toneGenerator?.startTone(ToneGenerator.TONE_CDMA_ALERT_CALL_GUARD, 5_000)
    }

    fun speak(message: String, flush: Boolean = true) {
        if (!ttsReady) {
            if (flush) pendingSpeech.clear()
            if (pendingSpeech.size < 4) pendingSpeech.add(message)
            return
        }
        textToSpeech.speak(
            message,
            if (flush) TextToSpeech.QUEUE_FLUSH else TextToSpeech.QUEUE_ADD,
            null,
            "routeguard-${System.nanoTime()}",
        )
    }

    fun announceStopped() {
        vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 1_000, 200, 1_000, 200, 1_000), -1))
        speak("The vehicle has stopped")
    }

    fun announceGpsSignalLost(alarm: Boolean) {
        if (!alarm) vibrator.vibrate(VibrationEffect.createWaveform(longArrayOf(0, 500, 250, 500, 250, 500), -1))
        speak("GPS signal lost. Route monitoring is temporarily degraded.", flush = !alarm)
    }

    fun announceGpsSignalRestored() {
        speak("GPS tracking restored", flush = false)
    }

    fun stopAlarm() {
        toneGenerator?.stopTone()
        vibrator.cancel()
        textToSpeech.stop()
        pendingSpeech.clear()
        audioManager.abandonAudioFocusRequest(audioFocusRequest)
    }

    fun notification(
        state: String,
        alarm: Boolean,
        emergencyNumber: String,
        tripId: String,
        manualSosActive: Boolean,
        contactAlerts: Boolean,
        title: String = if (alarm) "Home Safe safety alarm" else "Home Safe protection active",
        recordingOnly: Boolean = false,
    ) =
        NotificationCompat.Builder(
            context,
            if (alarm) NotificationChannels.AlarmChannelId else NotificationChannels.TrackingChannelId,
        )
            .setSmallIcon(android.R.drawable.ic_secure)
            .setContentTitle(title)
            .setContentText(state)
            .setStyle(NotificationCompat.BigTextStyle().bigText(state))
            .setContentIntent(activityPendingIntent())
            .setOngoing(true)
            .setOnlyAlertOnce(!alarm || recordingOnly)
            .setCategory(if (alarm) NotificationCompat.CATEGORY_ALARM else NotificationCompat.CATEGORY_SERVICE)
            .setPriority(if (alarm) NotificationCompat.PRIORITY_MAX else NotificationCompat.PRIORITY_LOW)
            .setVisibility(NotificationCompat.VISIBILITY_PUBLIC)
            .addAction(
                android.R.drawable.ic_menu_call,
                "Call $emergencyNumber",
                PendingIntent.getActivity(
                    context, 11, dialerIntent(emergencyNumber), PendingIntent.FLAG_IMMUTABLE,
                ),
            )
            .apply {
                if (contactAlerts) addAction(
                    android.R.drawable.ic_dialog_alert,
                    if (manualSosActive) "Open SOS controls" else "Send alert now",
                    if (manualSosActive) activityPendingIntent() else sosPendingIntent(tripId),
                )
            }
            .build()

    fun release() {
        released = true
        stopAlarm()
        textToSpeech.shutdown()
        toneGenerator?.release()
    }

    private fun vibrateAlarm() {
        vibrator.vibrate(
            VibrationEffect.createWaveform(longArrayOf(0, 700, 250, 700, 250, 1_200), 0),
        )
    }

    private fun activityPendingIntent(): PendingIntent = PendingIntent.getActivity(
        context,
        10,
        Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_SINGLE_TOP),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    private fun sosPendingIntent(tripId: String): PendingIntent = PendingIntent.getService(
        context,
        12,
        Intent(context, TripTrackingService::class.java)
            .setAction(TripTrackingService.ActionSendAlertNow)
            .setData(Uri.fromParts("homesafe", "trip:$tripId", null))
            .putExtra(TripTrackingService.ExtraSosTripId, tripId),
        PendingIntent.FLAG_UPDATE_CURRENT or PendingIntent.FLAG_IMMUTABLE,
    )

    companion object {
        private fun dialerIntent(number: String) = Intent(Intent.ACTION_DIAL, Uri.parse("tel:$number"))
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK)

        internal fun openDialer(context: Context, number: String) {
            try {
                context.startActivity(dialerIntent(number))
            } catch (_: ActivityNotFoundException) {
                Toast.makeText(context, "No phone dialer is available. Emergency number $number.", Toast.LENGTH_LONG).show()
            } catch (_: SecurityException) {
                Toast.makeText(context, "Open the phone app and dial $number.", Toast.LENGTH_LONG).show()
            }
        }
    }
}
