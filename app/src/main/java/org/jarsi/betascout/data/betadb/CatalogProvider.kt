package org.jarsi.betascout.data.betadb

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jarsi.betascout.data.db.BetaProgramDao
import org.jarsi.betascout.data.db.toDomain
import org.jarsi.betascout.data.db.toEntity
import org.jarsi.betascout.data.remote.CatalogAddress
import org.jarsi.betascout.data.remote.DEFAULT_CATALOG
import org.jarsi.betascout.data.remote.Download
import org.jarsi.betascout.domain.BetaProgramInfo
import org.jarsi.betascout.domain.BetaSource

data class CatalogSnapshot(val programs: List<BetaProgramInfo>, val source: BetaSource)

data class CatalogServer(val base: String = DEFAULT_CATALOG, val revision: String = "original") {
    val owner get() = digest("$revision\n$base")
}

data class CatalogIndex(
    val server: CatalogServer,
    val identity: String?,
    val programs: Map<String, BetaProgramInfo>,
    val details: Map<String, CatalogDetails>,
)

enum class CatalogStatus { READY, INCOMPATIBLE, OFFLINE }

/**
 * A download can replace the mirror even if its generation went backwards.
 * An applied record and matching count authorize a conditional request.
 * Local v3 data may restore an empty table. An upgrade can also replace a
 * bundle-only mirror or recover a legacy file ahead of its old watermark.
 */
