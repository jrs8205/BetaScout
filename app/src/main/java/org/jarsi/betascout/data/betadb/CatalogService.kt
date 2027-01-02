package org.jarsi.betascout.data.betadb

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jarsi.betascout.data.remote.CatalogAddress
import org.jarsi.betascout.data.settings.SettingsRepository

data class CatalogChoice(val server: CatalogServer, val pending: Boolean, val sharing: Boolean)

class CatalogService(
    private val settings: SettingsRepository,
    private val provider: CatalogProvider,
    scope: CoroutineScope,
) {
    private val reset = Mutex()
    private val coordinator = CatalogCoordinator(scope) {
        val server = recover()
        provider.refresh(server)
    }
    val status = coordinator.status

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    val snapshots: Flow<CatalogIndex?> = combine(
        provider.revision,
        settings.catalogChoice.map { it?.takeUnless { choice -> choice.pending }?.server }.distinctUntilChanged(),
    ) { revision, server -> revision to server }.mapLatest { (revision, server) ->
        if (server == null) null else provider.snapshot()?.takeIf {
            it.server == server && revision == provider.revision.value
        }
    }

    suspend fun refresh() = coordinator.refresh()

    @androidx.annotation.VisibleForTesting
    internal suspend fun awaitCurrentRefresh() = coordinator.awaitCurrentRefresh()

    /** Worker-only startup finishes a pending replacement without network I/O. */
    suspend fun recover(): CatalogServer = reset.withLock {
        val choice = settings.readCatalog()
        if (choice.pending) {
            provider.reset(choice.server)
            settings.finishReset(choice.server)
        }
        choice.server
    }

    suspend fun save(expected: CatalogServer, text: String) {
        val address = requireNotNull(CatalogAddress.parse(text))
        coordinator.change(
            needed = {
                val old = settings.readCatalog()
                check(old.server == expected)
                old.pending || old.server.base != address.base
            },
            replace = {
                if (expected.base != address.base) settings.changeServer(expected, address)
                recover()
            },
        )
    }
}
