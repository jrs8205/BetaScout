package org.jarsi.betascout.ui.applist

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.setMain
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.domain.BetaProgramInfo
import org.jarsi.betascout.domain.DataError
import org.jarsi.betascout.domain.InstalledAppInfo
import org.jarsi.betascout.domain.PlaySession
import org.jarsi.betascout.domain.ScanEvent
import org.jarsi.betascout.domain.ScanProgress
import org.jarsi.betascout.domain.ScanSummary
import org.jarsi.betascout.domain.UserBetaState
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/** The package read and the catalog can be held separately. */
private class FakeAppRepository : AppRepository {
    var ensureSeededCalls = 0
    var refreshAppsCalls = 0
    var seedGate: CompletableDeferred<Unit>? = null
    var seedResult: Result<Unit> = Result.success(Unit)
    var gate: CompletableDeferred<Unit>? = null
    private val observed = MutableStateFlow<List<AppBetaOverview>>(emptyList())
    var rows: List<AppBetaOverview>
        get() = observed.value
        set(value) { observed.value = value }

    // A new query can be held after the write has returned, while an
    // existing observer still has the previous rows.
    var queryGate: CompletableDeferred<Unit>? = null
    override fun observeApps(): Flow<List<AppBetaOverview>> = flow {
        queryGate?.await()
        emitAll(observed)
    }
    override suspend fun getApps(): List<AppBetaOverview> = emptyList()
    override val scanRunning: StateFlow<Boolean> = MutableStateFlow(false)
    override suspend fun withScanLock(block: suspend () -> Unit) = block()

    override suspend fun ensureSeeded(): Result<Unit> {
        ensureSeededCalls++
        seedGate?.await()
        return seedResult
    }

    var refreshAppsResult: Result<Unit> = Result.success(Unit)

    override suspend fun refreshApps(): Result<Unit> {
        refreshAppsCalls++
        gate?.await()
        return refreshAppsResult
    }

    override suspend fun setUserState(packageName: String, state: UserBetaState) =
        Result.success(Unit)

    override suspend fun clearAllObservations() = Result.success(Unit)

    override suspend fun refreshBetaStatus(
        session: PlaySession,
        cap: Int?,
        force: Boolean,
        onEvent: (ScanEvent) -> Unit,
        onProgress: suspend (ScanProgress) -> Unit,
    ): Result<ScanSummary> = throw UnsupportedOperationException()

    override suspend fun refreshSingleBetaStatus(session: PlaySession, packageName: String) =
        Result.success(Unit)

    override suspend fun setWatching(
        packageName: String,
        watching: Boolean,
        reminderIntervalDays: Int?,
    ) = Result.success(Unit)

    override suspend fun setUserNote(packageName: String, note: String?) = Result.success(Unit)

    override suspend fun markCheckedNow(packageName: String) = Result.success(Unit)

    override suspend fun markReminded(packageNames: List<String>) = Result.success(Unit)
}

@OptIn(ExperimentalCoroutinesApi::class)
class AppListViewModelTest {

    @After
    fun tearDown() {
        Dispatchers.resetMain()
    }

    @Test
    fun `a refresh started while one is in flight is dropped, not run in parallel`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        repository.gate = CompletableDeferred()
        val viewModel = AppListViewModel(repository)

