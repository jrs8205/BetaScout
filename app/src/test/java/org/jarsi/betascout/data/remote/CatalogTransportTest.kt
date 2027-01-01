package org.jarsi.betascout.data.remote

import java.net.*
import kotlinx.coroutines.*
import org.jarsi.betascout.testutil.*
import org.junit.*
import org.junit.Assert.*

class CatalogTransportTest {
    private val server = TinyHttpServer()
    private val address = CatalogAddress.parse("https://example.org/stage")!!
    private val client = CatalogTransport(open = {
        assertEquals("https", it.protocol)
        URL("http://127.0.0.1:${server.port}${it.file}").openConnection() as HttpURLConnection
    })

    @Before fun start() = server.start()
    @After fun stop() = server.stop()

    @Test fun projectAddressStaysOnWorkersDev() {
        // Released versions depend on this exact address.
        assertEquals("https://betascout-catalog.jarsi.workers.dev", DEFAULT_CATALOG)
    }

    @Test fun canonicalBase() {
        val inputs = mapOf(
            " HTTPS://Example.Org:443/// " to "https://example.org",
            "https://[::1]:8080/Test/" to "https://[::1]:8080/Test",
            "https://127.0.0.1:1/" to "https://127.0.0.1:1",
            "https://localhost:65535/sub/a%20b" to "https://localhost:65535/sub/a%20b",
            "https://mirror.jarsi.workers.dev/" to "https://mirror.jarsi.workers.dev",
            "https://betascout-catalog.jarsi.workers.dev.example.org" to "https://betascout-catalog.jarsi.workers.dev.example.org",
            DEFAULT_CATALOG.padEnd(2048, '/') to DEFAULT_CATALOG,
        )
        inputs.forEach { (text, expected) -> assertEquals(expected, CatalogAddress.parse(text)?.base) }
    }

    @Test fun invalidAddressesExplainRefusal() {
        mapOf(
            AddressError.HTTPS to listOf("", "http://host", "//host", "a/b", "https:abc"),
            AddressError.HOST to listOf("https://", "HTTPS://   ", "https://?x", "https://bad host/", "https:///path", "https://bad_host", "https://999.1.2.3"),
            AddressError.USER to listOf("https://@host", "https://me:password@host/"),
            AddressError.QUERY to listOf("https://a?", "https://a?q=a"),
            AddressError.FRAGMENT to listOf("https://a#", "https://a#foo"),
            AddressError.PORT to listOf("https://a:", "https://a:0", "https://a:-2", "https://a:65536"),
            AddressError.LENGTH to listOf(DEFAULT_CATALOG.padEnd(2049, '/')),
            AddressError.PATH to listOf("a b", "a\\b", "a/../b", "%2e.", "%2F", "%5c", "%XX", "a\nb", "%00").map { "https://a/$it" },
        ).forEach { (reason, values) -> values.forEach {
            assertNull(it, CatalogAddress.parse(it))
            assertEquals(it, reason, CatalogAddress.error(it))
        } }
    }

    @Test fun deadlineDisconnectsAnAnswerThatKeepsMakingProgress() = runBlocking {
        val stopped = java.util.concurrent.CountDownLatch(1)
        val reads = java.util.concurrent.atomic.AtomicInteger()
        val slow = CatalogTransport(deadlineMs = 400, open = { url ->
            object : HttpURLConnection(url) {
                override fun connect() {}
                override fun usingProxy() = false
                override fun disconnect() = stopped.countDown()
                override fun getResponseCode() = 200
                override fun getHeaderFields() = emptyMap<String, List<String>>()
                override fun getContentLengthLong() = 100L
                override fun getInputStream() = object : java.io.InputStream() {
                    override fun read(): Int {
                        if (stopped.await(20, java.util.concurrent.TimeUnit.MILLISECONDS)) throw java.io.IOException()
                        return if (reads.incrementAndGet() <= 100) 65 else -1
                    }
                }
            }
        })
        assertEquals(Download.Failed, slow.fetch(address, null))
        assertTrue("Disconnect before EOF", reads.get() in 1..99)
        assertEquals(0L, stopped.count)
    }

    @Test fun noRedirectEvenToAnotherSecureAddress() = runBlocking {
        var opens = 0
        val one = CatalogTransport(open = {
            opens++
            URL("http://127.0.0.1:${server.port}${it.path}").openConnection() as HttpURLConnection
        })
        server.handler = { Reply(307, headers = mapOf("Location" to "https://example.invalid/elsewhere")) }
        assertEquals(Download.Failed, one.fetch(address, null))
        assertFalse(one.post(address, listOf("com.one")))
        server.handler = { Reply(302, headers = mapOf("Location" to "/elsewhere")) }
        assertEquals(Download.Failed, one.fetch(address, null))
        assertEquals(3, opens)
        assertEquals(3, server.requests.size)
    }

    @Test fun catalogAndReportsHaveNoDeviceFingerprint() = runBlocking {
        server.handler = { Reply(200, "ok") }
        client.fetch(address, null)
        server.handler = { Reply(204) }
        assertTrue(client.post(address, listOf("org.name")))
        assertEquals(listOf("GET", "POST"), server.requests.map { it.method })
        for (request in server.requests) {
            assertEquals("BetaScout/" + org.jarsi.betascout.BuildConfig.VERSION_NAME, request.headers["user-agent"])
        }
    }

