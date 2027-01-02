package org.jarsi.betascout

import android.view.View
import androidx.activity.compose.setContent
import androidx.lifecycle.Lifecycle
import androidx.test.core.app.ActivityScenario
import android.view.ViewGroup
import androidx.compose.runtime.*
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.AnnotatedString
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.appdetail.*
import org.jarsi.betascout.ui.theme.BetaScoutTheme
import org.junit.Assert.*
import org.junit.Test

internal class SheetRepository : AppRepository {
    val pkg = "org.fixture.missing"
    val row = AppBetaOverview(app = UninstalledApp(pkg, "Fixture"),
        userStatus = UserBetaStatusInfo(pkg, watching = true), trackId = "watch")
    val rows = MutableStateFlow(emptyList<AppBetaOverview>())
    val adds = AtomicInteger()
    val checks = AtomicInteger()
    var result = AddResult.ADDED
    var error: Throwable? = null
    val stop = CompletableDeferred<Result<Unit>>()
    val stopping = CompletableDeferred<Unit>()
    override fun observeApps() = rows
    override suspend fun getApps() = rows.value
    override suspend fun track(pkg: String, hint: String?): AddResult {
        adds.incrementAndGet()
        if (result == AddResult.ADDED) rows.value = listOf(row)
        return result
    }
    override suspend fun refreshSingleBetaStatus(session: PlaySession, packageName: String): Result<Unit> {
        checks.incrementAndGet()
        return error?.let { Result.failure(it) } ?: Result.success(Unit)
    }
    override suspend fun setWatching(packageName: String, watching: Boolean, reminderIntervalDays: Int?): Result<Unit> {
        check(!watching && packageName == pkg)
        stopping.complete(Unit)
        return stop.await().onSuccess { rows.value = emptyList() }
    }
    override suspend fun refreshApps() = Result.success(Unit)
    override val scanRunning = MutableStateFlow(false)
    override suspend fun withScanLock(block: suspend () -> Unit) = error("lock")
    override suspend fun ensureSeeded() = error("catalog")
    override suspend fun setUserState(packageName: String, state: UserBetaState) = error("mark")
    override suspend fun clearAllObservations() = error("clear")
    override suspend fun refreshBetaStatus(session: PlaySession, cap: Int?, force: Boolean,
        onEvent: (ScanEvent) -> Unit) = error("scan")
    override suspend fun setUserNote(packageName: String, note: String?) = error("save")
    override suspend fun markCheckedNow(packageName: String) = error("check")
    override suspend fun markReminded(packageNames: List<String>) = error("remind")
}

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
class TrackingSurfaceTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()

    private fun <T> read(decor: View, block: (List<SemanticsNode>) -> T): T {
        val task = java.util.concurrent.FutureTask {
            val all = mutableListOf<SemanticsNode>()
            fun visit(node: SemanticsNode) {
                all.add(node)
                node.children.forEach(::visit)
            }
            fun collect(view: View) {
                if (view is ViewRootForTest) visit(view.semanticsOwner.unmergedRootSemanticsNode)
                else if (view is ViewGroup) for (i in 0 until view.childCount) collect(view.getChildAt(i))
            }
            collect(decor)
            block(all)
        }
        instrumentation.runOnMainSync(task)
        return task.get()
    }

    private fun detail(test: CatalogSurface.(SheetRepository, AtomicInteger) -> Unit) {
        assumeDisposableInstall()
        val surface = CatalogSurface()
        val repo = SheetRepository()
        val backs = AtomicInteger()
        repo.rows.value = listOf(repo.row)
        val model = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to repo.pkg)), repo, surface.settings)
        try {
            surface.show({
                BetaScoutTheme { AppDetailScreen({ backs.incrementAndGet() }, model) }
            }) {
                label(R.string.stop_tracking)
                test(repo, backs)
            }
        } finally {
            repo.stop.cancel()
            model.viewModelScope.cancel()
        }
    }

    @Test fun absentDetailOnlyLeavesAfterSuccessfulStop() {
        for (ok in listOf(false, true)) detail { repo, backs ->
            val strings = read(decor) { nodes -> nodes.flatMap {
                it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { text -> text.text }
            } }
            assertTrue(repo.pkg + " · " + context.getString(R.string.search_absent) in strings)
            assertFalse(context.getString(R.string.reminder_interval) in strings)
            assertTrue(context.getString(R.string.open_play_page) in strings)
            click(R.string.stop_tracking)
            awaitValue("Stop not admitted") { Unit.takeIf { repo.stopping.isCompleted } }
            assertEquals(0, backs.get())
            repo.stop.complete(if (ok) Result.success(Unit) else Result.failure(Exception("write")))
            if (ok) {
                awaitValue("No Back after Stop") { Unit.takeIf { backs.get() == 1 } }
                instrumentation.waitForIdleSync()
                assertNull(visible(R.string.app_not_found))
                label(R.string.stop_tracking)
            } else {
                label(R.string.tracking_failed)
                assertEquals(0, backs.get())
                label(R.string.stop_tracking)
            }
        }
    }

    @Test fun stoppingNeverOffersWatchOnFullOrClosedHero() {
        assumeDisposableInstall()
        for (status in listOf(LiveBetaStatus.FULL, LiveBetaStatus.CLOSED)) {
            val surface = CatalogSurface()
            val repo = SheetRepository()
            repo.rows.value = listOf(repo.row)
            val model = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to repo.pkg)), repo, surface.settings)
            try {
                surface.show({
                    val state by model.uiState.collectAsState()
                    // Supply the page result independently of the phone's account.
                    val row = state.overview?.copy(observation = BetaObservation("fixture", repo.pkg, status,
                        ObservedMembership.NOT_JOINED, 1))
                    BetaScoutTheme {
                        AppDetailContent(state.copy(overview = row), repo.pkg, {}, {}, model::setWatching, {}, {}, {}, {})
                    }
                }) {
                    fun checkHero() {
                        instrumentation.waitForIdleSync()
                        val text = read(decor) { nodes -> nodes.flatMap {
                            it.config.getOrNull(SemanticsProperties.Text).orEmpty().map { word -> word.text }
                        } }
                        assertTrue(context.getString(R.string.open_beta_page) in text)
                        assertFalse(context.getString(R.string.watch_app) in text)
                    }
                    label(R.string.stop_tracking)
                    checkHero()
                    click(R.string.stop_tracking)
                    awaitValue("Stop admitted") { Unit.takeIf { repo.stopping.isCompleted } }
                    checkHero()
                    repo.stop.complete(Result.success(Unit))
                    awaitValue("Exit requested") { Unit.takeIf { model.stopped.value } }
                    checkHero()
                }
            } finally {
                repo.stop.cancel()
                model.viewModelScope.cancel()
            }
        }
    }

    @Test fun unsavedNoteAndScrollSurviveStopResume() {
        assumeDisposableInstall()
        val surface = CatalogSurface()
        val repo = SheetRepository()
        repo.rows.value = listOf(repo.row.copy(
            app = InstalledAppInfo(repo.pkg, "Fixture", "1.0", 5, null, false, true, 1)))
        val model = AppDetailViewModel(SavedStateHandle(mapOf("packageName" to repo.pkg)), repo, surface.settings)
        try {
            ActivityScenario.launch(MainActivity::class.java).use { scenario ->
                lateinit var host: MainActivity
                lateinit var decor: View
                scenario.onActivity {
                    host = it
                    it.setContent { BetaScoutTheme { AppDetailScreen({}, model) } }
                    decor = it.window.decorView
                }
                surface.label(R.string.watch_app)
                val draft = "unsaved draft"
                read(decor) { nodes ->
                    val edit = nodes.single { SemanticsActions.SetText in it.config }
                    assertTrue(edit.config[SemanticsActions.SetText].action!!.invoke(AnnotatedString(draft)))
                    val column = nodes.first { SemanticsProperties.VerticalScrollAxisRange in it.config }
                    assertTrue(column.config[SemanticsActions.ScrollBy].action!!.invoke(0f, 100000f))
                }
                fun bottom() = read(decor) { nodes ->
                    val scroll = nodes.firstNotNullOfOrNull { it.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange) }
                    val field = nodes.firstOrNull { it.config.getOrNull(SemanticsProperties.EditableText)?.text == draft }
                    if (scroll != null && scroll.value() > 0 && scroll.value() == scroll.maxValue() && field != null)
                        field.boundsInWindow.top else null
                }
                val position = awaitValue("draft at bottom") { bottom() }
                scenario.moveToState(Lifecycle.State.CREATED)
                assertEquals(Lifecycle.State.CREATED, scenario.state)
                scenario.onActivity { assertEquals(Lifecycle.State.CREATED, it.lifecycle.currentState) }
                instrumentation.waitForIdleSync()
                assertFalse("Stopped detail reset to loading", model.uiState.value.isLoading)
                scenario.moveToState(Lifecycle.State.RESUMED)
                scenario.onActivity {
                    assertSame(host, it)
                    assertEquals(Lifecycle.State.RESUMED, it.lifecycle.currentState)
                }
                surface.label(R.string.save_note)
                assertEquals(position, awaitValue("draft lost after resume") { bottom() }, 1f)
            }
        } finally {
            model.viewModelScope.cancel()
        }
    }
}
