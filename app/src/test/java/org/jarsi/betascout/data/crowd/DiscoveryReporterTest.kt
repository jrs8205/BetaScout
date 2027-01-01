package org.jarsi.betascout.data.crowd

import androidx.datastore.preferences.core.edit
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.jarsi.betascout.data.betadb.CatalogServer
import org.jarsi.betascout.data.settings.*
import org.jarsi.betascout.domain.PlaySession
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class DiscoveryReporterTest {
    private val session = PlaySession("person@example.org", "secret", 1)
    private var server = CatalogServer("https://mirror.example/p", "a")
    private var consent = true
    private var failRead = false
    private var signedIn = true
    private var failSave = false
    private var queries = 0
    private val installed = mutableListOf("com.one")
    private val sent = mutableMapOf<String, Set<String>>()
    private val posted = mutableListOf<List<String>>()
    private var respond: suspend () -> Boolean = { true }

    private fun TestScope.reporter() = DiscoveryReporter(
        read = {
            assertEquals(session, it)
            if (failRead) throw IOException()
            if (!consent || !signedIn) null else Destination(server, sent[server.base].orEmpty())
        },
        installed = { it in installed },
        candidates = {
            queries++
            assertEquals(session.accountKey, it)
            installed.toList()
        },
        mark = { target, names ->
            if (failSave) throw IOException()
            sent[target.base] = sent[target.base].orEmpty() + names
        },
        post = { address, batch ->
            assertEquals(server.base, address.base)
            posted += batch
            respond()
        },
        io = UnconfinedTestDispatcher(testScheduler),
    )

    @Test fun removedBetweenBatchesIsNotReported() = runTest {
        installed.addAll((0..50).map { "org.app$it" })
        respond = { installed.clear(); true }
        reporter().reportAfterScan(session)
        assertEquals(50, posted.flatten().size)
    }

    @Test fun overlappingReadsSeeNewNamesAndDoNotRepeat() = runTest {
        val reporter = reporter()
        val release = CompletableDeferred<Boolean>()
        respond = { release.await() }
        val first = launch { reporter.reportAfterScan(session) }
        runCurrent()
        installed += "com.new"
        val second = launch { reporter.reportAfterScan(session) }
        runCurrent()
        assertEquals(1, queries)
        release.complete(true)
        joinAll(first, second)
        reporter.reportAfterScan(session)
        assertEquals(listOf(listOf("com.one"), listOf("com.new")), posted)
        assertEquals(installed.toSet(), sent[server.base])
    }

    @Test fun refusalSuppressesWaitersButLaterScanRetries() = runTest {
        val reporter = reporter()
        val release = CompletableDeferred<Boolean>()
        respond = { release.await() }
        installed += (1..55).map { "com.p$it" }
        val jobs = List(3) { launch { reporter.reportAfterScan(session) } }
        runCurrent()
        release.complete(false)
        jobs.joinAll()
        assertEquals(1, posted.size)
        assertTrue(sent.isEmpty())
        respond = { true }
        reporter.reportAfterScan(session)
        assertEquals(listOf(50, 50, 6), posted.map { it.size })
        assertEquals(installed.toSet(), sent[server.base])
    }

    @Test fun permissionAndSignInAndVisitAreCheckedBetweenBatchesAndAfterWaiting() = runTest {
        installed += (1..50).map { "com.p$it" }
        for (change in 1..3) {
            val reporter = reporter()
            consent = true
            signedIn = true
            sent.clear()
            posted.clear()
            val old = server
            val release = CompletableDeferred<Boolean>()
            respond = { release.await() }
            val jobs = List(2) { launch { reporter.reportAfterScan(session) } }
            runCurrent()
            when (change) {
                1 -> consent = false
                2 -> signedIn = false
                3 -> server = CatalogServer(revision = "b")
            }
            release.complete(true)
            jobs.joinAll()
            assertEquals(1, posted.size)
            assertEquals(50, sent[old.base]!!.size)
        }
    }

    @Test fun invalidNamesAndDuplicatesDoNotDisplaceValidOnes() = runTest {
        installed += listOf("bad", "com.one", "org.zz", "org." + "a".repeat(147), "com.a&")
        val reporter = reporter()
        consent = false
        reporter.reportAfterScan(session)
        failRead = true
        consent = true
        reporter.reportAfterScan(session)
        assertEquals(0, queries)
        failRead = false
        reporter.reportAfterScan(session)
        assertEquals(listOf("com.one", "org.zz"), posted.single())
    }

    @Test fun lostResponseOrReceiptCanRecoverAndCancellationEscapes() = runTest {
        val reporter = reporter()
        respond = { throw IOException() }
        reporter.reportAfterScan(session)
        respond = { throw CancellationException() }
        assertTrue(runCatching { reporter.reportAfterScan(session) }.exceptionOrNull() is CancellationException)
        respond = { true }
        failSave = true
        reporter.reportAfterScan(session)
        assertTrue(sent.isEmpty())
        failSave = false
        reporter.reportAfterScan(session)
        assertEquals(setOf("com.one"), sent[server.base])
    }

    @Test fun unreadableStoreStopsAndOldGenerationCannotResume() = runTest {
        val store = FlakyStore()
        val settings = SettingsRepository(store, SessionCookieCipher(), UnconfinedTestDispatcher(testScheduler))
        store.edit { SessionPrefs.signIn(it, session.accountEmail, "cipher") }
        settings.setShareDiscoveries(true)
        settings.addReportedPackages(setOf("com.old"))
        installed += "com.old"
        val reporter = DiscoveryReporter(settings::destination, { installed }, settings::acknowledge,
            { _, list -> posted.add(list) }, UnconfinedTestDispatcher(testScheduler))
        store.failingReads = 1
        reporter.reportAfterScan(session)
        assertTrue(posted.isEmpty())
        reporter.reportAfterScan(session)
        assertEquals(listOf("com.one"), posted.single())
        installed += "com.another"
        store.edit { SessionPrefs.signIn(it, session.accountEmail, "cipher") }
        reporter.reportAfterScan(session)
        assertEquals(1, posted.size)
        assertEquals(setOf("com.old","com.one"), settings.destination(session.copy(generation = 2))!!.reported)
    }
}
