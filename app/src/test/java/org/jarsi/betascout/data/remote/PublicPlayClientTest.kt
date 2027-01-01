package org.jarsi.betascout.data.remote

import java.io.*
import java.net.*
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.zip.GZIPOutputStream
import kotlinx.coroutines.*
import org.jarsi.betascout.testutil.*
import org.junit.Assert.*
import org.junit.Test

class PublicPlayClientTest {
    private val html = javaClass.getResource("/search/s_d_wa.html")!!.readText()
    private var clock = 0L
    private fun server(block: suspend (TinyHttpServer, PublicPlayClient) -> Unit) = runBlocking {
        val s = TinyHttpServer()
        s.start()
        val client = PublicPlayClient(open = {
            assertEquals("https://play.google.com/store/search?q=a%20%2B%26&c=apps&hl=fi", it.toString())
            URL("http://127.0.0.1:" + s.port + it.file).openConnection() as HttpURLConnection
        }, now = { clock })
        try { withTimeout(8000) { block(s, client) } } finally { s.stop() }
    }

    private suspend fun PublicPlayClient.request() = search("a +&", "fi")

    @Test fun noCredentialsRedirectOrChallengeFollowUp() = server { s, client ->
        s.handler = { Reply(200, html, mapOf("Set-Cookie" to "a=b")) }
        assertEquals(20, client.request().hits.size)
        s.handler = { Reply(302, headers = mapOf("Location" to "http://127.0.0.1:" + s.port + "/second")) }
        assertEquals(Trouble.BLOCKED, client.request().trouble)
        s.handler = { Reply(401, headers = mapOf("WWW-Authenticate" to "Basic realm=example")) }
        assertEquals(Trouble.BLOCKED, client.request().trouble)
        assertEquals(3, s.requests.size)
        s.requests.forEach {
            assertEquals("GET", it.method)
            assertEquals("", it.body)
            assertEquals("Mozilla/5.0 (Linux; Android 13; Pixel 7a) AppleWebKit/537.36 " +
                "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36", it.headers["user-agent"])
            assertEquals(setOf("user-agent", "host", "connection", "accept", "accept-encoding",
                "cache-control", "pragma"), it.headers.keys)
            assertFalse("cookie" in it.headers || "authorization" in it.headers)
        }
        val guarded = PublicPlayClient(open = { error("must stay closed") }, cookies = { true }, now = { 0 })
        assertEquals(Trouble.BLOCKED, guarded.request().trouble)
    }

    @Test fun refusalIsSharedAcrossWordsUntilExactHour() = server { s, client ->
        for (code in listOf(403, 429)) {
            s.status = code
            assertEquals(Trouble.PAUSED, client.request().trouble)
            val sent = s.requests.size
            clock += 3_599_999
            assertEquals(Trouble.PAUSED, client.search("another", "de").trouble)
            assertEquals(sent, s.requests.size)
            clock++
            s.status = 503
            assertEquals(Trouble.UNAVAILABLE, client.request().trouble)
            assertEquals(sent + 1, s.requests.size)
        }
    }

    private open class Page(val bytes: ByteArray, val gzip: Boolean = false) :
        HttpURLConnection(URL("https://play.google.com")) {
        override fun connect() {}
        override fun disconnect() {}
        override fun usingProxy() = false
        override fun getResponseCode() = 200
        override fun getInputStream(): InputStream = bytes.inputStream()
        override fun getContentEncoding() = if (gzip) "gzip" else null
        override fun getContentLengthLong() = -1L
    }

    @Test fun decodedBoundWithNoLengthAndGzip() = runBlocking {
        val limit = PublicPlayClient.LIMIT
        val body = html.toByteArray().let { it + ByteArray(limit - it.size) { 32 } }
        for (gzip in listOf(true, false)) {
            fun client(bytes: ByteArray) = PublicPlayClient(open = {
                Page(if (!gzip) bytes else ByteArrayOutputStream().also {
                    GZIPOutputStream(it).use { stream -> stream.write(bytes) }
                }.toByteArray(), gzip)
            }, now = { 0 })
            assertEquals(20, client(body).request().hits.size)
            assertEquals(Trouble.UNAVAILABLE, client(body + 32.toByte()).request().trouble)
            assertEquals(Trouble.UNAVAILABLE, client(html.toByteArray() + (-1).toByte()).request().trouble)
        }
    }

    @Test fun heldReadDisconnectsOnCancellationOrDeadlineAndNeverOverlaps() = runBlocking {
        for (cancel in listOf(true, false)) {
            val entered = CompletableDeferred<Unit>()
            val count = AtomicInteger()
            val release = CountDownLatch(1)
            val held = object : Page(byteArrayOf()) {
                override fun getInputStream(): InputStream {
                    assertEquals(10000, readTimeout)
                    assertEquals(10000, connectTimeout)
                    assertFalse(instanceFollowRedirects || useCaches)
                    entered.complete(Unit)
                    check(release.await(4, TimeUnit.SECONDS))
                    throw IOException()
                }
                override fun disconnect() { release.countDown() }
            }
            val client = PublicPlayClient(open = {
                if (count.incrementAndGet() == 1) held else Page(html.toByteArray())
            }, deadlineMs = if (cancel) 5000 else 500, now = { 0 })
            withTimeout(3000) {
                val first = async { client.request() }
                entered.await()
                val next = async(start = CoroutineStart.UNDISPATCHED) { client.request() }
                assertEquals(1, count.get())
                if (cancel) first.cancelAndJoin() else assertEquals(Trouble.OFFLINE, first.await().trouble)
                assertEquals(0L, release.count)
                assertEquals(20, next.await().hits.size)
            }
        }
    }
}
