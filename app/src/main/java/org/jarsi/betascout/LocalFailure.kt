package org.jarsi.betascout

import java.util.Collections
import java.util.IdentityHashMap

private val localDiagnostics = listOf(
    "No space left on device", "Permission denied", "Read-only file system",
    "database is locked", "database or disk is full", "disk I/O error",
)

// A path, account or response may surround an errno. Only ever print the
// fixed phrase from our own list, never a slice of the exception message.
internal fun localFailureText(error: Throwable): String {
    val seen = Collections.newSetFromMap(IdentityHashMap<Throwable, Boolean>())
    var cause = error
    var diagnostic: String? = null
    seen.add(cause)
    while (true) {
        val message = cause.message
        if (message != null) {
            diagnostic = localDiagnostics.firstOrNull { message.contains(it, ignoreCase = true) } ?: diagnostic
        }
        val next = cause.cause ?: break
        if (!seen.add(next)) break
        cause = next
    }
    val type = cause.javaClass.simpleName
    return if (diagnostic == null) type else "$type: $diagnostic"
}
