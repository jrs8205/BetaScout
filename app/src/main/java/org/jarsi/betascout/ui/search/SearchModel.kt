package org.jarsi.betascout.ui.search

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import java.util.Locale
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.data.betadb.CatalogIndex
import org.jarsi.betascout.data.betadb.CatalogService

internal data class SearchState(
    val query: String = "",
    val matches: Matches = Matches(),
    val loading: Boolean = true,
    val unavailable: Boolean = false,
    val rankedQuery: String = query,
) {
    val noMatches: Boolean get() = query.isNotBlank() && query == rankedQuery &&
        !loading && !unavailable && matches == Matches()
}

@HiltViewModel
internal class SearchModel @Inject constructor(
    repository: AppRepository,
    service: CatalogService,
    @ApplicationContext context: Context,
) : ViewModel() {
    val session = SearchSession(viewModelScope, repository, service.snapshots, context.packageName)
}

@OptIn(ExperimentalCoroutinesApi::class)
internal class SearchSession(
    private val scope: CoroutineScope,
    private val repository: AppRepository,
    private val snapshots: Flow<CatalogIndex?>,
    private val own: String,
    private val worker: CoroutineDispatcher = Dispatchers.Default,
) {
    private val query = MutableStateFlow("")
    private val display = MutableStateFlow(SearchState())
    val state = display.asStateFlow()

    private var tabFocus = false

    fun openedTab() {
        tabFocus = query.value.isEmpty()
    }

    fun takeTabFocus(): Boolean {
        val requested = tabFocus
        tabFocus = false
        return requested
    }

    fun edit(text: String) {
        tabFocus = false
        if (text == query.value) return
        query.value = text
        display.update {
            if (text.isBlank()) it.copy(query = text, matches = Matches(), rankedQuery = text)
            else it.copy(query = text)
        }
    }

    private var visible: Job? = null
    private var lastCatalog = Pair<CatalogIndex?, Boolean>(null, false)
    private data class Local(val index: SearchIndex, val hasCatalog: Boolean, val unavailable: Boolean)

    fun resume(locale: Locale) {
        visible?.cancel()
        visible = scope.launch {
            val finished = MutableStateFlow(false)
            launch {
                repository.ensureSeeded()
                finished.value = true
            }
            val packages = MutableStateFlow<Boolean?>(null)
            launch { packages.value = repository.refreshApps().isSuccess }
            val installed = packages.flatMapLatest { ready ->
                repository.observeApps().map { it to ready }
            }
            // A second seeding pass cannot turn a known absence back into
            // a pending read. A real index always takes effect immediately.
            val catalogs = finished.flatMapLatest { done ->
                snapshots.map { snapshot ->
                    val unavailable = snapshot == null && (done || lastCatalog.second)
                    snapshot to unavailable
                }
            }.onStart { emit(lastCatalog) }.onEach { lastCatalog = it }
            val local = combine(installed, catalogs) { (apps, ready), (snapshot, unavailable) ->
                val index = withContext(worker) { SearchIndex(apps, snapshot, own) }
                Local(index, snapshot != null, unavailable) to ready
            }
            combine(local, query) { (data, ready), words ->
                val found = withContext(worker) { data.index.search(words, locale) }
                SearchState(words, found, !data.hasCatalog && !data.unavailable, ready == false || data.unavailable)
            }.catch { failure ->
                if (failure is CancellationException) throw failure
                emit(SearchState(query.value, loading = false, unavailable = true))
            }.collect { result ->
                if (result.query == query.value) display.value = result
            }
        }
    }

    fun pause() {
        tabFocus = false
        visible?.cancel()
    }
}
