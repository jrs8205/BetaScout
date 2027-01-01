package org.jarsi.betascout.data.repo

import androidx.lifecycle.viewModelScope
import java.io.File
import java.io.IOException
import java.net.InetAddress
import java.net.ServerSocket
import java.net.SocketTimeoutException
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.Executors
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.test.resetMain
import kotlinx.coroutines.test.setMain
import org.jarsi.betascout.data.betadb.*
import org.jarsi.betascout.data.remote.*
import org.jarsi.betascout.data.scrape.*
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.ui.applist.AppListViewModel
import org.junit.Assert.*
import org.junit.Test

/** Keep the socket open after the last byte so the peer decides how it ends. */
private class Recorder(val bytes: ByteArray, hold: Boolean, gzip: Boolean = false) : AutoCloseable {
    private val encoding = if (gzip) "Content-Encoding: gzip\r\n" else ""
    private val listener = ServerSocket(0, 4, InetAddress.getByName("127.0.0.1"))
    val base = "http://127.0.0.1:" + listener.localPort
    val paths = mutableListOf<String>()
    val ends = mutableListOf<String>()
    val partial = CompletableDeferred<Unit>()
    val release = CountDownLatch(if (hold) 1 else 0)
    var tag = "W/\"one\""
    private val thread = Thread {
        while (!listener.isClosed) {
            val socket = try { listener.accept() } catch (_: IOException) { break }
            socket.use {
                it.soTimeout = 1500
                val reader = it.getInputStream().bufferedReader()
                var flushed = false
                try {
                    while (true) {
                        val line = reader.readLine() ?: break
                        if (flushed) ends.add("reused")
                        flushed = false
                        val headers = generateSequence { reader.readLine() }.takeWhile { h -> h.isNotEmpty() }.toList()
                        val hit = headers.any { h -> h.equals("If-None-Match: $tag", true) }
                        val size = if (hit) 0 else bytes.size
                        val status = if (hit) "304 Not Modified" else "200 OK"
                        paths.add("$line $status $size " + headers.firstOrNull { h -> h.startsWith("Accept-Encoding", true) })
                        val out = it.getOutputStream()
                        out.write("HTTP/1.1 $status\r\nETag: $tag\r\n${encoding}Content-Length: $size\r\n\r\n".toByteArray())
                        if (!hit) {
                            out.write(bytes, 0, 1024)
                            out.flush()
                            partial.complete(Unit)
                            check(release.await(6, TimeUnit.SECONDS))
                            out.write(bytes, 1024, size - 1024)
                        }
                        out.flush()
                        flushed = true
                    }
                    ends.add(if (flushed) "EOF" else "early EOF")
                } catch (_: SocketTimeoutException) {
                    ends.add("idle")
                } catch (_: IOException) {
                    ends.add(if (flushed) "reset after flush" else "write failed")
                }
            }
        }
    }.apply { isDaemon = true; start() }
    override fun close() {
        release.countDown()
        listener.close()
        thread.join(4000)
        check(!thread.isAlive)
        println("traffic $paths ends $ends")
    }
}

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogTrafficTest {
    private val body = File("../catalog/catalog-v3.json").readText().replace("\r\n", "\n")
    private val dao = FakeBetaProgramDao()
    private var now = 42L
    @get:org.junit.Rule val folder = org.junit.rules.TemporaryFolder()
    private var parses = 0
    private var writes = 0
    private val packages = Channel<Unit>(Channel.UNLIMITED)
    private val completed = Channel<Unit>(Channel.UNLIMITED)

    private fun repository(server: Recorder): AppRepository {
        val client = CatalogTransport(open = {
            java.net.URL(server.base + it.path).openConnection() as java.net.HttpURLConnection
        })
        val provider = CatalogProvider(dao, CatalogFiles(folder.root, folder.root, write = { f, text ->
            if (text == "pending") writes++
            f.writeTextAtomically(text)
        }), { error("unexpected fallback") }, client::fetch, { now }) { json, source ->
            assertEquals(body, json)
            parses++
            SlimCatalog.parse(json, source)
        }
        val owner = CatalogCoordinator(CoroutineScope(SupervisorJob() + Dispatchers.IO)) { provider.refresh() }
        val repo = DefaultAppRepository(
            FakeScanner { emptyList() }, FakeInstalledAppDao(), dao, FakeBetaObservationDao(), FakeUserBetaStatusDao(),
            { owner.refresh() },
            BetaStatusScraper(TestingPageSource { _, _ -> error("signed out") }, { now }),
            flowOf(null), { false }, Dispatchers.IO, { now },
        )
        return object : AppRepository by repo {
            override suspend fun refreshApps(): Result<Unit> =
                repo.refreshApps().also { it.getOrThrow(); packages.send(Unit) }
            override suspend fun ensureSeeded(): Result<Unit> =
                repo.ensureSeeded().also { it.getOrThrow(); completed.send(Unit) }
        }
    }

    private fun scenario(hold: Boolean = false, block: suspend (Recorder) -> Unit) {
        Executors.newSingleThreadExecutor().asCoroutineDispatcher().use { main ->
            Dispatchers.setMain(main)
            try {
                Recorder(body.toByteArray(), hold).use { server ->
                    runBlocking(main) { withTimeout(20_000) { block(server) } }
                }
            } finally {
                Dispatchers.resetMain()
            }
        }
    }

    @Test fun startReturnPullExpiryRestart() = scenario { server ->
        val vm = AppListViewModel(repository(server))
        vm.refresh()
        suspend fun record(action: String) {
            completed.receive()
            packages.receive()
            yield()
            println("$action cumulative GETs=${server.paths.size} parses=$parses applies=$writes")
        }
        record("cold")
        vm.refresh()
        record("return")
        val pull = CompletableDeferred<Boolean>()
        vm.refreshByUser { pull.complete(it) }
        assertTrue(pull.await())
        record("pull")
        assertEquals(1, server.paths.size)
        now += 3_599_999
        vm.refresh()
        record("inside")
        assertEquals(1, server.paths.size)
        now++
        vm.refresh()
        record("expiry")
        vm.viewModelScope.cancel()
        val second = AppListViewModel(repository(server))
        record("restart")
        second.viewModelScope.cancel()
        assertEquals(3, server.paths.size)
        assertEquals(1, parses)
        assertEquals(1, writes)
    }

    @Test fun coveredListAndPull() = scenario(true) { server ->
        val vm = AppListViewModel(repository(server))
        server.partial.await()
        vm.refresh()
        val pull = CompletableDeferred<Boolean>()
        vm.refreshByUser { pull.complete(it) }
        assertTrue(pull.await())
        assertEquals(0, writes)
        server.release.countDown()
        completed.receive()
        assertEquals(1, server.paths.size)
        assertEquals(1, writes)
        vm.viewModelScope.cancel()
    }

    @Test fun compressedBoundAndCancellationControl() = runBlocking {
        fun compressed(text: String) = java.io.ByteArrayOutputStream().also {
            java.util.zip.GZIPOutputStream(it).use { out -> out.write(text.toByteArray()) }
        }.toByteArray()
        val address = CatalogAddress.parse(DEFAULT_CATALOG)!!
        fun client(server: Recorder) = CatalogTransport(open = {
            java.net.URL(server.base + it.path).openConnection() as java.net.HttpURLConnection
        })
        for (text in listOf(body, "x".repeat(MAX_BYTES), "x".repeat(MAX_BYTES + 1))) {
            Recorder(compressed(text), false, true).use { server ->
                val result = client(server).fetch(address, null)
                if (text.length > MAX_BYTES) assertEquals(Download.Failed, result)
                else assertTrue(text == (result as Download.Body).text)
            }
        }
        // A cancelled read can still drain on some hosts. Record the socket outcome separately.
        Recorder(ByteArray(MAX_BYTES), true).use { server ->
            val disconnect = CompletableDeferred<Unit>()
            val observed = CatalogTransport(open = {
                val real = java.net.URL(server.base + it.path).openConnection() as java.net.HttpURLConnection
                object : java.net.HttpURLConnection(real.url) {
                    override fun connect() = real.connect()
                    override fun usingProxy() = real.usingProxy()
                    override fun getResponseCode() = real.responseCode
                    override fun getHeaderFields() = real.headerFields
                    override fun getInputStream() = real.inputStream
                    override fun disconnect() {
                        disconnect.complete(Unit)
                        real.disconnect()
                    }
                }
            })
            val owner = async { observed.fetch(address, null) }
            withTimeout(5000) { server.partial.await() }
            owner.cancel()
            // The request must be disconnected while the server is still
            // holding the body, even on hosts that later drain the socket.
            try {
                withTimeout(3000) { disconnect.await() }
                assertEquals(1L, server.release.count)
            } finally {
                server.release.countDown()
                owner.join()
            }
        }
    }

    @Test fun recorderDetectsAnExplicitMidBodyReset() = runBlocking {
        val server = Recorder(ByteArray(4 * 1024 * 1024), true)
        server.use {
            val url = java.net.URL(server.base)
            java.net.Socket(url.host, url.port).use { client ->
                client.getOutputStream().write("GET /control HTTP/1.1\r\nHost: localhost\r\n\r\n".toByteArray())
                withTimeout(5000) { server.partial.await() }
                client.setSoLinger(true, 0)
            }
            server.release.countDown()
        }
        assertEquals(listOf("write failed"), server.ends)
    }

    @Test fun clearedList() = scenario(true) { server ->
        val repo = repository(server)
        val vm = AppListViewModel(repo)
        server.partial.await()
        vm.viewModelScope.cancel()
        vm.viewModelScope.coroutineContext.job.join()
        val next = AppListViewModel(repo)
        server.release.countDown()
        completed.receive()
        assertEquals(1, server.paths.size)
        assertEquals(1, writes)
        next.viewModelScope.cancel()
    }
}