    @Test fun tagsAndStatuses() = runBlocking {
        for (tag in listOf("\"strong\"", "W/\"a,b\"")) {
            server.handler = { Reply(200, "ok", mapOf("ETag" to tag, "Set-Cookie" to "sid=private")) }
            assertEquals(Download.Body("ok", tag), client.fetch(address, null))
            server.handler = { Reply(304, headers = mapOf("ETag" to tag)) }
            assertEquals(Download.Same(tag), client.fetch(address, tag))
            assertEquals(tag, server.requests.last().headers["if-none-match"])
        }
        server.handler = { Reply(404) }
        assertEquals(Download.Missing, client.fetch(address, null))
        assertTrue(server.requests.all { it.path == "/stage/v3/catalog.json" && "cookie" !in it.headers })
        server.handler = { Reply(200, "ok", mapOf("ETag" to "*")) }
        assertEquals(Download.Body("ok", null), client.fetch(address, "*"))
        assertNull(server.requests.last().headers["if-none-match"])
    }

    @Test fun ambiguousValidatorsAndNonUtf8AreRefused() = runBlocking {
        server.handler = { Reply(200, raw = "HTTP/1.1 200 OK\r\nETag: \"x\"\r\nETag: \"y\"\r\nContent-Length: 2\r\n\r\nok") }
        assertEquals(Download.Body("ok", null), client.fetch(address, null))
        server.handler = { Reply(304, raw = "HTTP/1.1 304 Not Modified\r\nETag: \"x\"\r\nETag: \"y\"\r\n\r\n") }
        assertEquals(Download.Failed, client.fetch(address, "\"y\""))
        server.handler = { Reply(200, raw = "HTTP/1.1 200 OK\r\nContent-Length: 1\r\n\r\nä") }
        assertEquals(Download.Failed, client.fetch(address, null))
    }

    @Test fun ambientCookieHandlerPreventsOpeningEitherConnection() = runBlocking {
        val previous = CookieHandler.getDefault()
        val opens = java.util.concurrent.atomic.AtomicInteger()
        val transport = CatalogTransport(open = {
            opens.incrementAndGet()
            error("Unexpected open")
        })
        try {
            CookieHandler.setDefault(CookieManager())
            assertEquals(Download.Failed, transport.fetch(address, null))
            assertFalse(transport.post(address, listOf("org.name")))
            assertEquals(0, opens.get())
        } finally {
            CookieHandler.setDefault(previous)
        }
    }

    @Test fun refusalAndPrivacy() = runBlocking {
        val blocked = CatalogTransport(open = { error("opened") }, ambientCookies = { true })
        assertEquals(Download.Failed, blocked.fetch(address, null))
        assertFalse(blocked.post(address, listOf("org.name")))
        for (status in listOf(302, 307, 308, 503)) {
            server.handler = { Reply(status, headers = mapOf("Location" to "http://127.0.0.1:${server.port}/elsewhere")) }
            assertEquals(Download.Failed, client.fetch(address, null))
            assertFalse(client.post(address, listOf("org.name")))
        }
        assertEquals(8, server.requests.size)
        server.handler = { Reply(200) }
        assertFalse(client.post(address, listOf("org.name")))
        server.handler = { Reply(204) }
        assertTrue(client.post(address, listOf("org.name")))
        val request = server.requests.last()
        assertEquals("/stage/hints", request.path)
        assertEquals("""{"version":1,"packages":["org.name"]}""", request.body)
        assertNull(request.headers["cookie"])
    }

    @Test fun boundedEvenWithoutLength() = runBlocking {
        val limit = "x".repeat(MAX_BYTES)
        server.body = limit
        assertEquals(MAX_BYTES, (client.fetch(address, null) as Download.Body).text.length)
        server.handler = { Reply(200, raw = "HTTP/1.1 200 OK\r\nTransfer-Encoding: chunked\r\n\r\n400000\r\n$limit\r\n0\r\n\r\n") }
        assertEquals(MAX_BYTES, (client.fetch(address, null) as Download.Body).text.length)
        for (raw in listOf(
            "Content-Length: 100\r\n\r\n{}",
            "Content-Length: ${MAX_BYTES + 1}\r\n\r\n",
            "Transfer-Encoding: chunked\r\n\r\n400001\r\n${limit}x\r\n0\r\n\r\n",
        )) {
            server.handler = { Reply(200, raw = "HTTP/1.1 200 OK\r\n$raw") }
            assertEquals(Download.Failed, client.fetch(address, null))
        }
    }

    @Test fun unavailableAndCancelledPostsNeverConfirm() = runBlocking {
        val port = ServerSocket(0).use { it.localPort }
        val down = CatalogTransport(open = {
            URL("http://127.0.0.1:$port").openConnection() as HttpURLConnection
        })
        assertEquals(Download.Failed, down.fetch(address, null))
        assertFalse(down.post(address, listOf("com.one")))
        server.respond = false
        val job = async(Dispatchers.IO) { client.post(address, listOf("com.one")) }
        withTimeout(3000) {
            while (server.requests.isEmpty() && job.isActive) delay(5)
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
    }

    @Test fun cancellationStopsTheRequest() = runBlocking {
        server.respond = false
        val job = async(Dispatchers.IO) { client.fetch(address, null) }
        withTimeout(3000) {
            while (server.requests.isEmpty() && job.isActive) delay(5)
            job.cancelAndJoin()
            assertTrue(job.isCancelled)
        }
    }
}
