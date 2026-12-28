package com.routeguard.app.ui

import android.app.Application
import android.os.Looper
import android.os.SystemClock
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.View
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusDirection
import androidx.compose.ui.focus.FocusManager
import androidx.compose.ui.platform.LocalFocusManager
import com.google.common.truth.Truth.assertThat
import java.time.Duration
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.shadows.ShadowChoreographer

@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], application = Application::class)
class HoldToConfirmButtonTest {
    @Test fun releaseOrCancellationAbortsAndFullHoldRequestsAuthenticationOnlyOnce() {
        // Drive frames explicitly so rendering cannot advance the hold by itself.
        val previous = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val main = shadowOf(Looper.getMainLooper())
            val activity = controller.get()
            var requests = 0
            activity.setContent {
                Box(Modifier.fillMaxSize(), contentAlignment = Alignment.Center) {
                    HoldToConfirmButton { requests++ }
                }
            }
            val root = activity.findViewById<View>(android.R.id.content)
            main.idleFor(Duration.ofMillis(200))
            fun hold(millis: Long, end: Int) {
                val start = SystemClock.uptimeMillis()
                fun touch(action: Int) {
                    val event = MotionEvent.obtain(
                        start, SystemClock.uptimeMillis(), action, root.width / 2f, root.height / 2f, 0,
                    )
                    root.dispatchTouchEvent(event)
                    event.recycle()
                }
                touch(MotionEvent.ACTION_DOWN)
                main.idleFor(Duration.ofMillis(millis))
                if (millis == 3_000L) assertThat(requests).isEqualTo(1)
                touch(end)
                main.idleFor(Duration.ofMillis(300))
            }
            hold(2_950, MotionEvent.ACTION_UP)
            hold(1_000, MotionEvent.ACTION_CANCEL)
            main.idleFor(Duration.ofSeconds(4))
            assertThat(requests).isEqualTo(0)
            hold(3_000, MotionEvent.ACTION_UP)
            assertThat(requests).isEqualTo(1)
        } finally {
            controller.pause().stop().destroy()
            ShadowChoreographer.setPaused(previous)
        }
    }

    @Test fun keyboardHoldCancelsOnReleaseAndIgnoresAutoRepeat() {
        val previous = ShadowChoreographer.isPaused()
        ShadowChoreographer.setPaused(true)
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        try {
            val activity = controller.get()
            val main = shadowOf(Looper.getMainLooper())
            var requests = 0
            lateinit var focus: FocusManager
            activity.setContent {
                focus = LocalFocusManager.current
                HoldToConfirmButton { requests++ }
            }
            main.idleFor(Duration.ofMillis(200))
            val root = activity.findViewById<View>(android.R.id.content)
            fun key(action: Int, code: Int, repeat: Int = 0) {
                val now = SystemClock.uptimeMillis()
                val target = requireNotNull(root.findFocus())
                check(target.dispatchKeyEvent(KeyEvent(now, now, action, code, repeat))) { "Key was not handled by " + target }
                main.idleFor(Duration.ofMillis(50))
            }
            check(focus.moveFocus(FocusDirection.Next)) { "End trip must be focusable" }
            main.idleFor(Duration.ofMillis(100))
            key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
            main.idleFor(Duration.ofMillis(1_000))
            key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
            main.idleFor(Duration.ofMillis(3_000))
            assertThat(requests).isEqualTo(0)
            key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER)
            main.idleFor(Duration.ofMillis(2_950))
            assertThat(requests).isEqualTo(1)
            key(KeyEvent.ACTION_DOWN, KeyEvent.KEYCODE_ENTER, 1)
            main.idleFor(Duration.ofMillis(3_200))
            key(KeyEvent.ACTION_UP, KeyEvent.KEYCODE_ENTER)
            assertThat(requests).isEqualTo(1)
        } finally {
            controller.pause().stop().destroy()
            ShadowChoreographer.setPaused(previous)
        }
    }
}
