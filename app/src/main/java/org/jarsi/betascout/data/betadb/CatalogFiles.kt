package org.jarsi.betascout.data.betadb

import java.io.File
import java.security.MessageDigest
import kotlinx.coroutines.CancellationException
import org.jarsi.betascout.data.remote.MAX_BYTES
import org.jarsi.betascout.data.remote.boundedBytes
import org.jarsi.betascout.data.remote.validTag
import org.jarsi.betascout.localFailureText

internal fun digest(text: String): String =
    MessageDigest.getInstance("SHA-256").digest(text.toByteArray()).joinToString("") {
        ((it.toInt() and 255) + 256).toString(16).substring(1)
    }

/** The checksum covers the owner, validator and exact body. Checking the envelope
 * on restart needs neither a JSON parse nor a read of all the database rows. */
internal data class CatalogPair(val owner: String, val count: Int, val tag: String?, val body: String) {
    private val payload get() = "$owner\n$count\n${tag.orEmpty()}\n$body"
    val id by lazy { digest(payload) }
    fun encode() = "$id\n$payload"

    companion object {
        fun decode(text: String, owner: String): CatalogPair? {
            val parts = text.split('\n', limit = 5)
            if (parts.size != 5 || parts[1] != owner) return null
            val count = parts[2].toIntOrNull()?.takeIf { it > 0 } ?: return null
            val tag = parts[3].ifEmpty { null }
            if (validTag(tag) != tag) return null
            return CatalogPair(owner, count, tag, parts[4]).takeIf { it.id == parts[0] }
        }
    }
}

class CatalogFiles(
    directory: File,
    oldDirectory: File,
    private val write: (File, String) -> Unit = { f, value -> f.writeTextAtomically(value) },
    private val remove: (File) -> Boolean = File::delete,
    private val read: (File, Int) -> String = { file, limit ->
        file.inputStream().use { it.boundedBytes(limit) }.decodeToString(throwOnInvalidSequence = true)
    },
    private val log: (String) -> Unit = { android.util.Log.d("BetaScout", it) },
) {
    private val state = File(directory, "catalog.state")
    private val pair = File(directory, "catalog.pair")
    private val old = File(oldDirectory, "catalog_cache.json")
    private val floor = File(directory, "catalog_applied_version")

    private fun <T> attempt(operation: String, block: () -> T): T? = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log(operation + " failed: " + localFailureText(e))
        null
    }

    private fun discard(file: File): Boolean = attempt("catalog removal") {
        check(remove(file) || !file.exists())
        true
    } == true

    internal fun readState() = attempt("catalog state read") { read(state, 128) }
    internal fun appliedId() = if (state.exists()) readState() else null
    internal fun record(id: String) = attempt("catalog state write") { write(state, id) } != null
    internal fun cached(owner: String) = if (pair.exists()) attempt("catalog read") {
        CatalogPair.decode(read(pair, MAX_BYTES + 1024), owner)
    } else null

    internal fun publish(text: String) {
        if (attempt("catalog write") { write(pair, text) } == null) discard(pair)
    }

    internal fun legacy(empty: Boolean): String? = if (
        old.exists() && !pair.exists() && (!state.exists() || appliedId()?.let {
            it.startsWith("seed:") || (empty && (it == "legacy" || it == "pending"))
        } == true)
    ) {
        attempt("legacy catalog read") { read(old, MAX_BYTES) }
    } else null

    internal fun legacyFloor(): Long? = if (!floor.exists()) null else attempt("legacy state read") {
        read(floor, 64).trim().toLongOrNull()?.takeIf { it >= 0 }
    }

    internal fun retireLegacy() {
        if (old.exists()) discard(old)
        if (floor.exists()) discard(floor)
    }

    // If even a tiny marker will not fit, invalidate the old proof by removal.
    internal fun begin() {
        if (!record("pending")) {
            // Either half missing is enough. Never leave a complete old
            // proof in place over a different, possibly equal-size mirror.
            check(!old.exists() || !floor.exists() || discard(old) || discard(floor))
            check(!state.exists() || !pair.exists() || discard(state) || discard(pair))
        }
    }

    internal fun forget() {
        retireLegacy()
        if (pair.exists()) discard(pair)
        if (state.exists()) discard(state)
    }
}
