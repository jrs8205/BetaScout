package org.jarsi.betascout.data.betadb

import androidx.datastore.core.CorruptionException
import androidx.datastore.preferences.core.*
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.flow.first
import org.jarsi.betascout.ui.account.CatalogSettingsModel
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.jarsi.betascout.data.db.*
import org.jarsi.betascout.data.remote.*
import org.jarsi.betascout.data.repo.FakeBetaProgramDao
import org.jarsi.betascout.data.settings.*
import org.jarsi.betascout.domain.BetaSource
import org.jarsi.betascout.domain.PlaySession
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

@OptIn(ExperimentalCoroutinesApi::class)
class CatalogSwitchTest {
    @get:Rule val folder = TemporaryFolder()
    private val store = FlakyStore()
    private val prefs = SettingsRepository(store, SessionCookieCipher())
    private val dao = FakeBetaProgramDao()
    private val session = PlaySession("test@example.org", "cookie", 1)
    private val original = CatalogServer()
    private val other = "https://mirror.example:8443/path"
    private val gets = mutableListOf<Pair<String, String?>>()
    private var failReset = false
    private var afterWrite: () -> Unit = {}
    private val tag = "\"same\""
    private fun body(key: String) =
        """{"version":3,"generatedAt":5,"columns":["packageName"],"programs":[["com.$key"]]}"""
    private var now = 1L
    private var response: suspend () -> Download = { Download.Body(body("remote"), tag) }

    private fun TestScope.service(): CatalogService {
        val mirror = object : BetaProgramDao by dao {
            override suspend fun replaceAll(programs: List<BetaProgramEntity>) {
                if (failReset) throw IOException()
                dao.replaceAll(programs)
                afterWrite()
            }
        }
        val provider = CatalogProvider(mirror, CatalogFiles(folder.root, folder.root, log = {}),
            { body("seed") }, { host, condition ->
                assertFalse(prefs.readCatalog().pending)
                gets += host.base to condition
                response()
            }, { now }, reader = StandardTestDispatcher(testScheduler))
        return CatalogService(prefs, provider, backgroundScope)
    }

    @Test fun failedSharingWriteBelongsToTheSwitchAndRetryClearsIt() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val model = CatalogSettingsModel(prefs, service())
        try {
            store.failingWrites = true
            model.share(original, true)
            runCurrent()
            assertFalse(prefs.readShareDiscoveries())
            assertTrue(model.sharingFailed)
            assertFalse(model.failed)
            store.failingWrites = false
            model.share(original, true)
            runCurrent()
            assertTrue(prefs.readShareDiscoveries())
            assertFalse(model.sharingFailed)
            store.failingWrites = true
            model.save(original, other) { fail("Unexpected close") }
            runCurrent()
            assertTrue(model.failed)
            assertFalse(model.sharingFailed)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun pendingResetHidesTheMatchingSeedUntilTheFlagClears() = runTest {
        val owner = service()
        prefs.changeServer(original, CatalogAddress.parse(other)!!)
        val visit = prefs.readCatalog().server
        // The mirror now belongs to this visit, but the last settings write fails.
        afterWrite = { store.failingWrites = true }
        assertTrue(runCatching { owner.recover() }.exceptionOrNull() is IOException)
        assertTrue(prefs.readCatalog().pending)
        assertEquals(setOf("com.seed"), dao.state.value.keys)
        assertNull(owner.snapshots.first())

        store.failingWrites = false
        prefs.finishReset(visit)
        val ready = requireNotNull(owner.snapshots.first())
        assertEquals(visit, ready.server)
        assertEquals(setOf("com.seed"), ready.programs.keys)
        assertTrue(gets.isEmpty())
    }

    @Test fun activeSearchObservesSeedRemoteMetadataAndReset() = runTest {
        val owner = service()
        val seen = mutableListOf<CatalogIndex?>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) {
            owner.snapshots.collect { seen += it }
        }
        runCurrent()
        val received = CompletableDeferred<Download>()
        response = { received.await() }
        val refresh = launch { owner.refresh() }
        runCurrent()
        fun day(d: Int) = Download.Body(
            """{"version":3,"generatedAt":1,"columns":["packageName","verifiedDay"],"programs":[["com.app",$d]]}""", tag)
        withTimeout(5000) {
            assertTrue(owner.snapshots.first()?.programs?.containsKey("com.seed") == true)
            received.complete(day(1))
            refresh.join()
            assertEquals(1L, owner.snapshots.first()?.details?.get("com.app")?.verifiedDay)
            response = { day(2) }
            now += 3_600_000
            owner.refresh()
            runCurrent()
            assertEquals(2L, seen.last()?.details?.get("com.app")?.verifiedDay)
            val change = seen.size
            prefs.changeServer(original, CatalogAddress.parse(other)!!)
            runCurrent()
            assertTrue(prefs.readCatalog().pending)
            assertEquals(listOf<CatalogIndex?>(null), seen.drop(change))
            assertNull(owner.snapshots.first())

            val next = CompletableDeferred<Download>()
            response = { next.await() }
            val restart = launch { owner.refresh() }
            runCurrent()
            next.complete(day(2))
            restart.join()
            runCurrent()
            assertEquals(2L, owner.snapshots.first()?.details?.get("com.app")?.verifiedDay)
            assertEquals(other, owner.snapshots.first()?.server?.base)
            val sequence = seen.map { index ->
                index?.let { Triple(it.server.base, it.programs.keys.single(), it.details["com.app"]?.verifiedDay) }
            }
            assertEquals(listOf(null, Triple(original.base, "com.seed", null),
                Triple(original.base, "com.app", 1L), Triple(original.base, "com.app", 2L), null,
                Triple(other, "com.seed", null), Triple(other, "com.app", 2L)),
                sequence.filterIndexed { i, value -> i == 0 || sequence[i - 1] != value })
            assertTrue(seen.drop(change).none { it?.server == original })
        }
    }

