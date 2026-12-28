package com.routeguard.app.field

import android.app.Application
import android.content.ComponentName
import android.content.ContextWrapper
import android.location.Location
import android.os.SystemClock
import androidx.test.core.app.ApplicationProvider
import com.google.android.gms.location.LocationResult
import com.google.common.truth.Truth.assertThat
import com.routeguard.app.RouteGuardApplication
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class FieldCaptureTest {
    @Test fun batchesPreserveFixOffsetsAndUnknownSpeedAndStopIgnoresLateCallbacks() {
        val now = SystemClock.elapsedRealtimeNanos()
        val start = now - 3_000_000
        val capture = FieldCapture(start)
        fun location(offset: Long) = Location("fused").apply {
            elapsedRealtimeNanos = start + offset
            accuracy = 9.5f
        }
        val batch = LocationResult.create(listOf(
            location(-1),
            location(0).apply { removeAccuracy() },
            location(1_000_000),
            location(2_000_000).apply { speed = 0.0f },
            location(4_000_000),
        ))
        capture.onLocationResult(batch)
        val trace = capture.finish()
        capture.onLocationResult(batch)
        assertThat(capture.count).isEqualTo(2)
        assertThat(trace.readings.map { it.measuredMs }).containsExactly(1L, 2L).inOrder()
        assertThat(trace.readings.map { it.receivedMs }).containsExactly(3L, 3L)
        assertThat(trace.readings.first().speedMetresPerSecond).isNull()
        assertThat(trace.readings.last().speedMetresPerSecond).isEqualTo(0.0)
        assertThat(trace.readings.last().accuracyMetres).isEqualTo(9.5)
    }

    @Test fun initializerAndRecorderShareDedicatedProcessAndNoProviderIsExported() {
        val app = ApplicationProvider.getApplicationContext<Application>()
        val pm = app.packageManager
        val provider = pm.getProviderInfo(ComponentName(app, FieldProcessProvider::class.java), 0)
        val activity = pm.getActivityInfo(ComponentName(app, FieldTestActivity::class.java), 0)
        val recorder = pm.getServiceInfo(ComponentName(app, FieldRecorderService::class.java), 0)
        assertThat(recorder.processName).isEqualTo(activity.processName)
        assertThat(provider.exported).isFalse()
        assertThat(activity.processName).isEqualTo("${app.packageName}:field")
        assertThat(activity.processName).isEqualTo(provider.processName)
        assertThat(activity.processName).isNotEqualTo(app.applicationInfo.processName)
    }

    @Test fun fieldProcessSkipsAppContainerAndRecoveryEvenWithoutProcessLookup() {
        val application = RouteGuardApplication()
        val base = object : ContextWrapper(ApplicationProvider.getApplicationContext<Application>()) {
            override fun getApplicationContext() = application
        }
        val info = base.packageManager.getProviderInfo(ComponentName(base, FieldProcessProvider::class.java), 0)
        FieldProcessProvider().attachInfo(base, info)
        assertThat(application.fieldTestProcess).isTrue()
        application.onCreate()
        org.junit.Assert.assertThrows(UninitializedPropertyAccessException::class.java) { application.container }
    }
}
