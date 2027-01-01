package org.jarsi.betascout.data.remote

import java.net.CookieHandler
import java.net.HttpURLConnection
import java.net.URI
import java.net.URISyntaxException
import java.net.URL
import java.io.ByteArrayOutputStream
import java.io.InputStream
import java.util.zip.GZIPInputStream
import org.jarsi.betascout.domain.isPackageName
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull

const val DEFAULT_CATALOG = "https://betascout-catalog.jarsi.workers.dev"
internal const val MAX_BYTES = 4 * 1024 * 1024

enum class AddressError { LENGTH, HTTPS, HOST, USER, QUERY, FRAGMENT, PORT, PATH }

class CatalogAddress private constructor(val base: String) {
    companion object {
        fun parse(input: String): CatalogAddress? {
            if (error(input) != null) return null
            val uri = URI(input.trim(' '))
            val port = if (uri.port in listOf(-1, 443)) "" else ":${uri.port}"
            return CatalogAddress("https://${uri.host.lowercase()}$port${uri.rawPath.trimEnd('/')}")
        }

        fun error(input: String): AddressError? {
            if (input.length > 2048) return AddressError.LENGTH
            val text = input.trim(' ')
            if (!text.startsWith("https://", true)) return AddressError.HTTPS
            val authorityEnd = text.indexOfAny(charArrayOf('/', '?', '#'), startIndex = 8)
                .takeIf { it >= 0 } ?: text.length
            if (authorityEnd == 8) return AddressError.HOST
            val uri = try { URI(text) } catch (e: URISyntaxException) {
                return if (e.index < authorityEnd) AddressError.HOST else AddressError.PATH
            }
            if (uri.rawQuery != null) return AddressError.QUERY
            if (uri.rawFragment != null) return AddressError.FRAGMENT
            val authority = uri.rawAuthority ?: return AddressError.HOST
            if ('@' in authority) return AddressError.USER
            val tail = authority.substringAfterLast(']')
            if (':' in tail && uri.port !in 1..65535) return AddressError.PORT
            if (uri.host.isNullOrBlank() || '%' in authority) return AddressError.HOST
            val path = uri.path
            if (path.any { it.isISOControl() || it == '\\' || it == '\uFFFD' } ||
                path.split('/').any { it == "." || it == ".." } ||
                uri.rawPath.contains("%2f", ignoreCase = true)
            ) return AddressError.PATH
            return null
        }
    }
}

sealed interface Download {
    data class Body(val text: String, val tag: String?) : Download
    data class Same(val tag: String?) : Download
    data object Missing : Download
    data object Failed : Download
}

class CatalogTransport(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val deadlineMs: Long = 30_000,
    private val ambientCookies: () -> Boolean = { CookieHandler.getDefault() != null },
) {
    suspend fun fetch(address: CatalogAddress, tag: String?): Download =
        request<Download>(address.base + "/v3/catalog.json", Download.Failed) { c ->
            validTag(tag)?.let { c.setRequestProperty("If-None-Match", it) }
            val code = c.responseCode
            val tags = c.headerFields.entries.filter { it.key.equals("ETag", true) }.flatMap { it.value }
            val etag = tags.singleOrNull()
            when (code) {
                200 -> Download.Body(c.readBody(), validTag(etag))
                304 -> if (tags.isNotEmpty() && validTag(etag) == null) Download.Failed else Download.Same(etag)
                404 -> Download.Missing
                else -> Download.Failed
            }
        }

    suspend fun post(address: CatalogAddress, names: List<String>): Boolean {
        if (names.size > 50 || names.any { it.length > 150 || !isPackageName(it) }) return false
        return request(address.base + "/hints", false) { c ->
            val list = names.joinToString(",") { "\"$it\"" }
            val bytes = """{"version":1,"packages":[$list]}""".toByteArray()
            c.requestMethod = "POST"
            c.doOutput = true
            c.setFixedLengthStreamingMode(bytes.size)
            c.setRequestProperty("Content-Type", "application/json; charset=utf-8")
            c.outputStream.use { it.write(bytes) }
            c.responseCode == 204
        }
    }

    private suspend fun <T> request(url: String, failure: T, block: (HttpURLConnection) -> T): T =
        withContext(Dispatchers.IO) {
            if (ambientCookies()) return@withContext failure
            try {
                withTimeoutOrNull(deadlineMs) {
                    open(URL(url)).apply {
                        instanceFollowRedirects = false
                        useCaches = false
                        setRequestProperty("User-Agent", "BetaScout/" + org.jarsi.betascout.BuildConfig.VERSION_NAME)
                        connectTimeout = 10_000
                        readTimeout = 10_000
                    }.useCancellable(block)
                } ?: failure
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                failure
            }
        }

    private fun HttpURLConnection.readBody(): String {
        val length = contentLengthLong
        require(length <= MAX_BYTES)
        val compressed = contentEncoding.equals("gzip", true)
        val bytes = inputStream.use { input ->
            if (compressed) GZIPInputStream(input).use { it.boundedBytes() }
            else input.boundedBytes()
        }
        require(compressed || length < 0 || bytes.size.toLong() == length)
        return bytes.decodeToString(throwOnInvalidSequence = true)
    }
}

private val tagPattern = Regex("""(?:W/)?"[!#-~]*"""")
internal fun validTag(value: String?) = value?.takeIf { it.length <= 512 && tagPattern.matches(it) }

internal fun InputStream.boundedBytes(limit: Int = MAX_BYTES): ByteArray {
    val result = ByteArrayOutputStream()
    val buffer = ByteArray(8192)
    while (true) {
        val n = read(buffer, 0, minOf(buffer.size, limit - result.size() + 1))
        if (n < 0) return result.toByteArray()
        require(result.size() + n <= limit)
        result.write(buffer, 0, n)
    }
}