    private suspend fun optIn() {
        store.edit { SessionPrefs.signIn(it, session.accountEmail, "cipher") }
        prefs.setShareDiscoveries(true)
        prefs.addReportedPackages(setOf("com.old"))
    }

    @Test fun releasedKeysKeepRecipientConsentPromptReceiptsAndSession() = runTest {
        val sent = setOf("com.one", "com.two")
        store.updateData {
            preferencesOf(
                booleanPreferencesKey("share_discoveries") to true,
                booleanPreferencesKey("share_prompt_shown") to true,
                stringSetPreferencesKey("reported_packages") to sent,
                stringPreferencesKey("session_email") to "test@example.org",
                stringPreferencesKey("session_cookie") to "SID=fixture",
                longPreferencesKey("session_generation") to 7L,
            )
        }
        val saved = PlaySession("test@example.org", "SID=fixture", 7)
        assertEquals(CatalogChoice(original, pending = false, sharing = true), prefs.readCatalog())
        assertFalse(prefs.readPlaySearch())
        prefs.setPlaySearch(true)
        assertTrue(prefs.sharePromptShown.first())
        assertEquals(SessionRead.Present(saved), prefs.readPlaySession())
        val destination = requireNotNull(prefs.destination(saved))
        assertEquals(original, destination.server)
        assertEquals(sent, destination.reported)
    }

    @Test fun corruptionCreatesANewPendingProjectVisitEveryTime() = runTest {
        val revisions = mutableSetOf(original.revision)
        repeat(2) {
            val reset = settingsRecovery { folder.root }.handleCorruption(CorruptionException("fixture"))
            store.updateData { reset }
            val choice = prefs.readCatalog()
            assertEquals(DEFAULT_CATALOG, choice.server.base)
            assertTrue(revisions.add(choice.server.revision))
            assertTrue(choice.pending)
            assertFalse(choice.sharing)
        }
    }

    @Test fun pendingVisitCannotOptInEvenWithCurrentRevision() = runTest {
        prefs.changeServer(original, CatalogAddress.parse(other)!!)
        val server = prefs.readCatalog().server
        prefs.setShareDiscoveries(true, server)
        assertFalse(prefs.readShareDiscoveries())
        assertFalse(prefs.sharePromptShown.first())
        prefs.finishReset(server)
        prefs.setShareDiscoveries(true, server)
        assertTrue(prefs.readShareDiscoveries())
    }

    @Test fun retryFailureDoesNotReportAnUnsuccessfulSettingsEdit() = runTest {
        Dispatchers.setMain(StandardTestDispatcher(testScheduler))
        val app = service()
        val model = CatalogSettingsModel(prefs, app)
        try {
            response = { throw IOException() }
            model.retry()
            runCurrent()
            assertEquals(CatalogStatus.OFFLINE, model.status.value)
            assertFalse(model.failed)
            assertFalse(model.busy)
            store.failingWrites = true
            model.save(original, other) { fail("Unexpected close") }
            runCurrent()
            assertTrue(model.failed)
        } finally {
            model.viewModelScope.cancel()
            Dispatchers.resetMain()
        }
    }

    @Test fun equivalentAndRefusedSavePreserveEverySettingAndWarmCopy() = runTest {
        optIn()
        val app = service()
        app.refresh()
        assertTrue(runCatching { app.save(original, "http://example.org") }.isFailure)
        store.failingWrites = true
        assertTrue(runCatching { app.save(original, other) }.isFailure)
        store.failingWrites = false
        app.save(original, original.base.uppercase() + ":443///")
        app.refresh()
        assertEquals(1, gets.size)
        assertEquals(original, prefs.readCatalog().server)
        assertEquals(setOf("com.old"), prefs.destination(session)!!.reported)
        assertTrue(dao.state.value.containsKey("com.remote"))
    }

