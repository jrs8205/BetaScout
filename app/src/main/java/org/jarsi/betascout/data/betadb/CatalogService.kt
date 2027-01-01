package org.jarsi.betascout.data.betadb

import kotlinx.coroutines.CoroutineScope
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

    suspend fun refresh() = coordinator.refresh()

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
