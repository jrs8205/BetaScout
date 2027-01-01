package org.jarsi.betascout.data.crowd

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jarsi.betascout.data.betadb.CatalogServer
import org.jarsi.betascout.data.remote.CatalogAddress
import org.jarsi.betascout.domain.PlaySession
import org.jarsi.betascout.domain.isPackageName
import org.jarsi.betascout.localFailureText

data class Destination(val server: CatalogServer, val reported: Set<String>)

class DiscoveryReporter(
    private val read: suspend (PlaySession) -> Destination?,
    private val candidates: suspend (String) -> List<String>,
    private val mark: suspend (CatalogServer, Set<String>) -> Unit,
    private val post: suspend (CatalogAddress, List<String>) -> Boolean,
    private val io: CoroutineDispatcher,
    private val installed: (String) -> Boolean = { true },
) {
    private val lock = Mutex()
    @Volatile private var refusals = 0L
    private var unsaved: Pair<CatalogServer, Set<String>>? = null

    suspend fun reportAfterScan(session: PlaySession) {
        val arrival = refusals
        withContext(io) {
            try {
                val visit = read(session)?.server ?: return@withContext
                lock.withLock {
                    if (arrival != refusals) return@withLock
                    try {
                        flushReceipt()
                        val recipient = read(session)?.takeIf { it.server == visit } ?: return@withLock
                        val address = CatalogAddress.parse(visit.base) ?: return@withLock
                        val names = candidates(session.accountKey).asSequence()
                            .filter { it.length <= 150 && isPackageName(it) && it !in recipient.reported }
                            .distinct().sorted().toList()
                        for (chunk in names.chunked(50)) {
                            val batch = chunk.filter(installed)
                            if (batch.isEmpty()) continue
                            if (read(session)?.server != visit) break
                            if (!post(address, batch)) {
                                refusals++
                                break
                            }
                            // The response belongs to this recipient, including when
                            // the user changed settings during the request.
                            unsaved = visit to batch.toSet()
                            withContext(NonCancellable) { flushReceipt() }
                        }
                    } catch (e: Exception) {
                        refusals++
                        throw e
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.d("BetaScout", "discovery report failed: " + localFailureText(e))
            }
        }
    }

    private suspend fun flushReceipt() {
        val (server, names) = unsaved ?: return
        mark(server, names)
        unsaved = null
    }
}
