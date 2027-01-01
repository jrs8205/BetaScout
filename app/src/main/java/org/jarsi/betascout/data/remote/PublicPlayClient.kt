package org.jarsi.betascout.data.remote

import android.os.SystemClock
import java.io.IOException
import java.net.CookieHandler
import java.net.HttpURLConnection
import java.net.URL
import java.util.zip.GZIPInputStream
import kotlinx.coroutines.*
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import org.jarsi.betascout.data.scrape.HttpTestingPageSource
import org.jarsi.betascout.domain.BetaLinkBuilder

internal class PublicPlayClient(
    private val open: (URL) -> HttpURLConnection = { it.openConnection() as HttpURLConnection },
    private val now: () -> Long = SystemClock::elapsedRealtime,
    private val deadlineMs: Long = 20_000,
    private val cookies: () -> Boolean = { CookieHandler.getDefault() != null },
) {
    companion object {
        val shared = PublicPlayClient()
        const val LIMIT = 2 * 1024 * 1024
    }

    private val gate = Mutex()
    @Volatile private var until = 0L
    fun remainingMs() = (until - now()).coerceAtLeast(0L)

    suspend fun search(words: String, language: String): PlayPage = gate.withLock {
        if (remainingMs() > 0) return@withLock PlayPage(trouble = Trouble.PAUSED)
        if (cookies()) return@withLock PlayPage(trouble = Trouble.BLOCKED)
        val offline = PlayPage(trouble = Trouble.OFFLINE)
        try {
            withTimeoutOrNull(deadlineMs) {
                withContext(Dispatchers.IO) {
                    val url = URL(BetaLinkBuilder.playSearch(words, language))
                    val connection = open(url).apply {
                        instanceFollowRedirects = false
                        useCaches = false
                        connectTimeout = 10_000
                        readTimeout = 10_000
                        setRequestProperty("User-Agent", HttpTestingPageSource.DEFAULT_USER_AGENT)
                        setRequestProperty("Accept-Encoding", "gzip")
                    }
                    connection.useCancellable { c ->
                        when (c.responseCode) {
                            200 -> PublicResults.parse(c.readPage())
                            403, 429 -> {
                                until = now() + 3_600_000L
                                PlayPage(trouble = Trouble.PAUSED)
                            }
                            in 300..399, 401, 407 -> PlayPage(trouble = Trouble.BLOCKED)
                            else -> PlayPage(trouble = Trouble.UNAVAILABLE)
                        }
                    }
                }
            } ?: offline
        } catch (e: CancellationException) {
            throw e
        } catch (_: IOException) {
            offline
        } catch (_: Exception) {
            PlayPage(trouble = Trouble.UNAVAILABLE)
        }
    }

    private fun HttpURLConnection.readPage(): String {
        val length = contentLengthLong
        val gzip = contentEncoding.equals("gzip", true)
        require(gzip || contentEncoding == null || contentEncoding.equals("identity", true))
        require(gzip || length <= LIMIT)
        val bytes = inputStream.use { input ->
            if (gzip) GZIPInputStream(input).use { it.boundedBytes(LIMIT) }
            else input.boundedBytes(LIMIT)
        }
        require(gzip || length < 0 || bytes.size.toLong() == length)
        return try {
            bytes.decodeToString(throwOnInvalidSequence = true)
        } catch (e: java.nio.charset.CharacterCodingException) {
            throw IllegalArgumentException(e)
        }
    }
}