    @Test fun offlineSwitchAndRestoreSeparateLifetimeFromReceipts() = runTest {
        optIn()
        val app = service()
        app.refresh()
        response = { Download.Missing }
        app.save(original, "$other/")
        runCurrent()
        val visit = prefs.readCatalog()
        assertEquals(other, visit.server.base)
        assertFalse(visit.pending)
        assertFalse(visit.sharing)
        assertFalse(folder.root.resolve("catalog.pair").exists())
        assertEquals("seed:1:${digest(body("seed"))}", folder.root.resolve("catalog.state").readText())
        assertEquals(BetaSource.BUNDLED, dao.state.value.getValue("com.seed").source)
        assertEquals(listOf(DEFAULT_CATALOG to null, other to null), gets)
        assertEquals(CatalogStatus.INCOMPATIBLE, app.status.value)
        prefs.setShareDiscoveries(true, original)
        assertNull(prefs.destination(session))
        prefs.setShareDiscoveries(true, visit.server)
        assertTrue(prefs.destination(session)!!.reported.isEmpty())
        prefs.acknowledge(visit.server, setOf("com.mirror"))
        response = { Download.Body(body("mirror"), tag) }
        app.refresh()
        assertEquals(setOf("com.mirror"), dao.state.value.keys)
        app.save(visit.server, DEFAULT_CATALOG)
        runCurrent()
        val returned = prefs.readCatalog().server
        assertNotEquals(original, returned)
        assertNull(prefs.destination(session))
        prefs.setShareDiscoveries(true, returned)
        assertEquals(setOf("com.old"), prefs.destination(session)!!.reported)
        app.save(returned, other)
        runCurrent()
        assertTrue(gets.all { it.second == null })
        prefs.setShareDiscoveries(true, prefs.readCatalog().server)
        assertEquals(setOf("com.mirror"), prefs.destination(session)!!.reported)
    }

    @Test fun pendingAcrossBothCrashPointsRecoversWithoutWorkerDownload() = runTest {
        optIn()
        val app = service()
        app.refresh()
        failReset = true
        assertTrue(runCatching { app.save(original, other) }.isFailure)
        assertTrue(prefs.readCatalog().pending)
        assertNull(prefs.destination(session))
        assertTrue(dao.state.value.containsKey("com.remote"))
        assertTrue(runCatching { service().refresh() }.isFailure)
        failReset = false
        afterWrite = { store.failingWrites = true }
        assertTrue(runCatching { service().recover() }.isFailure)
        assertTrue(prefs.readCatalog().pending)
        assertEquals(setOf("com.seed"), dao.state.value.keys)
        store.failingWrites = false
        afterWrite = {}
        service().recover()
        assertFalse(prefs.readCatalog().pending)
        assertEquals(1, gets.size)
        service().refresh()
        assertEquals(other to null, gets.last())
    }

    @Test fun observerOfInterruptedGetGetsLocalFailureWhenSaveFails() = runTest {
        val app = service()
        response = { awaitCancellation() }
        val observer = async { runCatching { app.refresh() }.exceptionOrNull() }
        runCurrent()
        store.failingWrites = true
        assertTrue(runCatching { app.save(original, other) }.isFailure)
        runCurrent()
        assertTrue(observer.await() is IllegalStateException)
        assertEquals(original, prefs.readCatalog().server)
    }

    @Test fun cancelledObserverFollowsEvenAFastFailedReplacementOnlyOnce() = runTest {
        val app = service()
        response = { awaitCancellation() }
        val observer = async { app.refresh() }
        runCurrent()
        response = { Download.Missing }
        app.save(original, other)
        runCurrent()
        observer.await()
        assertEquals(listOf(DEFAULT_CATALOG to null, other to null), gets)
        assertEquals(CatalogStatus.INCOMPATIBLE, app.status.value)
    }

    @Test fun switchingCancelsOldGetAndNoReadErrorGuessesDefault() = runTest {
        val app = service()
        store.failingReads = 1
        assertTrue(runCatching { app.refresh() }.isFailure)
        assertTrue(gets.isEmpty())
        var stopped = false
        response = { try { awaitCancellation() } finally { stopped = true } }
        val observer = launch { app.refresh() }
        runCurrent()
        response = { Download.Body(body("second"), tag) }
        app.save(original, other)
        runCurrent()
        observer.join()
        assertTrue(stopped)
        assertEquals(listOf(DEFAULT_CATALOG to null, other to null), gets)
        assertEquals(setOf("com.second"), dao.state.value.keys)
    }
}
