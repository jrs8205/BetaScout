package org.jarsi.betascout.ui.applist

import android.content.Intent
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.jarsi.betascout.MainActivity
import org.jarsi.betascout.R
import org.jarsi.betascout.assumeDisposableInstall
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.domain.InstalledAppInfo
import org.jarsi.betascout.ui.scan.ScanUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class HeaderPullTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val density = context.resources.displayMetrics.density
    private val width = context.resources.displayMetrics.widthPixels
    private val pulls = AtomicInteger()
    private val refreshes = AtomicInteger()

    private fun bounds(label: String): Rect? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        if (root.packageName != context.packageName) return null
        fun find(node: AccessibilityNodeInfo): Rect? {
            // A horizontal drag may leave the cached bounds of even a visible child stale.
            if (!node.refresh()) return null
            if (node.isVisibleToUser && (node.text?.toString() == label || node.contentDescription?.toString() == label)) {
                return Rect().also { node.getBoundsInScreen(it) }
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                find(child)?.let { return it }
            }
            return null
        }
        return find(root)
    }

    private fun locate(label: String): Rect {
        repeat(100) {
            bounds(label)?.let { return it }
            SystemClock.sleep(50)
        }
        error("Missing $label")
    }

    private fun gesture(x: Int, y: Int, dx: Int = 0, dy: Int = 0) {
        val start = SystemClock.uptimeMillis()
        fun send(action: Int, fraction: Float) {
            val event = MotionEvent.obtain(
                start, SystemClock.uptimeMillis(), action, x + dx * fraction, y + dy * fraction, 0,
            )
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        if (dx != 0 || dy != 0) {
            for (i in 1..20) {
                SystemClock.sleep(14)
                send(MotionEvent.ACTION_MOVE, i / 20f)
            }
        }
        SystemClock.sleep(40)
        send(MotionEvent.ACTION_UP, 1f)
        instrumentation.waitForIdleSync()
        SystemClock.sleep(600)
    }

    private fun tap(label: String) {
        val target = locate(label)
        gesture(target.centerX(), target.centerY())
    }

    private fun pull(label: String, gap: Boolean = false) {
        val target = locate(label)
        val before = pulls.get()
        val y = if (gap) target.bottom + (4 * density).toInt() else target.centerY()
        gesture(target.centerX(), y, dy = (222 * density).toInt())
        assertEquals("Pull from $label, gap=$gap", before + 1, pulls.get())
        val deadline = SystemClock.elapsedRealtime() + 5_000
        while (refreshes.get() == before && SystemClock.elapsedRealtime() < deadline) {
            SystemClock.sleep(25)
        }
        assertEquals("Refresh state after pulling $label", before + 1, refreshes.get())
    }

    private fun sideways(label: String, neighbour: String, reference: String = neighbour) {
        val target = locate(label)
        val left = locate(reference).left
        val before = pulls.get()
        gesture(width * 3 / 4, target.centerY(), dx = -width / 2)
        assertTrue("No horizontal movement on $label", (bounds(label)?.right ?: 0) < target.right)
        assertTrue("$neighbour did not move left of $reference's old position", locate(neighbour).left < left)
        assertEquals(before, pulls.get())
    }

    @Test
    fun gesturesBelowTheTopBar() {
        assumeDisposableInstall()
        fun rows(prefix: String) = List(30) {
            AppBetaOverview(InstalledAppInfo("example.app$it", "$prefix $it", "1", 1L, null, false, true, 0L))
        }
        // Force horizontal overflow even on a wide test phone.
        val count = 123456789
        fun tab(label: Int) = context.getString(R.string.tab_with_count, context.getString(label), count)
        val firstTab = tab(R.string.tab_all)
        val state = mutableStateOf(
            AppListUiState(
                apps = rows("List"), openBetas = rows("Rail"),
                counts = AppListTab.entries.associateWith { count },
            ),
        )
        val clicks = AtomicInteger()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            instrumentation.runOnMainSync {
                activity.setContent {
                    val refreshing = state.value.isUserRefreshing
                    LaunchedEffect(refreshing) {
                        if (refreshing) {
                            // Let the indicator receive the active state for a frame.
                            withFrameNanos { }
                            state.value = state.value.copy(isUserRefreshing = false)
                            refreshes.incrementAndGet()
                        }
                    }
                    Box(Modifier.safeDrawingPadding()) {
                        AppListContent(
                            uiState = state.value, scanState = ScanUiState(),
                            onAppClick = { clicks.incrementAndGet() }, onFiltersChange = {},
                            onCloseSearch = {}, onSelectTab = { clicks.incrementAndGet() },
                            onSignInClick = {}, onRetry = {},
                            onPullRefresh = {
                                pulls.incrementAndGet()
                                state.value = state.value.copy(isUserRefreshing = true)
                            },
                            onSettingsClick = {}, onCancelScan = {},
                        )
                    }
                }
            }
            pull("Rail 0")
            pull(firstTab)
            pull("Rail 0", gap = true)
            pull("List 0")
            assertEquals(0, clicks.get())
            tap("Rail 0")
            tap(firstTab)
            assertEquals(2, clicks.get())
            // Rail 3 may start outside the window. It must pass Rail 2's old position.
            sideways("Rail 0", "Rail 3", reference = "Rail 2")
            sideways(firstTab, tab(R.string.tab_not_joined))

            val row = locate("List 2")
            val top = locate("List 5").top
            gesture(width / 2, row.centerY(), dy = (-150 * density).toInt())
            assertTrue(bounds("List 0") == null)
            assertTrue("List 5 did not move up", locate("List 5").top < top)
            assertEquals(4, pulls.get())

            instrumentation.runOnMainSync { state.value = AppListUiState() }
            pull(context.getString(emptyStateRes(AppListTab.AVAILABLE, AppFilters())))
            instrumentation.runOnMainSync { state.value = AppListUiState(isLoading = true, hasError = true) }
            locate(context.getString(R.string.error_scan))
            instrumentation.runOnMainSync { state.value = state.value.copy(isLoading = false) }
            locate(context.getString(emptyStateRes(AppListTab.AVAILABLE, AppFilters())))
            locate(context.getString(R.string.error_scan))
            tap(context.getString(R.string.search_open))
            pull(context.getString(R.string.filter_only_system))
        } finally {
            instrumentation.runOnMainSync { activity.finish() }
        }
    }
}
