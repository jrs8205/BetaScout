package org.jarsi.betascout.ui.applist

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.domain.isRelevantApp

data class AppListUiState(
    val isLoading: Boolean = false,
    val isRefreshing: Boolean = false,
    val hasError: Boolean = false,
    val filters: AppFilters = AppFilters(),
    val selectedTab: AppListTab = AppListTab.AVAILABLE,
    val apps: List<AppBetaOverview> = emptyList(),
    val counts: Map<AppListTab, Int> = emptyMap(),
    /** Joinable-right-now apps for the rail; hidden by the UI while searching. */
    val openBetas: List<AppBetaOverview> = emptyList(),
    /** The phone has at least one listable app, whatever the filters and tab. */
    val hasApps: Boolean = false,
    /** A refresh has run to its end at least once, whatever its outcome. */
    val firstRefreshDone: Boolean = false,
    /** A refresh the user started by hand (a pull, or Retry) is still going;
     *  drives the refresh indicator. State of the work, not of the screen, so a
     *  screen rebuilt mid-refresh shows it too. */
    val isUserRefreshing: Boolean = false,
) {
    /** The landing tab can still be waiting for programs after installed
     *  apps arrive. Later pulls have their own indicator. */
    val showLoading: Boolean
        get() = isLoading || isRefreshing && !hasApps && !firstRefreshDone
}

/** Progress of the installed-app refresh, kept in one value so the list never
 *  sees a half-updated combination of its parts. */
private data class RefreshState(
    val running: Boolean = false,
    val packagesFailed: Boolean = false,
    val catalogFailed: Boolean = false,
    val firstCatalogDone: Boolean = false,
    val firstDone: Boolean = false,
    val byUser: Boolean = false,
)

/** How long a user-started refresh is shown at the least. The installed-app read
 *  often finishes within a frame; without a floor the gesture would get no
 *  visible acknowledgement (and an indicator that never turns on can stick). */
private const val USER_REFRESH_MIN_MS = 600L

private enum class InitialRead { CACHED, AFTER_CATALOG, AFTER_BOTH }

@HiltViewModel
class AppListViewModel @Inject constructor(
    private val repository: AppRepository,
) : ViewModel() {

    private val filters = MutableStateFlow(AppFilters())
    // "Not joined" stays the landing tab: joinable betas are the app's point.
    private val selectedTab = MutableStateFlow(AppListTab.AVAILABLE)
    private val refreshState = MutableStateFlow(RefreshState())

    // A write returning does not mean the existing observer has seen it.
    // Start a fresh query after the catalog, and again if packages finish
    // last. Keep the query's readiness with its rows, even during invalidation.
    @OptIn(ExperimentalCoroutinesApi::class)
    private val appRows = refreshState.map {
        when {
            !it.firstCatalogDone -> InitialRead.CACHED
            !it.firstDone -> InitialRead.AFTER_CATALOG
            else -> InitialRead.AFTER_BOTH
        }
    }.distinctUntilChanged().flatMapLatest { read ->
        repository.observeApps().map { rows ->
            val ready = when (read) {
                InitialRead.CACHED -> false
                InitialRead.AFTER_CATALOG -> rows.isNotEmpty()
                InitialRead.AFTER_BOTH -> true
            }
            rows to ready
        }
    }

    val uiState: StateFlow<AppListUiState> = combine(
        appRows, filters, selectedTab, refreshState,
    ) { (rows, ready), currentFilters, tab, refresh ->
        val filtered = filterApps(rows, currentFilters)
        AppListUiState(
            isLoading = tab == AppListTab.AVAILABLE && !ready && !refresh.catalogFailed &&
                rows.none { it.hasKnownBeta() },
            isRefreshing = refresh.running,
            hasError = refresh.packagesFailed || refresh.catalogFailed,
            firstRefreshDone = refresh.firstDone,
            isUserRefreshing = refresh.byUser,
            filters = currentFilters,
            selectedTab = tab,
            apps = appsForTab(filtered, tab),
            counts = tabCounts(filtered),
            openBetas = openBetas(filtered),
            hasApps = rows.any { it.app.isRelevantApp },
        )
    }.stateIn(
        scope = viewModelScope,
        started = SharingStarted.WhileSubscribed(5_000),
        initialValue = AppListUiState(isLoading = true),
    )

    private var packages: Deferred<Boolean>? = null
    private var catalog: Job? = null

    init {
        refresh()
    }

    fun selectTab(tab: AppListTab) {
        selectedTab.value = tab
    }

    fun refresh() {
        startRefresh()
    }

    /** Init, resume and a gesture can all meet here. Join an active package
     *  read, but a slow catalog must never stand in for a fresh read. */
    private fun startRefresh(): Deferred<Boolean> {
        packages?.takeIf { it.isActive }?.let { return it }
        refreshState.update { it.copy(running = true, packagesFailed = false) }
        if (catalog?.isActive != true) {
            refreshState.update { it.copy(catalogFailed = false) }
            catalog = viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
                val seeded = repository.ensureSeeded()
                refreshState.update { it.copy(catalogFailed = seeded.isFailure, firstCatalogDone = true) }
            }
        }
        return viewModelScope.async {
            val result = repository.refreshApps()
            refreshState.update {
                it.copy(running = false, packagesFailed = result.isFailure, firstDone = true)
            }
            result.isSuccess
        }.also { packages = it }
    }

    /**
     * A pull or Retry. Hand the result of this specific package read to
     * [afterRefresh] as soon as it finishes so a scan can skip its own read.
     * Doing the read here (not leaving it to the scan) keeps the list updating
     * for signed-out and offline users, whose scan never starts.
     *
     * While it runs, [AppListUiState.isUserRefreshing] is up — here, in the view
     * model the work belongs to, so a rotation mid-refresh neither drops the
     * indicator nor lets a second gesture start alongside the first: a call made
     * while one is still going does nothing.
     */
    fun refreshByUser(afterRefresh: ((appsRefreshed: Boolean) -> Unit)? = null) {
        if (refreshState.value.byUser) return
        refreshState.update { it.copy(byUser = true) }
        val read = startRefresh()
        viewModelScope.launch {
            val shownLongEnough = launch { delay(USER_REFRESH_MIN_MS) }
            val refreshed = read.await()
            afterRefresh?.invoke(refreshed)
            shownLongEnough.join()
            refreshState.update { it.copy(byUser = false) }
        }
    }

    fun updateFilters(newFilters: AppFilters) {
        filters.value = newFilters
    }

    /** Closing the search panel drops everything it can set — the query and the
     *  filter chips alike — so the list is never narrowed by a control that is
     *  no longer on screen. */
    fun closeSearch() {
        filters.value = AppFilters()
    }
}