class CatalogProvider(
    private val dao: BetaProgramDao,
    private val files: CatalogFiles,
    private val seed: () -> String,
    private val fetch: suspend (CatalogAddress, String?) -> Download,
    private val clock: () -> Long,
    private val reader: kotlinx.coroutines.CoroutineDispatcher = Dispatchers.IO,
    private val parse: (String, BetaSource) -> ParsedCatalog? = SlimCatalog::parse,
) {
    // Writers serialize across the fetch. Readers only wait for local work.
    private val updates = Mutex()
    private val local = Mutex()
    private val changes = MutableStateFlow(0L)
    internal val revision = changes.asStateFlow()

    // Called only under local. Readers see the complete mirror after unlock.
    private fun changed() { changes.value++ }
    private var refusedTag: String? = null
    private val bundle by lazy { seed().let { it to digest(it) } }
    private var bundledRows = false
    private var current: CatalogServer? = null
    private var applied: CatalogPair? = null
    private var decoded: ParsedCatalog? = null
    private var retry: Candidate? = null
    private var freshAt: Long? = null

    private data class Candidate(val pair: CatalogPair, val parsed: ParsedCatalog, val received: Long)

    /** Decode a cold snapshot on demand, independently of any network wait. */
    suspend fun snapshot(): CatalogIndex? = withContext(reader) {
        local.withLock {
            val server = current ?: return@withLock null
            val data = decoded ?: when {
                bundledRows -> parse(bundle.first, BetaSource.BUNDLED)
                else -> applied?.let { parse(it.body, BetaSource.REMOTE) }
            }?.also { decoded = it } ?: ParsedCatalog(dao.getAll().map { it.toDomain() }, null)
            if (data.programs.isEmpty()) return@withLock null
            CatalogIndex(server, applied?.id, data.programs.associateBy { it.packageName }, data.details.toMap())
        }
    }

    suspend fun refresh(server: CatalogServer = CatalogServer()): CatalogStatus = updates.withLock {
        val tag = local.withLock {
            prepare(server)
            // Prefer a recoverable server copy. On first launch the same
            // fallback installs the bundle before a potentially slow GET.
            if (dao.count() == 0) fallback(server)
            if (applied != null && freshAt?.let { clock() - it in 0 until 3_600_000L } == true) {
                return CatalogStatus.READY
            }
            refusedTag ?: applied?.tag
        }
        val url = requireNotNull(CatalogAddress.parse(server.base))
        var answer = fetch(url, tag)
        if (answer is Download.Same && tag != null) {
            val returned = answer.tag
            if (returned == null || returned.removePrefix("W/") == tag.removePrefix("W/")) {
                local.withLock {
                    // A refused tag saves bandwidth only. It never certifies
                    // the rows, advances freshness or enters the disk proof.
                    if (refusedTag != null) {
                        fallback(server)
                        return CatalogStatus.INCOMPATIBLE
                    }
                    val pair = checkNotNull(applied)
                    if (dao.count() == 0) restore(pair)
                    if (dao.count() == pair.count) {
                        freshAt = clock()
                        return CatalogStatus.READY
                    }
                    clear(server)
                }
            }
            answer = fetch(url, null)
        }
        local.withLock { applyAnswer(server, answer) }
    }

    private suspend fun prepare(server: CatalogServer) {
        val cold = current != server
        if (cold) {
            clear(server)
            applied = files.cached(server.owner)?.takeIf { files.appliedId() == it.id }
        }
        retry?.let { commit(it) }
        val copy = applied ?: return
        val count = dao.count()
        if (count != copy.count) {
            applied = null
            decoded = null
            refusedTag = null
            changed()
            if (count == 0 && !cold) restore(copy) else freshAt = null
        }
    }

    private suspend fun applyAnswer(server: CatalogServer, answer: Download): CatalogStatus {
        if (answer is Download.Body) {
            refusedTag = null
            val old = applied
            if (old?.body == answer.text && dao.count() == old.count) {
                val rotated = old.copy(tag = answer.tag)
                if (old != rotated) publish(rotated)
                freshAt = clock()
                return CatalogStatus.READY
            }
            val parsed = parse(answer.text, BetaSource.REMOTE)
            if (parsed != null) {
                val pair = CatalogPair(server.owner, parsed.programs.size, answer.tag, answer.text)
                commit(Candidate(pair, parsed, clock()))
                return CatalogStatus.READY
            }
            refusedTag = answer.tag
        }
        fallback(server)
        return if (answer is Download.Missing || answer is Download.Body) CatalogStatus.INCOMPATIBLE
        else CatalogStatus.OFFLINE
    }

    /** The durable reset flag remains set until this transaction has returned. */
    suspend fun reset(server: CatalogServer) = updates.withLock {
        local.withLock {
            clear(server)
            files.forget()
            installBundle()
        }
    }

    private fun clear(server: CatalogServer) {
        changed()
        current = server
        bundledRows = false
        refusedTag = null
        freshAt = null
        decoded = null
        applied = null
        retry = null
    }

    private suspend fun commit(candidate: Candidate) {
        retry = candidate
        mirror(candidate.parsed, BetaSource.REMOTE) {
            publish(candidate.pair)
            freshAt = candidate.received
            retry = null
        }
    }

    private fun publish(pair: CatalogPair) {
        applied = pair
        files.record(pair.id)
        files.publish(pair.encode())
        files.retireLegacy()
    }

    private suspend fun mirror(catalog: ParsedCatalog, source: BetaSource, confirm: () -> Unit) {
        files.begin()
        BetaSeeder(
            readCatalog = { CatalogSnapshot(catalog.programs, source) },
            markApplied = {
                bundledRows = false
                decoded = catalog
                confirm()
                changed()
            },
            dao = dao,
        ).seed()
    }

    private suspend fun restore(pair: CatalogPair): Boolean {
        val parsed = parse(pair.body, BetaSource.REMOTE) ?: return false
        if (parsed.programs.size != pair.count) return false
        mirror(parsed, BetaSource.REMOTE) { publish(pair) }
        return true
    }

    private suspend fun fallback(server: CatalogServer) {
        val size = dao.count()
        val empty = size == 0
        if (empty) {
            val saved = applied ?: files.cached(server.owner)
            if (saved != null && restore(saved)) return
        }
        if (server == CatalogServer()) {
            val legacy = files.legacy(empty)?.let {
                try { BetaSeedParser.parseCatalog(it, BetaSource.REMOTE) }
                catch (_: IllegalArgumentException) { null }
            }
            val floor = files.legacyFloor()
            if (legacy != null && legacy.programs.isNotEmpty() &&
                (empty || (floor != null && (legacy.generatedAt ?: -1) >= floor))
            ) {
                mirror(legacy, BetaSource.REMOTE) { files.record("legacy") }
                return
            }
        }
        if (!empty && dao.hasRemote()) return
        if (!empty && files.appliedId() == bundleId(size)) {
            if (!bundledRows) changed()
            bundledRows = true
            return
        }
        installBundle()
    }

    private fun bundleId(size: Int) = "seed:$size:${bundle.second}"

    private suspend fun installBundle() {
        val bundled = checkNotNull(parse(bundle.first, BetaSource.BUNDLED))
        files.begin()
        dao.replaceAll(bundled.programs.map { it.toEntity() })
        bundledRows = true
        changed()
        decoded = bundled
        files.record(bundleId(bundled.programs.size))
    }
}
