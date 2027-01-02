package org.jarsi.betascout

import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.View
import android.view.ViewGroup
import android.view.inspector.WindowInspector
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.runtime.*
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.platform.*
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.*
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.filters.SdkSuppress
import java.util.Locale
import java.util.UUID
import kotlin.math.roundToInt
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import org.jarsi.betascout.data.betadb.CatalogServer
import org.jarsi.betascout.data.remote.PlayPage
import org.jarsi.betascout.data.remote.Trouble
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.Routes
import org.jarsi.betascout.ui.TabBar
import org.jarsi.betascout.ui.theme.BetaScoutTheme
import androidx.compose.ui.text.TextLayoutResult
import org.jarsi.betascout.ui.account.*
import org.jarsi.betascout.ui.appdetail.*
import org.jarsi.betascout.ui.applist.*
import org.jarsi.betascout.ui.onboarding.*
import org.jarsi.betascout.ui.scan.*
import org.jarsi.betascout.ui.search.*
import org.jarsi.betascout.ui.watchlist.*
import org.jarsi.betascout.work.ScanAttempt
import org.junit.Assert.*
import org.junit.Test

@SdkSuppress(minSdkVersion = 29)
@OptIn(ExperimentalComposeUiApi::class)
class TargetSizeTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val density = instrumentation.targetContext.resources.displayMetrics.density
    private val apps = List(12) {
        val pkg = "org.fixture.a$it"
        AppBetaOverview(InstalledAppInfo(pkg, "App $it", null, 1, null, false, true, 0),
            BetaProgramInfo(pkg, "App $it"), UserBetaStatusInfo(pkg, watching = true))
    }
    private val results = List(6) { SearchRow("org.sample.a$it", "Sample $it", "Developer", StatusBadge.BETA) }

    private fun <T> onUi(name: String, block: () -> T): T {
        val task = FutureTask<T> { block() }
        Handler(Looper.getMainLooper()).post(task)
        return try {
            task.get(5, TimeUnit.SECONDS)
        } catch (_: java.util.concurrent.TimeoutException) {
            task.cancel(false)
            error("$name timed out reading the UI")
        }
    }

    private fun CatalogSurface.nodes(modal: Boolean = false, sheet: Boolean = false): List<SemanticsNode> {
        val all = mutableListOf<SemanticsNode>()
        fun walk(node: SemanticsNode) {
            // Lazy layouts can retain a detached or unplaced item at its
            // previous coordinates. It has no target in this placement.
            if (!node.layoutInfo.isAttached || !node.layoutInfo.isPlaced) return
            all += node
            node.children.forEach(::walk)
        }
        fun visit(view: View) {
            if (!view.isShown) return
            if (view is ViewRootForTest) walk(view.semanticsOwner.unmergedRootSemanticsNode)
            else if (view is ViewGroup) for (i in 0 until view.childCount) visit(view.getChildAt(i))
        }
        val front = WindowInspector.getGlobalWindowViews().singleOrNull {
            it.isShown && it.hasWindowFocus() && (it !== decor) == modal
        } ?: return emptyList()
        visit(front)
        if (sheet) {
            // The full-window dismissal scrim is behind the sheet, outside
            // its pane. Measure the foreground pane including its handle.
            val pane = all.firstOrNull { SemanticsProperties.PaneTitle in it.config } ?: return emptyList()
            all.clear()
            walk(pane)
        }
        return all
    }

    private val SemanticsNode.tag get() = config.getOrNull(SemanticsProperties.TestTag)
    private fun SemanticsNode.label(): String? = tag
        ?: config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text
        ?: config.getOrNull(SemanticsProperties.ContentDescription)?.firstOrNull()
        ?: children.firstNotNullOfOrNull { it.label() }

    private fun SemanticsNode.touch(): Touch? {
        if (SemanticsActions.OnClick !in config && SemanticsActions.OnLongClick !in config &&
            SemanticsActions.SetText !in config) return null
        val ancestors = generateSequence(parent) { it.parent }.toList()
        val layout = boundsInWindow
        val whole = !layout.isEmpty && layout.width + 1 >= size.width && layout.height + 1 >= size.height &&
            ancestors.all { viewport ->
                val box = viewport.boundsInWindow
                val vertical = SemanticsProperties.VerticalScrollAxisRange in viewport.config
                val horizontal = SemanticsProperties.HorizontalScrollAxisRange in viewport.config
                (!vertical || layout.top >= box.top - 1 && layout.bottom <= box.bottom + 1) &&
                    (!horizontal || layout.left >= box.left - 1 && layout.right <= box.right + 1)
            }
        val parents = ancestors.map { it.id }.toSet()
        val name = label() ?: config.getOrNull(SemanticsActions.OnClick)?.label ?: parent?.label() ?: "node $id"
        return Touch(id, name, parents, touchBoundsInRoot, whole)
    }

    // Visit horizontal rails before advancing their enclosing vertical list.
    // Rewind first since an active scan can open in the middle of its list.
    private fun scroll(tree: List<SemanticsNode>, rewind: Boolean): (() -> Boolean)? {
        for (horizontal in listOf(true, false)) {
            val axis = if (horizontal) SemanticsProperties.HorizontalScrollAxisRange
                else SemanticsProperties.VerticalScrollAxisRange
            for (node in tree) {
                val range = node.config.getOrNull(axis) ?: continue
                val action = node.config.getOrNull(SemanticsActions.ScrollBy)?.action ?: continue
                val rect = node.boundsInRoot
                if (rect.isEmpty) continue
                if (rewind && range.value() <= 0f || !rewind && range.value() >= range.maxValue()) continue
                val fraction = if (rewind) -.4f else .4f
                val before = range.value()
                val motion = node.scrollMotion()
                if (if (horizontal) action(rect.width * fraction, 0f) else action(0f, rect.height * fraction)) {
                    var previous: Float? = before
                    return {
                        val now = motion.atRest(range.value())
                        val settled = now != null && now != before && now == previous
                        previous = now
                        settled
                    }
                }
            }
        }
        return null
    }

    private fun CatalogSurface.walk(name: String, modal: Boolean = false, sheet: Boolean = false) {
        hideKeyboard()
        awaitValue("$name missing foreground window") {
            onUi(name) { Unit.takeIf { nodes(modal, sheet).isNotEmpty() } }
        }
        val audit = TouchAudit(name, density)
        val deadline = SystemClock.elapsedRealtime() + 30_000
        for (rewind in listOf(true, false)) {
            while (true) {
                val settled = onUi(name) {
                    val tree = nodes(modal, sheet)
                    check(tree.isNotEmpty()) { "$name lost its foreground window" }
                    if (!rewind) audit.frame(tree.mapNotNull { it.touch() })
                    scroll(tree, rewind)
                }
                if (settled == null) break
                check(SystemClock.elapsedRealtime() < deadline) { "$name did not reach the end of the list" }
                awaitValue("$name scroll did not settle", 3_000) {
                    Unit.takeIf { onUi(name, settled) }
                }
            }
        }
        audit.verify()
    }

    private fun screen(name: String, scale: Float = 1f, body: @Composable () -> Unit) {
        CatalogSurface().show({
            CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                BetaScoutTheme { Box(Modifier.safeDrawingPadding().width(360.dp).fillMaxHeight()) { body() } }
            }
        }) {
            if (name in setOf("tracked app", "tracked watch", "tracked detail")) {
                awaitValue("Missing initial in $name") {
                    onUi(name) { nodes().find { it.config.getOrNull(SemanticsProperties.TestTag) == "initial:T" } }
                }
            }
            walk(name)
        }
    }

    @Test fun introductionTextAndRealChipsAtNarrowWidth() {
        for (locale in listOf(Locale.GERMAN, Locale.forLanguageTag("fi"))) for (scale in listOf(1f, 1.5f)) {
            val config = android.content.res.Configuration(instrumentation.targetContext.resources.configuration)
                .apply { setLocale(locale) }
            val local = instrumentation.targetContext.createConfigurationContext(config)
            val page = mutableIntStateOf(1)
            CatalogSurface().show({
                CompositionLocalProvider(LocalConfiguration provides config, LocalContext provides local,
                    LocalDensity provides Density(density, scale)) {
                    BetaScoutTheme {
                        Box(Modifier.size(360.dp, 640.dp)) {
                            key(page.intValue) {
                                IntroductionPage(IntroductionState(page.intValue, accountKnown = true), true, {}, {})
                            }
                        }
                    }
                }
            }) {
                for (step in 1..4) {
                    val name = "$locale $scale step $step"
                    onUi(name) { page.intValue = step }
                    awaitValue(name) {
                        onUi(name) { nodes().find { it.tag == "intro_primary_$step" } }
                    }
                    walk(name)
                    onUi(name) {
                        val tree = nodes()
                        val sample = tree.single { it.tag == "intro_sample" }
                        assertEquals(1, sample.config[SemanticsProperties.ContentDescription].size)
                        assertTrue(SemanticsActions.OnClick !in sample.config)
                        assertEquals(name, listOf(3, 0, 0, 2)[step - 1], tree.count { it.tag == "status_badge" })
                        for (node in tree) {
                            val layouts = mutableListOf<TextLayoutResult>()
                            node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                            for (layout in layouts) {
                                val text = layout.layoutInput.text.text
                                val info = "$name / $text / ${node.size}"
                                // A reconstructed paragraph may include spare fractional width.
                                // Inspect each visible line against the actual placed text box.
                                for (line in 0 until layout.lineCount) {
                                    assertFalse(info, layout.isLineEllipsized(line))
                                    assertTrue(info, layout.getLineLeft(line) >= -1f)
                                    assertTrue(info, layout.getLineRight(line) <= node.size.width + 1f)
                                    assertTrue(info, layout.getLineTop(line) >= -1f)
                                    assertTrue(info, layout.getLineBottom(line) <= node.size.height + 1f)
                                    val end = layout.getLineEnd(line, visibleEnd = true)
                                    // A compound can wrap at an explicit hyphen.
                                    assertTrue(info, end == text.length || text[end].isWhitespace() ||
                                        text.getOrNull(end - 1) == '-')
                                }
                                assertEquals(info, text.length, layout.getLineEnd(layout.lineCount - 1))
                            }
                        }
                    }
                }
            }
        }
    }

    @Test fun settingsEndsWithInstagramThenSupport() {
        for (scale in listOf(1f, 1.5f)) {
            CatalogSurface().show({
                CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                    BetaScoutTheme { Box(Modifier.width(360.dp)) { AccountScreen(onBack = null) } }
                }
            }) {
                val expected = listOf(R.string.catalog_advanced, R.string.feedback_instagram,
                    R.string.feedback_instagram_desc, R.string.support_title, R.string.support_text,
                    R.string.support_github, R.string.support_coffee, R.string.support_paypal).map { context.getString(it) }
                awaitValue("Settings footer in order") {
                    onUi("footer") {
                        val texts = nodes().flatMap { node ->
                            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                        }
                        Unit.takeIf { texts.filter { it in expected } == expected }
                    }
                }
                walk("Settings footer $scale")
                onUi("expand Advanced once") {
                    val label = nodes().first { node ->
                        node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == expected.first() } == true
                    }
                    val button = generateSequence(label) { it.parent }.first { SemanticsActions.OnClick in it.config }
                    assertTrue(button.config[SemanticsActions.OnClick].action!!.invoke())
                }
                awaitValue("Expanded catalog above footer") {
                    onUi("expanded") {
                        val texts = nodes().flatMap { node ->
                            node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text }
                        }
                        val index = texts.indexOf(context.getString(R.string.catalog_server))
                        Unit.takeIf { index >= 0 && texts.drop(index + 1).filter { it in expected } == expected.drop(1) }
                    }
                }
            }
        }
    }

    @Test fun themeAndTabLabelsMeasureAtTheirOwnCaps() {
        val scales = listOf(1f, 1.3f, 1.5f, 2f)
        CatalogSurface().show({
            Column(Modifier.width(360.dp).consumeWindowInsets(WindowInsets.safeDrawing)) {
                for (scale in scales) {
                    CompositionLocalProvider(LocalDensity provides Density(density, scale)) {
                        BetaScoutTheme {
                            Column(Modifier.testTag("scale:$scale")) {
                                androidx.compose.material3.Text("Sample", Modifier.testTag("body"))
                                TabBar(Routes.SEARCH, {})
                            }
                        }
                    }
                }
            }
        }) {
            awaitValue("Missing scale samples") {
                onUi("scale samples") {
                    val tree = nodes()
                    Unit.takeIf { tree.count { it.tag == "tabs" } == scales.size }
                }
            }
            onUi("measured text") {
                val tree = nodes()
                fun measured(node: SemanticsNode, expected: Float): IntSize {
                    val layouts = mutableListOf<TextLayoutResult>()
                    assertTrue(node.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layouts))
                    val layout = layouts.single()
                    assertEquals(density, layout.layoutInput.density.density)
                    assertEquals(expected, layout.layoutInput.density.fontScale)
                    return layout.size
                }
                val sizes = scales.map { scale ->
                    val group = tree.filter { node ->
                        generateSequence(node.parent) { it.parent }.any { it.tag == "scale:$scale" }
                    }
                    val body = measured(group.single { it.tag == "body" }, minOf(1.5f, scale))
                    val labels = group.filter { it.tag != "body" && SemanticsProperties.Text in it.config }
                    assertEquals(4, labels.size)
                    body to labels.map { measured(it, minOf(1.3f, scale)) }
                }
                assertEquals(sizes[2].first, sizes[3].first)
                assertEquals(sizes[1].second, sizes[3].second)
                assertTrue(sizes[0].first.height < sizes[3].first.height)
            }
        }
    }

    @Test fun onlyWholeTargetsInOnePlacementCanOverlap() {
        val audit = TouchAudit("pages", 1f)
        val first = Touch(1, "first", emptySet(), Rect(0f, 0f, 48f, 48f), true)
        val last = first.copy(id = 2, label = "last")
        audit.frame(listOf(first, last.copy(whole = false)))
        audit.frame(listOf(first.copy(whole = false), last))
        audit.verify()
        audit.frame(listOf(first, last))
        val failure = runCatching { audit.verify() }.exceptionOrNull()
        assertTrue(failure is AssertionError && failure.message.orEmpty().contains("first overlaps last"))
    }

    @Test fun smallTargetFailsWithScreenAndName() {
        assumeDisposableInstall()
        val failure = runCatching {
            screen("negative") {
                Row(horizontalArrangement = Arrangement.spacedBy(4.dp)) {
                    Box(Modifier.testTag("small").size(30.dp).clickable {})
                    Box(Modifier.testTag("next").size(30.dp).clickable {})
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is AssertionError && failure.message.orEmpty().contains("negative / small"))
        assertTrue(failure?.message.orEmpty().contains("small overlaps next"))
    }

    @Test fun zeroWidthButtonFailsWithScreenAndName() {
        assumeDisposableInstall()
        val failure = runCatching {
            screen("overfull") {
                Row(Modifier.width(120.dp)) {
                    Spacer(Modifier.fillMaxWidth())
                    androidx.compose.material3.Button(onClick = {}, modifier = Modifier.testTag("squeezed")) {
                        androidx.compose.material3.Text("Button")
                    }
                }
            }
        }.exceptionOrNull()
        assertTrue(failure is AssertionError && failure.message.orEmpty().contains("overfull / squeezed never seen whole"))
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun onboardingAppsWatchlistAndDetail() {
        screen("empty search") {
            SearchContent(SearchState(loading = false), Locale.US, {}, {})
        }
        for (step in 1..4) for (scale in listOf(1f, 1.5f)) {
            screen("introduction $step at $scale", scale) {
                Box(Modifier.heightIn(max = 640.dp)) {
                    IntroductionPage(IntroductionState(step, accountKnown = true), true, {}, {})
                }
            }
        }
        screen("apps") {
            AppListContent(AppListUiState(apps = apps, openBetas = apps, hasError = true, hasApps = true),
                ScanUiState(needsLogin = true), {}, {}, {}, {}, {}, {}, {})
        }
        screen("watchlist") { WatchlistContent(WatchlistUiState(apps = apps), {}, {}, {}) }
        for (scale in listOf(1f, 2f)) screen("detail", scale) {
            AppDetailContent(AppDetailUiState(overview = apps.first(), signedIn = true),
                apps.first().app.packageName, {}, {}, { _, _ -> }, {}, {}, {}, {})
        }
    }

    private fun atBothSizes(content: @Composable () -> Unit, check: CatalogSurface.(Float) -> Unit) {
        for (system in listOf(1f, 2f)) {
            CatalogSurface().show({
                CompositionLocalProvider(LocalDensity provides Density(density, system)) {
                    BetaScoutTheme(content = content)
                }
            }) { check(minOf(system, 1.5f)) }
        }
    }

    private fun CatalogSurface.checkWindowText(id: Int, expectedScale: Float) {
        val expected = context.getString(id)
        val scale = awaitValue("Missing window text layout for $expected") {
            onUi("window text") {
                val label = nodes(modal = true).firstOrNull {
                    it.config.getOrNull(SemanticsProperties.Text)?.firstOrNull()?.text == expected
                } ?: return@onUi null
                val layouts = mutableListOf<TextLayoutResult>()
                label.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                layouts.firstOrNull()?.layoutInput?.density?.fontScale
            }
        }
        assertEquals(expectedScale, scale)
    }

    @Test fun settingsAndDialogs() {
        CatalogSurface().show({ AccountScreen(onBack = null) }) {
            walk("settings")
            expandAdvanced()
            walk("advanced settings")
        }
        screen("signed-in settings", 2f) {
            Column(Modifier.width(360.dp).verticalScroll(rememberScrollState())) {
                AccountCard(AccountUiState(signedIn = true, email = "fixture@example.org"), false, {}, {})
                ScanStatusCard(ScanUiState(signedIn = true), {}, {}, {})
                FullScanCard(true, {})
                SharePromptCard("https://example.org", {}, {})
                SharingCard("https://example.org", true, {})
            }
        }
        atBothSizes({ AccountCard(AccountUiState(), true, {}, {}) }) { size ->
            walk("expired at $size")
            click(R.string.account_clear_local_data)
            label(R.string.account_clear_confirm)
            checkWindowText(R.string.account_clear_confirm, size)
            walk("cleanup confirmation at $size", modal = true)
        }
        atBothSizes({ CatalogEditor(CatalogServer(), null, false, {}, {}) }) { size ->
            label(R.string.catalog_save)
            checkWindowText(R.string.catalog_save, size)
            walk("server editor at $size", modal = true)
        }
    }

    @Test fun scanAndSummary() {
        val run = ScanAttempt(UUID.randomUUID(), 1L, true, false)
        val targets = apps.map { ScanTarget(it.app.packageName, it.app.label) }
        run.accept(ScanEvent.Admitted, 0)
        run.accept(ScanEvent.Plan(targets), 1)
        val pages = listOf(LiveBetaStatus.OPEN, LiveBetaStatus.FULL, LiveBetaStatus.CLOSED, LiveBetaStatus.NO_PROGRAM)
        pages.forEachIndexed { index, status ->
            run.accept(ScanEvent.Page(targets[index].packageName,
                PageResult.Stored(status, ObservedMembership.NOT_JOINED,
                    listOf(BetaChange.OPENED, BetaChange.FILLED, BetaChange.CLOSED, null)[index])), 2L + index)
        }
        run.accept(ScanEvent.Page(targets[4].packageName, PageResult.Failed), 7)
        run.accept(ScanEvent.Page(targets[5].packageName,
            PageResult.Stored(LiveBetaStatus.UNKNOWN, ObservedMembership.JOINED)), 8)
        run.accept(ScanEvent.Page(targets[6].packageName,
            PageResult.Stored(LiveBetaStatus.UNKNOWN, ObservedMembership.NOT_JOINED)), 9)
        val live = LiveScan(run.token, 1L, true, run.frame.value.project(catalog = mapOf(targets[6].packageName to KnownBetaStatus.UNKNOWN)))
        screen("progress") {
            val state = ScanUiState(signedIn = true, sessionGeneration = 1L, attempt = live)
            Column {
                ScanProgressStrip(state, {}, {})
                ScanStatusCard(state, {}, {}, {})
            }
        }
        screen("scan") { ScanScreen(live, false, false, {}, {}, {}) }
        run.finish(ScanEnd.CANCELLED, 60_000)
        val summary = live.copy(view = run.frame.value.project(
            catalog = mapOf(targets[6].packageName to KnownBetaStatus.UNKNOWN),
        ))
        screen("summary") { ScanScreen(summary, false, false, {}, {}, {}) }
        screen("large summary", 2f) { ScanScreen(summary, false, false, {}, {}, {}) }
        CatalogSurface().show({
            CompositionLocalProvider(LocalDensity provides Density(density, 2f)) {
                BetaScoutTheme {
                    Box(Modifier.width(360.dp).height(312.dp)) { ScanScreen(summary, false, false, {}, {}, {}) }
                }
            }
        }) {
            walk("compact summary")
            click(R.string.scan_filters)
            awaitValue("Compact filters did not open") {
                onUi("filters") { nodes().firstOrNull { it.tag == "filter_ALL" } }
            }
            walk("compact filters")
        }
        val complete = summary.copy(view = ScanFrame(targets, List(targets.size) {
            PageResult.Stored(LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED)
        }, end = ScanEnd.COMPLETE).project())
        screen("completed summary") { ScanScreen(complete, false, false, {}, {}, {}) }
        screen("expired scan") { ScanScreen(null, true, false, {}, {}, {}) }
    }

    @OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
    @Test fun trackedSurfaces() {
        val absent = apps.first().copy(app = UninstalledApp("org.fixture.a0", "Tracked app"),
            trackId = "one", betaProgram = null)
        for (size in listOf(1f, 2f)) {
            for (compact in listOf(false, true)) screen("changes compact=$compact", size) {
                Column(Modifier.verticalScroll(rememberScrollState())) {
                    for (change in BetaChange.entries.filter { it.programme }) {
                        ScanRow(ScanTarget("org.fixture." + change.name, "Tracked app"),
                            null, false, true, compact, change = change, openDetail = {})
                    }
                }
            }
            screen("tracked app", size) {
                AppListContent(AppListUiState(apps = listOf(absent), hasApps = true),
                    ScanUiState(), {}, {}, {}, {}, {}, {}, {})
            }
            screen("tracked watch", size) { WatchlistContent(WatchlistUiState(apps = listOf(absent)), {}, {}, {}) }
            screen("tracked detail", size) {
                AppDetailContent(AppDetailUiState(overview = absent), absent.app.packageName,
                    {}, {}, { _, _ -> }, {}, {}, {}, {})
            }
            screen("tracked result", size) {
                SearchContent(SearchState("test", Matches(tracked = results), false), Locale.US, {}, {})
            }
        }
    }

    @Test fun historyExpandsInPlace() {
        val events = List(6) { BetaEvent(100L - it, if (it == 5) BetaChange.LEFT else BetaChange.OPENED,
            LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED) }
        var shown by mutableStateOf(true)
        var generation by mutableLongStateOf(1L)
        for (n in listOf(5, 6)) atBothSizes({
            val holder = androidx.compose.runtime.saveable.rememberSaveableStateHolder()
            if (shown) holder.SaveableStateProvider("detail") {
                Box(Modifier.width(360.dp)) { History(events.take(n), generation) }
            }
        }) { size ->
            label(R.string.history_title)
            if (n == 6) {
                walk("timeline $n at $size")
                val more = context.getString(R.string.history_all, n)
                val node = await { it.text?.toString() == more }
                val button = generateSequence(node) { it.parent }.first { it.refresh() && it.isClickable }
                assertTrue(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                label(R.string.history_left)
                onUi("dispose timeline") { shown = false }
                awaitValue("History still mounted") { Unit.takeIf { visible(R.string.history_title) == null } }
                onUi("restore timeline") { shown = true }
                label(R.string.history_left)
                onUi("change account") { generation++ }
                await { it.text?.toString() == more }
                assertNull(visible(R.string.history_left))
            } else {
                val labels = onUi("five entries") {
                    nodes().flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }
                }
                assertEquals(5, labels.count { it.contains(context.getString(R.string.history_opened)) })
                assertFalse(context.getString(R.string.history_all, n) in labels)
                assertNull(visible(R.string.history_left))
            }
        }
    }

    @Test fun searchAndSheets() {
        for (size in listOf(1f, 2f)) screen("track confirmation", size) {
            Facts(results.first(), Locale.US, Selection(results.first(), busy = false))
        }
        screen("offer") {
            SearchContent(SearchState("test", loading = false, play = PlayState(false)), Locale.US, {}, {})
        }
        screen("search failure") {
            SearchContent(SearchState("test", Matches(phone = results), false,
                play = PlayState(true, page = PlayPage(trouble = Trouble.OFFLINE))), Locale.US, {}, {})
        }
        for (catalog in listOf(true, false)) {
            val item = results.first().copy(badge = if (catalog) StatusBadge.BETA else null)
            val found = if (catalog) Matches(catalog = listOf(item)) else Matches(play = listOf(item))
            atBothSizes({ SearchContent(SearchState("test", found, false), Locale.US, {}, {}) }) { size ->
                val row = await { item.name in it.text?.toString().orEmpty() }
                val button = generateSequence(row) { it.parent }.first { it.refresh() && it.isClickable }
                assertTrue(button.performAction(android.view.accessibility.AccessibilityNodeInfo.ACTION_CLICK))
                label(R.string.open_play_page)
                checkWindowText(R.string.open_play_page, size)
                walk("sheet catalog=$catalog at $size", modal = true, sheet = true)
            }
        }
    }

    @Test fun resultTitlesAreHeadingsAtSummarySize() {
        CatalogSurface().show({
            CompositionLocalProvider(LocalDensity provides Density(density, 1f)) {
                Column {
                    ResultSection(R.string.search_hint)
                    val matches = Matches(listOf(results[0]), listOf(results[1]), play = listOf(results[2]),
                        tracked = listOf(results[3]))
                    SearchContent(SearchState("test", matches, false), Locale.US, {}, {})
                }
            }
        }) {
            awaitValue("Missing headings") {
                onUi("titles") {
                    val headings = nodes().filter { SemanticsProperties.Heading in it.config }
                    if (headings.size != 5) return@onUi null
                    val heights = headings.map {
                        val layout = mutableListOf<TextLayoutResult>()
                        assertTrue(it.config[SemanticsActions.GetTextLayoutResult].action!!.invoke(layout))
                        layout.single().size.height
                    }
                    assertTrue(heights.drop(1).all { it >= heights.first() })
                    Unit
                }
            }
        }
    }

    @Test fun shortSearchAtDoubleSize() {
        CatalogSurface().show({
            CompositionLocalProvider(LocalDensity provides Density(density, 2f)) {
                BetaScoutTheme {
                    Column(Modifier.width(360.dp).height(312.dp).testTag("window").consumeWindowInsets(WindowInsets.safeDrawing)) {
                        Box(Modifier.weight(1f)) {
                            SearchContent(SearchState("test", Matches(catalog = results), false), Locale.US, {}, {})
                        }
                        TabBar(Routes.SEARCH, {})
                    }
                }
            }
        }) {
            hideKeyboard()
            awaitValue("Missing short search layout") {
                onUi("short search") { Unit.takeIf { nodes().any { it.tag == "window" } } }
            }
            onUi("short search") {
                val tree = nodes()
                val window = tree.single { it.tag == "window" }.boundsInWindow
                val field = tree.single { it.tag == "query" }
                val bar = tree.single { it.tag == "tabs" }
                val rows = tree.filter { it.tag?.startsWith("result:") == true }
                    .sortedBy { it.boundsInWindow.top }.take(3)
                assertEquals(3, rows.size)
                val ordered = listOf(field) + rows + bar
                for (node in ordered) {
                    val rect = node.boundsInWindow
                    assertTrue("Clipped " + node.tag, rect.height + 1 >= node.size.height &&
                        rect.width + 1 >= node.size.width && rect.top >= window.top && rect.bottom <= window.bottom)
                }
                ordered.zipWithNext().forEach { (a, b) ->
                    assertTrue(a.boundsInWindow.bottom <= b.boundsInWindow.top)
                }
            }
            walk("short search and tabs")
        }
    }
}

private data class Touch(
    val id: Int,
    val label: String,
    val ancestors: Set<Int>,
    val area: Rect,
    val whole: Boolean,
)

private class TouchAudit(private val name: String, private val density: Float) {
    private val minimum = (48 * density).roundToInt()
    private val seen = mutableMapOf<Int, String>()
    private val checked = mutableSetOf<Int>()
    private val failures = linkedSetOf<String>()

    fun frame(targets: List<Touch>) {
        for ((i, target) in targets.withIndex()) {
            seen[target.id] = target.label
            if (!target.whole) continue
            val area = target.area
            for (other in targets.drop(i + 1)) {
                if (!other.whole || target.id in other.ancestors || other.id in target.ancestors) continue
                val overlap = area.intersect(other.area)
                if (overlap.width > 1f && overlap.height > 1f) {
                    failures += "$name / " + target.label + " overlaps " + other.label
                }
            }
            checked += target.id
            if (area.width.roundToInt() < minimum || area.height.roundToInt() < minimum) {
                failures += "$name / " + target.label + ": " + area.width / density + " x " + area.height / density + " dp"
            }
        }
    }

    fun verify() {
        for (id in seen.keys - checked) failures += "$name / " + seen[id] + " never seen whole"
        assertTrue(failures.joinToString("\n"), failures.isEmpty())
        assertTrue("$name had no action nodes", checked.isNotEmpty())
    }
}
