package org.jarsi.betascout.ui.scan

import org.jarsi.betascout.awaitValue
import org.jarsi.betascout.awaitScrollRest
import org.jarsi.betascout.awaitStable
import org.jarsi.betascout.ui.Routes
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import org.jarsi.betascout.finishFixture
import org.jarsi.betascout.withFixture
import org.jarsi.betascout.hideKeyboard
import org.jarsi.betascout.assertKeyboardAbsent
import org.jarsi.betascout.labelBounds
import org.jarsi.betascout.gestureOn
import org.jarsi.betascout.awaitDraw
import org.jarsi.betascout.scrollPage
import org.jarsi.betascout.readFixture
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
import androidx.compose.ui.semantics.SemanticsActions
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
import android.view.KeyEvent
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
    private var lastTouch = "none"

    // Inspect unmerged geometry on the UI thread. Decorative icons need
    // no spoken description or extra accessibility focus for these checks.
    private data class Node(val depth: Int, val text: String?, val tag: String?, val rect: Rect, val clipped: Boolean,
        val selected: Boolean?, val click: (() -> Boolean)?, val state: String?)

    @OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
    private fun nodes(): List<Node> {
        val result = mutableListOf<Node>()
        fun walk(node: SemanticsNode, depth: Int = 0) {
            if (!node.layoutInfo.isAttached || !node.layoutInfo.isPlaced) return
            val bounds = node.boundsInWindow
            val rect = Rect(bounds.left.toInt(), bounds.top.toInt(), bounds.right.toInt(), bounds.bottom.toInt())
            if (!rect.isEmpty) {
                val text = node.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
                val tag = node.config.getOrNull(SemanticsProperties.TestTag)
                result.add(Node(depth, text, tag, rect, node.size.width > rect.width() + 1 || node.size.height > rect.height() + 1,
                    node.config.getOrNull(SemanticsProperties.Selected), node.config.getOrNull(SemanticsActions.OnClick)?.action,
                    node.config.getOrNull(SemanticsProperties.StateDescription)))
            }
            node.children.forEach { walk(it, depth + 1) }
        }
        fun visit(view: View) {
            if (view is ViewRootForTest) walk(view.semanticsOwner.unmergedRootSemanticsNode)
            else if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        readFixture("reading scan layout") { visit(host.window.decorView) }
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
        assertTrue("Scaled content was not placed", ready.await(8, TimeUnit.SECONDS))
        host.awaitDraw("scaled layout")
        return german
    }

    private fun ScanAttempt.asLive() = LiveScan(token, generation, manual, frame.value.project())
    private val longName = "Sample 1 with a deliberately long application name"

    private fun bounds(label: String, topHalf: Boolean = false) = host.labelBounds(topHalf)[label]

    private fun screen(): String {
        val tags = nodes().mapNotNull { it.tag }.distinct()
        return "tags=$tags, last touch=$lastTouch, candidates=${host.labelBounds()}"
    }

    private fun destination(route: String) {
        host.awaitStable("Only $route visible", ::screen) {
            readFixture("destination $route") {
                val shown = nodes().mapNotNull { it.tag }.filter { it.startsWith("destinations:") }
                Unit.takeIf { host.hasWindowFocus() && shown == listOf("destinations:$route") }
            }
        }
    }

    private fun locate(label: String, topHalf: Boolean = false): Rect =
        host.awaitStable("Locate '$label'", ::screen) { bounds(label, topHalf) }

    private fun gesture(x: Int, y: Int, dx: Int = 0, dy: Int = 0) {
        lastTouch = "($x,$y) delta=($dx,$dy)"
        instrumentation.gestureOn(host, x, y, dx, dy)
    }

    private fun touch(name: String, target: Rect) {
        lastTouch = "$name $target"
        instrumentation.gestureOn(host, target.centerX(), target.centerY())
    }

    private fun tap(label: String) {
        touch(label, locate(label))
    }

    private fun enterScan(label: String) {
        tap(label)
        destination(Routes.SCAN)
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
            withFixture({
                try { run.finish(ScanEnd.CANCELLED) } finally { instrumentation.finishFixture(activity) }
            }) {
                host = activity
                app.scanRuns.publish(run, ScanEvent.Admitted, 0)
                val plan = List(80) {
                    ScanTarget(if (it == installedIndex) "com.android.settings" else "app$it", sampleName(it))
                }
                app.scanRuns.publish(run, ScanEvent.Plan(plan), 1)
                // Wait for this specific injection in the real host, before any tap.
                destination(Routes.APPS)
                locate(checking(0))
                check(run)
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

    private fun scrollList(forward: Boolean) = host.scrollPage(forward)

    @Test
    fun showScanOpensTheSameAttemptFromAppsAndWatchlist() = inject(manual = true) {
        val show = context.getString(R.string.scan_show)
        for (watch in listOf(false, true)) {
            if (watch) {
                tapTab("watchlist")
                locate(context.getString(R.string.watchlist_title), topHalf = true)
            }
            locate(checking(0))
            locate(context.getString(R.string.account_scan_cancel))
            enterScan(show)
            locate(context.getString(R.string.scan_title))
            locate("Sample 0")
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            destination(if (watch) Routes.WATCHLIST else Routes.APPS)
            locate(checking(0))
            locate(show)
            if (watch) locate(context.getString(R.string.watchlist_title), topHalf = true)
            else locate(context.getString(R.string.app_name))
        }
        assertEquals(0, calls.get())
    }

    private fun tapTab(route: String) {
        waitForNode { it.tag == "tab:$route" }
        instrumentation.hideKeyboard(host)
        tapNode { it.tag == "tab:$route" }
        destination(route)
    }

    private fun selected(route: String, dismiss: Boolean = true) {
        destination(route)
        waitForNode("selected tab $route") { it.tag == "tab:$route" && it.selected == true }
        if (route == "search") {
            waitForNode { it.tag == "query" }
            if (dismiss) instrumentation.hideKeyboard(host)
        }
    }

    @Test fun settingsScanReturnsAndTabBackGoesToApps() = inject(manual = true) {
        tapTab("account")
        selected("account")
        val show = context.getString(R.string.scan_show)
        host.awaitScrollRest("Settings progress card")
        repeat(5) { if (bounds(show) == null) scrollList(true) }
        val button = waitForNode("Settings Show scan") { it.tag == "progress_show" && !it.clipped }
        val target = locate(show)
        assertTrue("Show scan $target outside ${button.rect}", button.rect.contains(target.centerX(), target.centerY()))
        touch(show, target)
        destination(Routes.SCAN)
        locate("Sample 0")
        tap(context.getString(R.string.back))
        selected("account")
        locate(show)
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        selected("apps")
        locate(context.getString(R.string.app_name))
    }

    @Test fun doubleRowClickOpensOneDetailFromAppsAndWatchlist() {
        assumeDisposableInstall()
        assumeTrue(runBlocking { app.settings.readSessionStanding() } == SessionStanding.SIGNED_OUT)
        val pkg = "com.android.settings"
        val pm = context.packageManager
        val name = pm.getApplicationInfo(pkg, 0).loadLabel(pm).toString()
        // Seed both lists before the host starts observing them. Restore the
        // exact previous mark (including absence) after the host has closed.
        val db = org.jarsi.betascout.di.AppModule.provideDatabase(context)
        withFixture({ db.close() }) {
            val dao = db.userBetaStatusDao()
            val before = runBlocking { dao.get(pkg) }
            withFixture({
                if (before == null) db.openHelper.writableDatabase.execSQL(
                    "DELETE FROM user_beta_status WHERE packageName = ?", arrayOf(pkg),
                ) else runBlocking { dao.upsert(before) }
                assertEquals(before, runBlocking { dao.get(pkg) })
            }) {
                runBlocking { dao.edit(pkg) { it.copy(state = UserBetaState.JOINED, watching = true) } }
                inject {
                    val joined = context.getString(R.string.tab_joined)
                    waitForNode("Joined tab") { it.text?.startsWith("$joined (") == true }
                    readFixture("select Joined") {
                        val tree = nodes()
                        val tab = tree.single { it.text?.startsWith("$joined (") == true }
                        val chip = tree.single { it.click != null && it.rect.contains(tab.rect) }
                        assertTrue(requireNotNull(chip.click)())
                    }
                    doubleRowAndBack(Routes.APPS, name, R.string.status_line_joined, pkg)
                    tapTab(Routes.WATCHLIST)
                    doubleRowAndBack(Routes.WATCHLIST, name, R.string.check_now, pkg)
                }
            }
        }
    }

    private fun doubleRowAndBack(route: String, name: String, marker: Int, pkg: String) {
        selected(route)
        val label = context.getString(marker)
        fun row(): Node? {
            val tree = nodes()
            val matches = tree.filter { node ->
                node.click != null && !node.clipped &&
                    tree.any { it.text == name && node.rect.contains(it.rect) } &&
                    tree.any { it.text == label && node.rect.contains(it.rect) }
            }
            check(matches.size <= 1) { "Ambiguous $route row for $name: ${matches.map { it.rect }}" }
            return matches.singleOrNull()
        }
        val placed = host.awaitStable("$name in $route", ::screen) { row()?.rect }
        readFixture("double row click from $route") {
            val click = requireNotNull(row()?.takeIf { it.rect == placed }?.click) { screen() }
            lastTouch = "double $route row $placed"
            assertTrue(lastTouch, click())
            assertTrue(lastTouch, click())
        }
        destination(Routes.APP_DETAIL)
        waitForNode("detail for $pkg") { it.text?.startsWith("$pkg · ") == true }
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        selected(route)
        host.awaitStable("return to $name in $route", ::screen) { row()?.rect }
    }

    @Test fun doubleDetailArrowReturnsOnlyToSearch() = inject {
        tapTab("search")
        selected("search")
        val fixture = org.jarsi.betascout.CatalogSurface()
        val pkg = "com.android.settings"
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, pkg)
        }
        assertTrue(fixture.await { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
        instrumentation.hideKeyboard(host)
        waitForNode { it.tag == "result:$pkg" }
        tapNode { it.tag == "result:$pkg" }
        destination(Routes.APP_DETAIL)
        waitForNode { it.text?.startsWith("$pkg · ") == true }
        val arrow = locate(context.getString(R.string.back))
        // The departing screen can also cover this point. Resolve the
        // innermost action on the settled detail and invoke it twice atomically.
        readFixture("double detail arrow") {
            val tree = nodes()
            val actions = tree.filter { it.click != null && it.rect.contains(arrow.centerX(), arrow.centerY()) }
            val depth = actions.maxOfOrNull { it.depth }
            lastTouch = "Back $arrow, actions=${actions.map { it.depth to it.rect }}"
            val click = actions.singleOrNull { it.depth == depth }?.click
            check(click != null && tree.any { it.tag == "destinations:${Routes.APP_DETAIL}" }) { screen() }
            assertTrue(lastTouch, click())
            assertTrue(lastTouch, click())
        }
        selected("search")
        fixture.await { it.isEditable && pkg in it.text?.toString().orEmpty() }
    }

    @Test fun searchSurvivesTabsAndBackWithoutReopeningChildren() = inject {
        tapTab("search")
        selected("search")
        val fixture = org.jarsi.betascout.CatalogSurface()
        val args = android.os.Bundle().apply {
            putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "org.fixture")
        }
        assertTrue(fixture.await { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
        fun checkQuery() {
            fixture.await { it.isEditable && "org.fixture" in it.text?.toString().orEmpty() }
            instrumentation.hideKeyboard(host)
        }
        checkQuery()
        tapTab("watchlist")
        selected("watchlist")
        tapTab("search")
        checkQuery()
        gesture(1, height / 2, dx = width / 2)
        selected("apps")
        tapTab("search")
        checkQuery()
        instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        selected("apps")
        locate(context.getString(R.string.app_name))
    }

    @Test
    fun periodicProgressOffersOnlyShowScan() = inject {
        assertNull(bounds(context.getString(R.string.account_scan_cancel)))
        enterScan(context.getString(R.string.scan_show))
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
        enterScan(checking(0))
        locate(context.getString(R.string.scan_title))
        advance(run, 36)
        locate("Sample 36")
        atBottom(36)
        scrollList(false)
        locate(checking(36))
        val visible = host.labelBounds()
        val anchor = (0..35).map(::sampleName).first { it in visible }
        val before = visible.getValue(anchor)
        advance(run, 37)
        locate(checking(37))
        assertEquals(before, locate(anchor))
        scrollList(true)
        if (bounds("Sample 37") == null) scrollList(true)
        locate("Sample 37")
        atBottom(37)
        advance(run, 65)
        locate("Sample 65")
        atBottom(65)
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

    private fun atBottom(index: Int): Rect = awaitValue("Row $index not whole at the bottom") {
        val tree = nodes()
        val list = tree.firstOrNull { it.tag == "scan_list" } ?: return@awaitValue null
        val label = tree.firstOrNull { it.text == sampleName(index) } ?: return@awaitValue null
        tree.firstOrNull { it.tag == "scan_row" && !it.clipped && it.rect.contains(label.rect) &&
            kotlin.math.abs(it.rect.bottom - list.rect.bottom) <= 1 }?.rect
    }

    private fun checkMotion(run: ScanAttempt, start: Int) {
        val stride = atBottom(start).height()
        val anchor = sampleName(start)
        val top = waitForNode { it.text == anchor }.rect.top
        val offsets = mutableListOf<Int?>()
        // Track the previous current row on every drawn frame. It should
        // travel exactly one slot up and remain visible throughout.
        val listener = android.view.ViewTreeObserver.OnPreDrawListener {
            offsets.add(nodes().firstOrNull { it.text == anchor }?.let { top - it.rect.top })
            true
        }
        instrumentation.runOnMainSync { host.window.decorView.viewTreeObserver.addOnPreDrawListener(listener) }
        try {
            advance(run, start + 1)
            atBottom(start + 1)
            host.awaitScrollRest("animation of $anchor")
        } finally {
            instrumentation.runOnMainSync { host.window.decorView.viewTreeObserver.removeOnPreDrawListener(listener) }
        }
        val pixels = offsets.filterNotNull()
        assertEquals("Lost $anchor during motion", offsets.size, pixels.size)
        assertTrue("No intermediate frame: $pixels", pixels.any { it in 2 until stride - 1 })
        assertTrue("Reverse or overshoot: $pixels", pixels.all { it in -1..stride + 1 } &&
            pixels.zipWithNext().all { (a, b) -> b >= a - 1 })
        assertEquals("Travel of $anchor", stride.toFloat(), pixels.last().toFloat(), 1f)
    }

    @Test
    fun lateOpenSkipsIntermediateRowsAndLastPageKeepsItsSlot() = inject { run ->
        advance(run, 60)
        locate(checking(60))
        locate(context.getString(R.string.scan_fraction, 61, 80))
        val crossed = mutableListOf<String>()
        val middle = (20..40).map(::sampleName).toSet()
        val listener = android.view.ViewTreeObserver.OnPreDrawListener {
            for (node in nodes()) node.text?.takeIf { it in middle }?.let { crossed.add(it) }
            true
        }
        instrumentation.runOnMainSync { host.window.decorView.viewTreeObserver.addOnPreDrawListener(listener) }
        try {
            enterScan(context.getString(R.string.scan_show))
            atBottom(60)
            host.awaitDraw("late opening")
        } finally {
            instrumentation.runOnMainSync { host.window.decorView.viewTreeObserver.removeOnPreDrawListener(listener) }
        }
        assertTrue("Scrolled through $crossed", crossed.isEmpty())
        advance(run, 79)
        val before = atBottom(79)
        waitForNode { it.text == context.getString(R.string.scan_fraction, 80, 80) }
        waitForNode { it.state == context.getString(R.string.scan_processed, 79, 80) }
        advance(run, 80)
        waitForNode { it.state == context.getString(R.string.scan_processed, 80, 80) }
        waitForNode { it.text == context.getString(R.string.scan_fraction, 80, 80) }
        assertEquals("Last row moved before the end was known", before, atBottom(79))
        assertNull(run.frame.value.end)
    }

    @Test
    fun emptyPlanShowsNoFractionOnTheCardOrScanScreen() = inject { run ->
        val live = run.asLive().copy(view = ScanFrame(targets = emptyList()).project())
        val german = scaledContent {
            Column(Modifier.width(360.dp)) {
                ScanStatusCard(ScanUiState(signedIn = true, sessionGeneration = run.generation, attempt = live),
                    {}, {}, {})
                ScanScreen(live, false, false, {}, {}, {})
            }
        }
        val tree = nodes()
        assertTrue(tree.any { it.tag == "progress_show" })
        assertTrue(tree.any { it.tag == "scan_action" })
        assertTrue(tree.any { it.text == german.getString(R.string.scan_finishing) })
        assertFalse(tree.any { it.text == german.getString(R.string.scan_fraction, 0, 0) })
        assertFalse(tree.any { it.state == german.getString(R.string.scan_processed, 0, 0) })
    }

    @Test
    fun measurementSampleHasNoRowActionOrLabel() = inject {
        scaledContent {
            ScanRow(ScanTarget("sample", "Measure only"), ScanResult.OPEN, false, false, 128.dp,
                openDetail = null)
        }
        assertFalse(nodes().any { it.tag == "scan_row" || it.click != null })
        assertFalse("Measure only" in host.labelBounds())
    }

    @Test
    fun currentRowFitsAtDoubleSizeInShortWindow() = inject { run ->
        advance(run, 36)
        val live = run.asLive()
        scaledContent {
            Box(Modifier.width(360.dp).height(312.dp).testTag("short_window")) {
                ScanScreen(live, false, false, {}, {}, {})
            }
        }
        val row = atBottom(36)
        assertTrue(waitForNode { it.tag == "short_window" }.rect.contains(row))
        assertTrue(row.bottom <= waitForNode { it.tag == "scan_action" }.rect.top)
    }

    @Test
    fun currentRowFollowsAndPeriodicCancelIsAcceptedOnce() = inject { run ->
        val cancel = context.getString(R.string.account_scan_cancel)
        assertNull(bounds(cancel))
        enterScan(checking(0))
        locate(context.getString(R.string.scan_title))
        waitForNode { it.text == context.getString(R.string.scan_fraction, 1, 80) }
        val firstTop = waitForNode { it.text == "Sample 0" }.rect.top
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

        assertEquals(firstTop, waitForNode { it.text == "Sample 0" }.rect.top)
        for (next in listOf(14, 30, 55, 79)) {
            advance(run, next)
            atBottom(next)
            waitForNode { it.text == context.getString(R.string.scan_fraction, next + 1, 80) }
            val item = locate("Sample $next")
            val previous = locate("Sample ${next - 1}")
            assertTrue(previous.bottom <= item.top)
            assertTrue(item.bottom <= locate(cancel).top)
            if (next == 30) for (step in 30..32) checkMotion(run, step)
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
        destination(Routes.APPS)
        locate(context.getString(R.string.tab_watchlist))
    }

    private fun waitForNode(reason: String = "node", match: (Node) -> Boolean): Node {
        val until = SystemClock.uptimeMillis() + 15_000
        do {
            val candidates = nodes().filter(match)
            check(candidates.size <= 1) {
                "Ambiguous $reason: ${candidates.map { it.text to it.rect }}. ${screen()}"
            }
            candidates.singleOrNull()?.let { return it }
            host.awaitDraw(reason)
        } while (SystemClock.uptimeMillis() < until)
        error("Missing $reason after 15000 ms. ${screen()}")
    }

    private fun tapNode(match: (Node) -> Boolean) {
        val node = waitForNode("tap target", match)
        touch(node.tag ?: node.text.orEmpty(), node.rect)
    }

    private fun openScan() {
        enterScan(context.getString(R.string.scan_show))
        locate(context.getString(R.string.scan_title))
        locate("Sample 0")
    }

    private fun detailAndBack(way: Int, index: Int) {
        host.awaitScrollRest("open Sample $index, return method $way")
        tapNode { it.text == sampleName(index) && !it.clipped }
        destination(Routes.APP_DETAIL)
        waitForNode("detail for Sample $index, return method $way") {
            it.text?.startsWith("com.android.settings · ") == true
        }
        when (way) {
            0 -> tap(context.getString(R.string.back))
            1 -> gesture(1, height / 2, dx = width / 2)
            else -> instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
        }
        destination(Routes.SCAN)
        host.awaitScrollRest("scan after detail, return method $way")
        locate(context.getString(R.string.scan_title))
        awaitValue("Detail still covers the scan") {
            Unit.takeIf { nodes().none { it.text?.startsWith("com.android.settings · ") == true } }
        }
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
    fun postedTapOpensOverWatchlistOnceAndPublicVersionHidesProgress() = inject(manual = true, installedIndex = 0) { run ->
        if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU &&
            context.checkSelfPermission(Manifest.permission.POST_NOTIFICATIONS) != PackageManager.PERMISSION_GRANTED
        ) {
            instrumentation.uiAutomation.grantRuntimePermission(context.packageName, Manifest.permission.POST_NOTIFICATIONS)
        }
        val manager = context.getSystemService(NotificationManager::class.java)
        val watch = context.getString(R.string.watchlist_title)
        tapTab("watchlist")
        locate(watch, topHalf = true)
        val post = requireNotNull(scanPost(true, run.frame.value.project()))
        val info = context.scanForeground(run.workId, post, run.token)
        val tag = "fixture.scan"
        try {
            manager.notify(tag, info.notificationId, info.notification)
            val actual = awaitValue("Missing scan notification $tag", 5_000) {
                manager.activeNotifications.singleOrNull { it.tag == tag }?.notification
            }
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
            destination(Routes.SCAN)
            locate(context.getString(R.string.scan_title))
            locate("Sample 0")
            // The destination is already Scan. Observe the second request
            // being offered and consumed before testing the back stack.
            runBlocking {
                val pending = app.scanRuns.taps.pending
                val offered = async(Dispatchers.Unconfined) { pending.first { it == run.token } }
                tap.send()
                host.awaitStable("second notification consumed", ::screen) {
                    Unit.takeIf { offered.isCompleted && pending.value == null }
                }
            }
            destination(Routes.SCAN)
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            destination(Routes.WATCHLIST)
            locate(watch, topHalf = true)
            locate(checking(0))
            for ((label, route) in listOf(R.string.tab_search to "search", R.string.account_title to "account")) {
                tapTab(route)
                selected(route, dismiss = false)
                val fixture = org.jarsi.betascout.CatalogSurface()
                if (route == "search") fixture.await { it.isEditable && it.isFocused }
                tap.send()
                destination(Routes.SCAN)
                locate(context.getString(R.string.scan_title))
                locate("Sample 0")
                if (route == "search") {
                    awaitValue("Search still present behind the scan") {
                        Unit.takeIf { nodes().none { it.tag == "query" } }
                    }
                    instrumentation.hideKeyboard(host)
                }
                instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                selected(route, dismiss = false)
                val tab = waitForNode { it.tag == "tab:$route" }
                waitForNode("label in $route tab") {
                    it.text == context.getString(label) && tab.rect.contains(it.rect)
                }
                if (route == "search") {
                    awaitValue("Scan still present after Back to Search") {
                        Unit.takeIf { nodes().none { it.tag == "scan_list" } }
                    }
                    host.awaitDraw("Search return")
                    assertFalse("Search refocused on Back", fixture.await { it.isEditable }.isFocused)
                    instrumentation.assertKeyboardAbsent()
                }
            }
            // A notification can also be opened above a detail opened from Scan.
            tap.send()
            destination(Routes.SCAN)
            locate(context.getString(R.string.scan_title))
            publish(run, openPage)
            locate(context.getString(R.string.badge_open))
            tapNode { it.text == sampleName(0) }
            destination(Routes.APP_DETAIL)
            waitForNode("settings detail") { it.text?.startsWith("com.android.settings · ") == true }
            tap.send()
            destination(Routes.SCAN)
            locate(context.getString(R.string.scan_title))
            instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            destination(Routes.APP_DETAIL)
            waitForNode("settings detail") { it.text?.startsWith("com.android.settings · ") == true }
            assertEquals(0, calls.get())
        } finally {
            manager.cancel(tag, info.notificationId)
        }
    }

    @Test
    fun watchlistRetainsItsDestinationForArrowGestureAndButton() = inject {
        val watch = context.getString(R.string.watchlist_title)
        tapTab("watchlist")
        locate(watch, topHalf = true)
        for (way in 0..2) {
            enterScan(checking(0))
            locate(context.getString(R.string.scan_title))
            when (way) {
                0 -> tap(context.getString(R.string.back))
                1 -> gesture(1, height / 2, dx = width / 2)
                else -> instrumentation.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
            }
            destination(Routes.WATCHLIST)
            locate(watch, topHalf = true)
            locate(checking(0))
        }
        assertEquals(0, calls.get())
    }
}
