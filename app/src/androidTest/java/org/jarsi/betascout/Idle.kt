package org.jarsi.betascout

import android.accessibilityservice.AccessibilityServiceInfo
import android.app.Activity
import android.app.Instrumentation
import android.graphics.Rect
import android.os.SystemClock
import android.view.View
import android.view.accessibility.AccessibilityWindowInfo
import android.view.inputmethod.InputMethodManager
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit

internal fun <T : Any> awaitValue(reason: String, timeoutMs: Long = 15_000, read: () -> T?): T {
    val until = SystemClock.uptimeMillis() + timeoutMs
    do {
        read()?.let { return it }
        SystemClock.sleep(50)
    } while (SystemClock.uptimeMillis() < until)
    error("$reason after $timeoutMs ms")
}

private fun Instrumentation.dismissKeyboard(activity: Activity) {
    runOnMainSync {
        val front = if (android.os.Build.VERSION.SDK_INT >= 29) {
            android.view.inspector.WindowInspector.getGlobalWindowViews().firstOrNull { it.hasWindowFocus() }
        } else null
        val decor = front ?: activity.window.decorView
        if (decor.isAttachedToWindow) {
            decor.findFocus()?.clearFocus()
            activity.getSystemService(InputMethodManager::class.java)
                ?.hideSoftInputFromWindow(decor.windowToken, 0)
        }
    }
}

private fun Instrumentation.withInputWindows(check: (android.app.UiAutomation) -> Unit) {
    val automation = uiAutomation
    val previous = automation.serviceInfo.flags
    try {
        automation.serviceInfo = automation.serviceInfo.apply {
            flags = previous or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS
        }
        check(automation)
    } finally {
        automation.serviceInfo = automation.serviceInfo.apply { flags = previous }
    }
}

private fun List<AccessibilityWindowInfo>.hasKeyboard() = any { window ->
    window.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD &&
        !Rect().also { window.getBoundsInScreen(it) }.isEmpty
}

internal fun Instrumentation.assertKeyboardAbsent() = withInputWindows { automation ->
    val windows = automation.windows
    org.junit.Assert.assertTrue("No windows available to inspect", windows.isNotEmpty())
    org.junit.Assert.assertFalse("Keyboard reopened on Back", windows.hasKeyboard())
}

internal fun Instrumentation.hideKeyboard(activity: Activity) = withInputWindows { automation ->
    dismissKeyboard(activity)
    // Focus and the IME window can arrive in different frames.
    var absent = false
    awaitValue("Keyboard still covers the fixture") {
        val windows = automation.windows
        if (windows.isEmpty() || windows.hasKeyboard()) {
            dismissKeyboard(activity)
            absent = false
            null
        } else if (absent) {
            Unit
        } else {
            absent = true
            null
        }
    }
}

// Closeable.use keeps the test's exception primary when teardown also fails.
internal inline fun <T> withFixture(crossinline finish: () -> Unit, test: () -> T): T =
    java.io.Closeable { finish() }.use { test() }

internal fun Instrumentation.finishFixture(activity: Activity) {
    val detached = CountDownLatch(1)
    try {
        // Check before detaching, while this window still receives insets.
        // Most fixtures never had an editor. Avoid querying all system
        // windows after every activity has already disappeared.
        var hidden = false
        runOnMainSync {
            val decor = activity.window.decorView
            if (android.os.Build.VERSION.SDK_INT >= 30 && decor.hasWindowFocus()) {
                hidden = decor.rootWindowInsets?.isVisible(android.view.WindowInsets.Type.ime()) == false
            }
        }
        if (hidden) dismissKeyboard(activity) else hideKeyboard(activity)
    } finally {
        runOnMainSync {
            val decor = activity.window.decorView
            if (decor.isAttachedToWindow) {
                decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                    override fun onViewAttachedToWindow(v: View) = Unit
                    override fun onViewDetachedFromWindow(v: View) {
                        v.removeOnAttachStateChangeListener(this)
                        detached.countDown()
                    }
                })
            } else detached.countDown()
            activity.finish()
        }
        org.junit.Assert.assertTrue("Fixture window remained attached", detached.await(15, TimeUnit.SECONDS))
    }
}
