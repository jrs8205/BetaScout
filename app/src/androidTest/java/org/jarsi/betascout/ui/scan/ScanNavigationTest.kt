package org.jarsi.betascout.ui.scan

import android.Manifest
import android.content.res.Configuration
import android.view.View
import android.view.ViewGroup
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import org.jarsi.betascout.ui.applist.AppRow
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.height
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.LocalDensity
import org.jarsi.betascout.ui.theme.BetaScoutTheme
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import java.util.Locale
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import android.app.Notification
import android.app.NotificationManager
import android.content.Intent
import android.content.pm.PackageManager
import android.os.Build
import org.jarsi.betascout.work.scanForeground
import org.jarsi.betascout.work.scanPost
import android.graphics.Rect
import android.os.SystemClock
import android.view.InputDevice
import android.view.KeyEvent
import android.view.MotionEvent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.test.platform.app.InstrumentationRegistry
import java.util.UUID
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.runBlocking
import org.jarsi.betascout.BetaScoutApp
import org.jarsi.betascout.MainActivity
import org.jarsi.betascout.R
import org.jarsi.betascout.assumeDisposableInstall
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.work.ScanAttempt
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

class ScanNavigationTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val app = context.applicationContext as BetaScoutApp
    private val width get() = context.resources.displayMetrics.widthPixels
    private val height get() = context.resources.displayMetrics.heightPixels
    private val calls = AtomicInteger()
    private lateinit var host: MainActivity

    // Inspect unmerged geometry on the UI thread. Decorative icons need
    // no spoken description or extra accessibility focus for these checks.
    private data class Node(val text: String?, val tag: String?, val rect: Rect, val clipped: Boolean, val selected: Boolean?)

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun nodes(): List<Node> {
        val result = mutableListOf<Node>()
        fun walk(node: SemanticsNode) {
            val bounds = node.boundsInWindow
            val rect = Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
            if (!rect.isEmpty) {
                val text = node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
                val tag = node.config.getOrNull(SemanticsProperties.TestTag)
                result.add(Node(text, tag, rect, node.size.width > rect.width() + 1 || node.size.height > rect.height() + 1,
                    node.config.getOrNull(SemanticsProperties.Selected)))
            }
            node.children.forEach(::walk)
        }
        fun visit(view: View) {
            if (view is ViewRootForTest) walk(view.semanticsOwner.unmergedRootSemanticsNode)
            else if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        instrumentation.runOnMainSync { visit(host.window.decorView) }
        return result
    }

    private fun scaledContent(content: @Composable () -> Unit): android.content.Context {
        val config = Configuration(context.resources.configuration).apply {
            setLocale(Locale.GERMAN)
            fontScale = 2f
        }
        val german = context.createConfigurationContext(config)
        val ready = CountDownLatch(1)
        instrumentation.runOnMainSync {
            host.setContent {
                CompositionLocalProvider(
                    LocalContext provides german,
                    LocalConfiguration provides config,
                    LocalDensity provides Density(context.resources.displayMetrics.density, 2f),
                ) {
                    BetaScoutTheme {
                        Box(Modifier.onGloballyPositioned { ready.countDown() }) { content() }
                    }
                }
            }
        }
        assertTrue(ready.await(8, TimeUnit.SECONDS))
        instrumentation.waitForIdleSync()
        return german
    }

    private fun ScanAttempt.asLive() = LiveScan(token, generation, manual, frame.value.project())
    private val longName = "Sample 1 with a deliberately long application name"

    private fun bounds(label: String, topHalf: Boolean = false, parent: Boolean = false): Rect? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        if (root.packageName?.toString() != context.packageName) return null
        fun find(node: AccessibilityNodeInfo): Rect? {
            // A horizontal drag may leave the cached bounds of even a visible child stale.
            if (!node.refresh()) return null
            if (node.isVisibleToUser && (node.text?.toString()?.lines()?.contains(label) == true || node.contentDescription?.toString() == label)) {
                val target = if (parent) {
                    node.parent?.takeIf { it.refresh() } ?: return null
                } else {
                    node
                }
                val rect = Rect().also { target.getBoundsInScreen(it) }
                if (!rect.isEmpty && (!topHalf || rect.centerY() < height / 2)) return rect
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                find(child)?.let { return it }
            }
            return null
        }
        return find(root)
    }

    private fun locate(label: String, topHalf: Boolean = false, parent: Boolean = false): Rect {
        repeat(100) {
            bounds(label, topHalf, parent)?.let { return it }
            SystemClock.sleep(50)
        }
        error("Missing $label")
    }

    private fun gesture(x: Int, y: Int, dx: Int = 0, dy: Int = 0) {
        val start = SystemClock.uptimeMillis()
        val swipe = dx != 0 || dy != 0
        fun send(action: Int, fraction: Float) {
            val event = MotionEvent.obtain(
                start, SystemClock.uptimeMillis(), action, x + dx * fraction, y + dy * fraction, 0,
            )
            event.source = InputDevice.SOURCE_TOUCHSCREEN
            try {
                // Edge swipes must pass through the system gesture detector.
                if (swipe) instrumentation.uiAutomation.injectInputEvent(event, true)
                else instrumentation.sendPointerSync(event)
            } finally {
                event.recycle()
            }
        }
        send(MotionEvent.ACTION_DOWN, 0f)
        if (swipe) {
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

    private fun inject(manual: Boolean = false, installedIndex: Int? = null, check: (ScanAttempt) -> Unit) {
        assumeDisposableInstall()
        val settings = app.settings
        assumeTrue(runBlocking { settings.readSessionStanding() } == SessionStanding.SIGNED_OUT)
        val before = runBlocking { settings.readScanBlockedUntil() }
        runBlocking { settings.setScanBlockedUntil(System.currentTimeMillis() + 3_600_000) }
        try {
            val owner = runBlocking {
                settings.setOnboardingDone()
                require((settings.readScanBlockedUntil() ?: 0) > System.currentTimeMillis())
                settings.savePlaySession("fixture@example.com", "SID=fixture")
            }
            val run = ScanAttempt(UUID.randomUUID(), owner, manual, false)
            run.installCancel { calls.incrementAndGet() }
            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            try {
                host = activity
                app.scanRuns.publish(run, ScanEvent.Admitted, 0)
                val plan = List(80) {
                    ScanTarget(if (it == installedIndex) "com.android.settings" else "app$it", sampleName(it))
                }
                app.scanRuns.publish(run, ScanEvent.Plan(plan), 1)
                // Wait for this specific injection in the real host, before any tap.
                locate(checking(0))
                check(run)
            } finally {
                run.finish(ScanEnd.CANCELLED)
                instrumentation.runOnMainSync { activity.finish() }
            }
        } finally {
            runBlocking {
                try { settings.clearPlaySession() } finally { settings.setScanBlockedUntil(before) }
            }
        }
    }

    private fun sampleName(index: Int) = if (index == 1) longName else "Sample $index"

    private fun checking(index: Int) = context.getString(R.string.account_scan_progress, index + 1, 80, sampleName(index))

    private fun advance(run: ScanAttempt, until: Int) {
        for (i in run.frame.value.done until until) {
            app.scanRuns.publish(run, ScanEvent.Page("app$i", PageResult.Failed), SystemClock.elapsedRealtime())
        }
    }

    private fun scrollList(forward: Boolean) {
        val root = requireNotNull(instrumentation.uiAutomation.rootInActiveWindow)
        fun scroll(node: AccessibilityNodeInfo): Boolean {
            if (!node.refresh()) return false
            if (node.isVisibleToUser && node.isScrollable &&
                node.className?.toString() != "android.widget.HorizontalScrollView" &&
                node.actionList.contains(if (forward) AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_DOWN
                    else AccessibilityNodeInfo.AccessibilityAction.ACTION_SCROLL_UP)
            ) {
                val action = if (forward) AccessibilityNodeInfo.ACTION_SCROLL_FORWARD
                    else AccessibilityNodeInfo.ACTION_SCROLL_BACKWARD
                if (node.performAction(action)) return true
            }
            for (i in 0 until node.childCount) {
                val child = node.getChild(i) ?: continue
                if (scroll(child)) return true
            }
            return false
        }
        assertTrue("No vertical scroll action", scroll(root))
        instrumentation.waitForIdleSync()
        SystemClock.sleep(650)
    }

    @Test
    fun showScanOpensTheSameAttemptFromAppsAndWatchlist() = inject(manual = true) {
        val show = context.getString(R.string.scan_show)
        for (watch in listOf(false, true)) {
            if (watch) {
                tap(context.getString(R.string.tab_watchlist))
                locate(context.getString(R.string.watchlist_title), topHalf = true)
            }
            locate(checking(0))
            locate(context.getString(R.string.account_scan_cancel))
            tap(show)
            locate(context.getString(R.string.scan_title))
            locate("Sample 0")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            locate(checking(0))
            locate(show)
            if (watch) locate(context.getString(R.string.watchlist_title), topHalf = true)
            else locate(context.getString(R.string.tab_apps))
        }
        assertEquals(0, calls.get())
    }

    @Test
    fun periodicProgressOffersOnlyShowScan() = inject {
        assertNull(bounds(context.getString(R.string.account_scan_cancel)))
        tap(context.getString(R.string.scan_show))
        locate(context.getString(R.string.scan_title))
        locate("Sample 0")
    }

    @Test
    fun longProgressButtonsWrapInsideTheStripAtDoubleSize() = inject(manual = true) { run ->
        val state = ScanUiState(signedIn = true, sessionGeneration = run.generation, attempt = run.asLive())
        val german = scaledContent {
            Box(Modifier.width(280.dp).testTag("strip")) { ScanProgressStrip(state, {}, {}) }
        }
        val tree = nodes()
        val strip = tree.single { it.tag == "strip" }.rect
        fun button(tag: String, id: Int): Rect {
            val control = tree.single { it.tag == tag }
            val label = tree.single { it.text == german.getString(id) }
            assertFalse(control.clipped || label.clipped)
            assertTrue(strip.contains(control.rect))
            assertTrue(control.rect.contains(label.rect))
            return control.rect
        }
        val show = button("progress_show", R.string.scan_show)
        val cancel = button("progress_cancel", R.string.account_scan_cancel)
        assertTrue(show.bottom <= cancel.top)
        assertTrue(show.left <= cancel.left && show.right <= cancel.right)
        val firstText = tree.filter { it.text != null && strip.contains(it.rect) }.minOf { it.rect.top }
        val lastText = tree.single { it.text == german.getString(R.string.account_scan_cancel) }.rect.bottom
        assertEquals("Visible progress insets", (firstText - strip.top).toFloat(),
            (strip.bottom - lastText).toFloat(), 3f * context.resources.displayMetrics.density)
    }

    @Test
    fun browsingEarlierResultsPausesFollowingUntilUserReturns() = inject { run ->
        tap(checking(0))
        locate(context.getString(R.string.scan_title))
        advance(run, 36)
        locate("Sample 36")
        SystemClock.sleep(400)
        scrollList(false)
        locate(checking(36))
        val anchor = (0..35).map(::sampleName).first { bounds(it) != null }
        val before = locate(anchor)
        advance(run, 37)
        locate(checking(37))
        assertEquals(before, locate(anchor))
        scrollList(true)
        locate("Sample 37")
        advance(run, 65)
        locate("Sample 65")
        assertTrue(locate("Sample 64").top < locate("Sample 65").top)
    }

    private fun publish(run: ScanAttempt, result: PageResult) {
        val pkg = requireNotNull(run.frame.value.current).packageName
        app.scanRuns.publish(run, ScanEvent.Page(pkg, result), SystemClock.elapsedRealtime())
    }

    private val openPage = PageResult.Stored(LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED)
    private val joinedPage = PageResult.Stored(LiveBetaStatus.OPEN, ObservedMembership.JOINED)
    private val absentPage = PageResult.Stored(LiveBetaStatus.NO_PROGRAM, ObservedMembership.NOT_JOINED)

    @Test
    fun scanBadgesAndListBadgeAtDoubleSizeInGerman() = inject { run ->
        listOf(openPage, joinedPage, absentPage, PageResult.Failed).forEach { publish(run, it) }
        val view = run.frame.value.project()
        val sample = AppBetaOverview(
            InstalledAppInfo("org.example", "Example", null, 1, null, false, true, 1),
            observation = BetaObservation("fixture", "org.example", LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED, 1),
        )
        val german = scaledContent {
            Column(Modifier.width(320.dp)) {
                view.results.forEachIndexed { index, result ->
                    ScanRow(view.frame.targets!![index], result, false, false, 128.dp, openDetail = {})
                }
                AppRow(sample, {}, Modifier.testTag("installed"))
            }
        }
        val tree = nodes()
        val rows = tree.filter { it.tag == "scan_row" }.sortedBy { it.rect.top }
        assertEquals(4, rows.size)
        fun inside(row: Node, tag: String) = tree.filter { it.tag == tag && row.rect.contains(it.rect) }
        fun chip(row: Node, text: Int, lock: Boolean) {
            val badge = inside(row, "status_badge").single()
            assertFalse(badge.clipped)
            val label = tree.single { it.text == german.getString(text) && badge.rect.contains(it.rect) }
            assertFalse(label.clipped)
            assertEquals(if (lock) 1 else 0, inside(badge, "open_lock").size)
            if (row.tag == "scan_row") assertTrue(badge.rect.width() <= 0.4f * row.rect.width() + 1)
        }
        chip(rows[0], R.string.badge_open, true)
        chip(rows[1], R.string.badge_joined, false)
        assertTrue(inside(rows[2], "status_badge").isEmpty())
        assertTrue(inside(rows[2], "failure_warning").isEmpty())
        assertTrue(tree.any { it.text == german.getString(R.string.tab_no_beta) && rows[2].rect.contains(it.rect) })
        assertEquals(1, inside(rows[3], "failure_warning").size)
        assertTrue(tree.any { it.text == german.getString(R.string.scan_check_failed) && rows[3].rect.contains(it.rect) })
        chip(tree.single { it.tag == "installed" }, R.string.badge_open, true)
    }

    @Test
    fun currentRowFollowsAndPeriodicCancelIsAcceptedOnce() = inject { run ->
        val cancel = context.getString(R.string.account_scan_cancel)
        assertNull(bounds(cancel))
        tap(checking(0))
        locate(context.getString(R.string.scan_title))
        advance(run, 1)
        val full = PageResult.Stored(LiveBetaStatus.FULL, ObservedMembership.NOT_JOINED)
        app.scanRuns.publish(run, ScanEvent.Page("app1", full), SystemClock.elapsedRealtime())
        locate(context.getString(R.string.badge_full))
        val tree = nodes()
        val name = tree.single { it.text == longName }.rect
        val row = tree.single { it.tag == "scan_row" && it.rect.contains(name) }.rect
        val result = tree.single { it.tag == "status_badge" && row.contains(it.rect) }.rect
        val inset = 16f * context.resources.displayMetrics.density
        assertEquals("End padding of the result", inset, (row.right - result.right).toFloat(), 2f)
        assertTrue("Name should extend past the row midpoint: $name in $row", name.right > row.centerX())
        assertTrue(
            "Expected separate name and result on the same row: $name and $result",
            name.right < result.left && result.centerY() in name.top..name.bottom,
        )

        for (next in listOf(14, 30, 55, 79)) {
            advance(run, next)
            val item = locate("Sample $next")
            val previous = locate("Sample ${next - 1}")
            assertTrue(previous.bottom <= item.top)
            assertTrue(item.bottom <= locate(cancel).top)
        }
        val c = locate(cancel)
        gesture(c.centerX(), c.centerY())
        gesture(c.centerX(), c.centerY())
        assertEquals(1, calls.get())
        run.finish(ScanEnd.CANCELLED)
        locate(context.getString(R.string.scan_cancelled))
        locate(context.getString(R.string.scan_untouched))
        assertEquals(79, run.frame.value.done)
        gesture(c.centerX(), c.centerY())
        locate(context.getString(R.string.tab_watchlist))
    }

    private fun waitForNode(match: (Node) -> Boolean): Node {
        repeat(120) {
            nodes().firstOrNull(match)?.let { return it }
            SystemClock.sleep(50)
        }
        error("Expected node missing from the current layout")
    }

    private fun tapNode(match: (Node) -> Boolean) {
        val rect = waitForNode(match).rect
        gesture(rect.centerX(), rect.centerY())
    }

    private fun openScan() {
        tap(context.getString(R.string.scan_show))
        locate(context.getString(R.string.scan_title))
        locate("Sample 0")
    }

    private fun detailAndBack(way: Int, index: Int) {
        tapNode { it.text == sampleName(index) }
        waitForNode { it.text?.startsWith("com.android.settings · ") == true }
        when (way) {
            0 -> tap(context.getString(R.string.back))
            1 -> gesture(1, height / 2, dx = width / 2)
            else -> instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }
        locate(context.getString(R.string.scan_title))
        instrumentation.waitForIdleSync()
    }

    @Test
    fun liveResultsOpenDetailAndCancelledSummaryIncludesUntouchedRows() = inject(installedIndex = 0) { run ->
        openScan()
        publish(run, openPage)
        locate(context.getString(R.string.badge_open))
        detailAndBack(0, 0)
        run.finish(ScanEnd.CANCELLED, 65_000)
        locate(context.getString(R.string.scan_cancelled))
        waitForNode { it.tag == "scan_summary" }
        locate(context.getString(R.string.scan_checked_total, 1, 80))
        locate(context.getString(R.string.scan_duration, 1, 5))
        locate(context.getString(R.string.scan_untouched))
        waitForNode { it.tag == "filter_ALL" && it.selected == true }
    }

    @Test
    fun completeSummaryFiltersAndRestoresPlaceOnEveryDetailReturn() = inject(installedIndex = 20) { run ->
        openScan()
        repeat(80) { i -> publish(run, if (i % 2 == 0) openPage else absentPage) }
        run.finish(ScanEnd.COMPLETE, 671_000)
        locate(context.getString(R.string.scan_complete))
        waitForNode { it.tag == "scan_summary" }
        locate(context.getString(R.string.scan_checked_total, 80, 80))
        locate(context.getString(R.string.scan_duration, 11, 11))
        val label = context.getString(R.string.scan_count, context.getString(R.string.badge_open), 40)
        waitForNode { it.text == label }
        fun tapOpen() = tapNode { it.tag == "filter_OPEN" }
        tapOpen()
        waitForNode { it.tag == "filter_OPEN" && it.selected == true }
        waitForNode { it.text == "Sample 0" }
        waitForNode { it.text == "Sample 2" }
        assertFalse(nodes().any { it.text == longName || it.text == context.getString(R.string.tab_no_beta) })
        tapOpen()
        waitForNode { it.tag == "filter_ALL" && it.selected == true }
        waitForNode { it.text == longName }
        tapOpen()
        waitForNode { it.tag == "filter_OPEN" && it.selected == true }
        repeat(8) {
            if (nodes().none { it.text == "Sample 20" && !it.clipped }) scrollList(true)
        }
        val before = waitForNode { it.text == "Sample 20" && !it.clipped }.rect
        for (way in 0..2) {
            detailAndBack(way, 20)
            waitForNode { it.tag == "filter_OPEN" && it.selected == true }
            val after = waitForNode { it.text == "Sample 20" }.rect
            assertEquals("Row offset after Back", before.top.toFloat(), after.top.toFloat(), 2f)
        }
        tapNode { it.tag == "filter_ALL" }
        waitForNode { it.text == longName }
    }

    @Test
    fun endedHeaderAndThreeRowsAndBackFitAtDoubleSizeInShortWindow() = inject { run ->
        listOf(openPage, joinedPage, absentPage, PageResult.Failed).forEach { publish(run, it) }
        run.finish(ScanEnd.CANCELLED, 65_000)
        val live = run.asLive()
        val german = scaledContent {
            Box(Modifier.width(360.dp).height(312.dp).testTag("short_window")) {
                ScanScreen(live, expired = false, blocked = false, back = {}, openDetail = {}, cancel = {})
            }
        }
        waitForNode { it.text == german.getString(R.string.scan_cancelled) }
        val tree = nodes()
        val window = tree.single { it.tag == "short_window" }.rect
        val card = tree.single { it.tag == "scan_summary" }
        val bottom = tree.single { it.tag == "scan_action" }
        val rows = tree.filter { it.tag == "scan_row" }.sortedBy { it.rect.top }.take(3)
        assertEquals(3, rows.size)
        for (node in listOf(card, bottom) + rows) {
            assertFalse(node.clipped)
            assertTrue(window.contains(node.rect))
        }
        assertTrue(card.rect.bottom <= rows.first().rect.top)
        assertTrue(rows.last().rect.bottom <= bottom.rect.top)
        assertTrue(tree.any { it.text == german.getString(R.string.back) && bottom.rect.contains(it.rect) })
    }

    @Test
    fun postedTapOpensOverWatchlistOnceAndPublicVersionHidesProgress() = inject(manual = true) { run ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        val watch = context.getString(R.string.watchlist_title)
        tap(context.getString(R.string.tab_watchlist))
        locate(watch, topHalf = true)
        val post = requireNotNull(scanPost(true, run.frame.value.project()))
        val info = context.scanForeground(run.workId, post, run.token)
        val tag = "fixture.scan"
        try {
            manager.notify(tag, info.notificationId, info.notification)
            val deadline = SystemClock.elapsedRealtime() + 5000
            while (manager.activeNotifications.none { it.tag == tag } && SystemClock.elapsedRealtime() < deadline) {
                SystemClock.sleep(50)
            }
            val actual = manager.activeNotifications.single { it.tag == tag }.notification
            assertEquals(checking(0), actual.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertEquals(80, actual.extras.getInt(Notification.EXTRA_PROGRESS_MAX))
            assertEquals(0, actual.extras.getInt(Notification.EXTRA_PROGRESS))
            assertTrue(actual.flags and Notification.FLAG_ONLY_ALERT_ONCE != 0)
            val public = requireNotNull(actual.publicVersion)
            assertEquals(context.getString(R.string.scan_notification_title),
                public.extras.getCharSequence(Notification.EXTRA_TITLE).toString())
            assertNull(public.extras.getCharSequence(Notification.EXTRA_BIG_TEXT))
            assertNull(public.contentIntent)
            val tap = requireNotNull(actual.contentIntent)
            tap.send()
            locate(context.getString(R.string.scan_title))
            locate("Sample 0")
            tap.send()
            instrumentation.waitForIdleSync()
            SystemClock.sleep(500)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            locate(watch, topHalf = true)
            locate(checking(0))
            assertEquals(0, calls.get())
        } finally {
            manager.cancel(tag, info.notificationId)
        }
    }

    @Test
    fun watchlistRetainsItsDestinationForArrowGestureAndButton() = inject {
        val watch = context.getString(R.string.watchlist_title)
        tap(context.getString(R.string.tab_watchlist))
        locate(watch, topHalf = true)
        for (way in 0..2) {
            tap(checking(0))
            locate(context.getString(R.string.scan_title))
            when (way) {
                0 -> tap(context.getString(R.string.back))
                1 -> gesture(1, height / 2, dx = width / 2)
                else -> instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
            locate(watch, topHalf = true)
            locate(checking(0))
        }
        assertEquals(0, calls.get())
    }
}