        // The screen's resume effect calls refresh() while the init-time refresh
        // is still inside ensureSeeded.
        viewModel.refresh()
        viewModel.refresh()
        repository.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(1, repository.ensureSeededCalls)
        assertEquals(1, repository.refreshAppsCalls)
    }

    @Test
    fun `a refresh after the previous one finished runs normally`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        val viewModel = AppListViewModel(repository)
        advanceUntilIdle()

        viewModel.refresh()
        advanceUntilIdle()

        assertEquals(2, repository.ensureSeededCalls)
    }

    @Test
    fun `an empty tab keeps its empty state while a refresh runs`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        // One app with no beta: the landing "Not joined" tab has nothing to list.
        repository.rows = listOf(
            AppBetaOverview(
                InstalledAppInfo("com.example", "Example", "1.0", 1L, null, false, true, 0L),
            ),
        )
        repository.gate = CompletableDeferred()
        val viewModel = AppListViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect { } }
        runCurrent()

        val state = viewModel.uiState.value
        assertTrue(state.isRefreshing)
        assertTrue(state.apps.isEmpty())
        // A pull on an empty tab already shows the pull indicator; a second,
        // full-area spinner replacing the empty text would be noise.
        assertFalse(state.showLoading)

        repository.gate!!.complete(Unit)
    }

    @Test
    fun `the first refresh, before any app is known, shows the loading state`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        repository.gate = CompletableDeferred()
        val viewModel = AppListViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect { } }
        runCurrent()

        assertTrue(viewModel.uiState.value.showLoading)

        repository.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.showLoading)
    }

    @Test
    fun `a pull after a failed first load shows no second, full-area spinner`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        // The first package read fails and the database has no app to show.
        repository.refreshAppsResult = Result.failure(DataError.Scan(RuntimeException("boom")))
        val viewModel = AppListViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()
        assertTrue(viewModel.uiState.value.hasError)
        assertFalse(viewModel.uiState.value.hasApps)
        assertFalse(viewModel.uiState.value.showLoading)

        // The user pulls; the refresh is held in flight.
        repository.gate = CompletableDeferred()
        viewModel.refresh()
        runCurrent()

        assertTrue(viewModel.uiState.value.isRefreshing)
        // The pull brings its own indicator. Only the very first load, before
        // anything was ever attempted, may take over the whole list area.
        assertFalse(viewModel.uiState.value.showLoading)

        repository.gate!!.complete(Unit)
    }

    @Test
    fun `a refresh the user started stays marked for as long as it runs`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        val viewModel = AppListViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isUserRefreshing)

        repository.gate = CompletableDeferred()
        viewModel.refreshByUser()
        runCurrent()

        // The mark belongs to the work, and the work lives here: a screen that
        // is rebuilt mid-refresh (rotation) reads the same state and keeps its
        // indicator, instead of looking idle and inviting a second pull.
        assertTrue(viewModel.uiState.value.isUserRefreshing)
        advanceTimeBy(5_000)
        runCurrent()
        assertTrue(viewModel.uiState.value.isUserRefreshing)

        repository.gate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(viewModel.uiState.value.isUserRefreshing)
    }

    @Test
    fun `a refresh that finishes at once is still shown for a moment`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        val viewModel = AppListViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()

        viewModel.refreshByUser()
        runCurrent()

        // The read is over within the same dispatch; without a floor the
        // gesture would get no visible acknowledgement.
        assertFalse(viewModel.uiState.value.isRefreshing)
        assertTrue(viewModel.uiState.value.isUserRefreshing)
        advanceTimeBy(599)
        runCurrent()
        assertTrue(viewModel.uiState.value.isUserRefreshing)
        advanceTimeBy(2)
        runCurrent()
        assertFalse(viewModel.uiState.value.isUserRefreshing)
    }

    @Test
    fun `a second pull while the first is still running starts nothing`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        val viewModel = AppListViewModel(repository)
        advanceUntilIdle()

        repository.gate = CompletableDeferred()
        var first: Boolean? = null
        var second: Boolean? = null
        viewModel.refreshByUser { first = it }
        runCurrent()
        viewModel.refreshByUser { second = it }
        runCurrent()

        repository.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(true, first)
        // No second read and no second scan request.
        assertNull(second)
        assertEquals(2, repository.refreshAppsCalls)
    }

    @Test
    fun `a pull reads the packages once and hands over only after that`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        val viewModel = AppListViewModel(repository)
        advanceUntilIdle()
        assertEquals(1, repository.refreshAppsCalls)

        repository.gate = CompletableDeferred()
        var handedOver: Boolean? = null
        viewModel.refreshByUser { appsRefreshed -> handedOver = appsRefreshed }
        runCurrent()

        // The scan must not start while the package read is still running: it
        // is told the list is fresh and skips its own read.
        assertNull(handedOver)

        repository.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(true, handedOver)
        assertEquals(2, repository.refreshAppsCalls)
    }

    @Test
    fun `a pull during a refresh already in flight joins it instead of reading again`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        repository.gate = CompletableDeferred()
        // The init-time (or resume) refresh is in flight when the user pulls.
        val viewModel = AppListViewModel(repository)
        runCurrent()

        var handedOver: Boolean? = null
        viewModel.refreshByUser { appsRefreshed -> handedOver = appsRefreshed }
        runCurrent()
        assertNull(handedOver)

        repository.gate!!.complete(Unit)
        advanceUntilIdle()

        assertEquals(true, handedOver)
        assertEquals(1, repository.ensureSeededCalls)
        assertEquals(1, repository.refreshAppsCalls)
    }

    @Test
    fun `a pull whose package read failed says so, so the scan reads for itself`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        val viewModel = AppListViewModel(repository)
        advanceUntilIdle()

        repository.refreshAppsResult = Result.failure(DataError.Scan(RuntimeException("boom")))
        var handedOver: Boolean? = null
        viewModel.refreshByUser { appsRefreshed -> handedOver = appsRefreshed }
        advanceUntilIdle()

        assertEquals(false, handedOver)
    }

    @Test
    fun `closing the search drops every filter the search panel can set`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        // A user app and a launchable system app, neither with a beta.
        repository.rows = listOf(
            AppBetaOverview(
                InstalledAppInfo("com.example", "Example", "1.0", 1L, null, false, true, 0L),
            ),
            AppBetaOverview(
                InstalledAppInfo("com.android.chrome", "Chrome", "1.0", 1L, null, true, true, 0L),
            ),
        )
        val viewModel = AppListViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect { } }
        viewModel.selectTab(AppListTab.ALL)
        viewModel.updateFilters(AppFilters(query = "chr", onlySystem = true))
        advanceUntilIdle()
        assertEquals(1, viewModel.uiState.value.apps.size)

        viewModel.closeSearch()
        advanceUntilIdle()

        // The "only system apps" chip lives inside the search panel; left on
        // after closing, it would filter the list with no visible control.
        assertEquals(AppFilters(), viewModel.uiState.value.filters)
        assertEquals(2, viewModel.uiState.value.apps.size)
    }

    @Test
    fun `the All tab lists every app and the landing tab only joinable ones`() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository()
        repository.rows = listOf(
            AppBetaOverview(
                InstalledAppInfo("com.example", "Example", "1.0", 1L, null, false, true, 0L),
            ),
        )
        val viewModel = AppListViewModel(repository)
        backgroundScope.launch { viewModel.uiState.collect { } }
        advanceUntilIdle()

        assertEquals(AppListTab.AVAILABLE, viewModel.uiState.value.selectedTab)
        assertTrue(viewModel.uiState.value.apps.isEmpty())

        viewModel.selectTab(AppListTab.ALL)
        advanceUntilIdle()

        assertEquals(listOf("com.example"), viewModel.uiState.value.apps.map { it.app.packageName })
        assertEquals(1, viewModel.uiState.value.counts[AppListTab.ALL])
    }

    @Test
    fun pullJoinsOnlyPackagesAndLateCatalogErrorStillShows() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository().apply {
            seedGate = CompletableDeferred()
            gate = CompletableDeferred()
            seedResult = Result.failure(IllegalStateException())
        }
        val model = AppListViewModel(repository)
        backgroundScope.launch { model.uiState.collect {} }
        runCurrent()
        val results = mutableListOf<Boolean>()
        model.refreshByUser { results += it }
        runCurrent()
        assertTrue(results.isEmpty())
        repository.gate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(true), results)
        assertEquals(1, repository.refreshAppsCalls)
        assertTrue(model.uiState.value.isUserRefreshing)
        advanceTimeBy(600)
        runCurrent()
        assertFalse(model.uiState.value.isUserRefreshing)
        assertFalse(model.uiState.value.hasError)
        repository.seedGate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(model.uiState.value.hasError)
        assertEquals(listOf(true), results)
    }

    @Test
    fun pullAfterInitReadGetsItsOwnFailureWhileTheCatalogIsStillPending() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository().apply { seedGate = CompletableDeferred() }
        val model = AppListViewModel(repository)
        backgroundScope.launch { model.uiState.collect {} }
        runCurrent()
        repository.refreshAppsResult = Result.failure(IllegalStateException())
        val results = mutableListOf<Boolean>()
        model.refreshByUser { results += it }
        runCurrent()
        assertEquals(listOf(false), results)
        assertEquals(2, repository.refreshAppsCalls)
        assertEquals(1, repository.ensureSeededCalls)
        repository.seedGate!!.complete(Unit)
        advanceUntilIdle()
        assertTrue(model.uiState.value.hasError)
        assertEquals(listOf(false), results)
    }

    private val installed = AppBetaOverview(
        InstalledAppInfo("example.app", "Example", "1", 1L, null, false, true, 0L),
    )

    @Test
    fun firstCatalogSuccessEndsLoadingEvenWithoutMatches() = checkFirstCatalog(Result.success(Unit))

    @Test
    fun firstCatalogFailureEndsLoadingAndShowsError() = checkFirstCatalog(Result.failure(java.io.IOException()))

    private fun checkFirstCatalog(result: Result<Unit>) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository().apply {
            rows = listOf(installed)
            seedGate = CompletableDeferred()
            seedResult = result
        }
        val model = AppListViewModel(repository)
        backgroundScope.launch { model.uiState.collect {} }
        runCurrent()
        assertTrue(model.uiState.value.firstRefreshDone)
        assertTrue(model.uiState.value.showLoading)
        repository.seedGate!!.complete(Unit)
        advanceUntilIdle()
        assertFalse(model.uiState.value.showLoading)
        assertEquals(result.isFailure, model.uiState.value.hasError)

        repository.seedGate = CompletableDeferred()
        model.refreshByUser()
        runCurrent()
        assertFalse(model.uiState.value.showLoading)
        repository.seedGate!!.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun knownProgramsAreVisibleDuringTheFirstCatalogAttempt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository().apply {
            rows = listOf(installed)
            seedGate = CompletableDeferred()
        }
        val model = AppListViewModel(repository)
        backgroundScope.launch { model.uiState.collect {} }
        runCurrent()
        assertTrue(model.uiState.value.showLoading)
        model.selectTab(AppListTab.ALL)
        runCurrent()
        assertFalse(model.uiState.value.showLoading)
        repository.rows = listOf(installed.copy(betaProgram = BetaProgramInfo("example.app", "Example")))
        model.selectTab(AppListTab.AVAILABLE)
        runCurrent()
        assertFalse(model.uiState.value.showLoading)
        val cached = AppListViewModel(repository)
        backgroundScope.launch { cached.uiState.collect {} }
        runCurrent()
        assertFalse(cached.uiState.value.showLoading)
        repository.seedGate!!.complete(Unit)
        advanceUntilIdle()
    }

    @Test
    fun catalogReturnsBeforeProgramsReachTheLandingTab() = checkDelayedRows(catalogLast = true)

    @Test
    fun packagesReturnBeforeInstalledRowsReachTheLandingTab() = checkDelayedRows(catalogLast = false)

    private fun checkDelayedRows(catalogLast: Boolean) = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val repository = FakeAppRepository().apply {
            if (catalogLast) {
                rows = listOf(installed)
                seedGate = CompletableDeferred()
            } else {
                gate = CompletableDeferred()
            }
        }
        val model = AppListViewModel(repository)
        val states = mutableListOf<AppListUiState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            model.uiState.collect { states += it }
        }
        runCurrent()
        assertTrue(states.last().showLoading)
        assertEquals(catalogLast, states.last().hasApps)

        repository.queryGate = CompletableDeferred()
        (repository.seedGate ?: repository.gate)!!.complete(Unit)
        runCurrent()
        assertTrue(states.last().firstRefreshDone)

        val match = installed.copy(betaProgram = BetaProgramInfo("example.app", "Example"))
        repository.rows = listOf(match)
        repository.queryGate!!.complete(Unit)
        runCurrent()
        assertEquals(listOf(match), states.last().apps)
        assertFalse(states.last().showLoading)
        assertTrue("Empty state before the first match: $states", states.none {
            !it.showLoading && it.apps.isEmpty()
        })
    }
}
