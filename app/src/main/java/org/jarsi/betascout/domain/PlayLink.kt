package org.jarsi.betascout.domain

import java.net.URI

internal const val INPUT_LIMIT = 4096

// Ordinary titles can contain slashes. Also guard incomplete schemes, encoded
// separators and Play hosts surrounded by prose, quotes or invisible marks.
private val playHost = Regex(
    """(?:^|[\s\p{Z}\p{P}\p{Cf}<>])play\.google\.com""",
    RegexOption.IGNORE_CASE,
)
private val playUrl = Regex("""https://play\.google\.com(?=[/?#]|$)""", RegexOption.IGNORE_CASE)

internal fun localInput(text: String): Boolean = text.length > INPUT_LIMIT ||
    "://" in text || text.contains("%3a%2f%2f", ignoreCase = true) || playHost.containsMatchIn(text)

private fun sharedLink(text: String): String? {
    // Count before extraction, including a second link in the same word.
    val start = playUrl.findAll(text).singleOrNull()?.range?.first ?: return null
    return text.substring(start).takeWhile { !it.isWhitespace() }
        .trimEnd { it in "()<>[]{}«»“”‘’\"'.,!?:;" || it.category == CharCategory.FORMAT }
}

internal fun playPackage(text: String, own: String, shared: Boolean = false): String? {
    if (text.length > INPUT_LIMIT) return null
    val token = if (shared) sharedLink(text) ?: return null else text.trim()
    val uri = try { URI(token) } catch (_: java.net.URISyntaxException) { return null }
    if (!uri.scheme.equals("https", true) || !uri.rawAuthority.equals("play.google.com", true) ||
        uri.rawFragment != null || token.indexOf("://", 8) >= 0) return null
    val args = uri.rawQuery?.split('&').orEmpty()
    if (args.any { '%' in it.substringBefore('=') || ';' in it }) return null
    val ids = args.filter { it.substringBefore('=').equals("id", true) }
    val path = uri.rawPath ?: return null
    val pkg = when {
        path == "/store/apps/details" -> ids.singleOrNull()?.takeIf { it.startsWith("id=") }?.drop(3)
        path.startsWith("/apps/testing/") && ids.isEmpty() -> path.removePrefix("/apps/testing/")
        else -> null
    }
    return pkg?.takeIf { it != own && isPackageName(it) }
}
