package org.jarsi.betascout.data.betadb

import java.io.File
import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.jarsi.betascout.data.db.*
import org.jarsi.betascout.data.remote.*
import org.jarsi.betascout.data.repo.FakeBetaProgramDao
import org.jarsi.betascout.domain.BetaSource
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class CatalogProviderTest {
    @get:Rule val folder = TemporaryFolder()
    private val dir get() = folder.root
    private val file get() = File(dir, "catalog.pair")
    private val mark get() = File(dir, "catalog.state")
    private val dao = FakeBetaProgramDao()
    private val tags = mutableListOf<String?>()
    private val files = mutableListOf<String>()
    private var now = 0L
    private var parses = 0
    private var writes = 0
    private var failure: Exception? = null
    private var failCache = false
    private var failMark = false
    private var noDelete = false
    private var during: suspend () -> Unit = {}
    private var parseThread: Thread? = null
    private var seed = body("seed", 5)
    private fun body(name: String, time: Long = 20) =
        """{"version":3,"generatedAt":$time,"columns":["packageName","reports"],"programs":[["com.$name",0]]}"""
    private val tag = "W/\"first\""
    private var reply: Download = Download.Body(body("one"), tag)
    private fun provider() = CatalogProvider(
        object : BetaProgramDao by dao {
            override suspend fun replaceAll(programs: List<BetaProgramEntity>) {
                writes++
                failure?.let { throw it }
                dao.replaceAll(programs)
            }
        },
        CatalogFiles(dir, dir, write = { f, text ->
            if ((failCache && f == file) || (failMark && f == mark)) throw IOException()
            files += f.name
            f.writeTextAtomically(text)
        }, remove = { !noDelete && it.delete() }, log = {}),
        { seed }, { _, t -> tags += t; during(); reply }, { now },
    ) { text, source -> parses++; parseThread = Thread.currentThread(); SlimCatalog.parse(text, source) }

    private fun row(name: String, source: BetaSource = BetaSource.REMOTE) {
        assertEquals(listOf("com.$name"), dao.state.value.keys.toList())
        assertEquals(source, dao.state.value.values.single().source)
    }

    @Test fun firstRequestSeesUnconfirmedBundleAndReplacesIt() = runTest {
        val p = provider()
        during = {
            row("seed", BetaSource.BUNDLED)
            assertNull(p.snapshot()?.identity)
            assertEquals(0L, p.snapshot()?.details?.get("com.seed")?.reports)
            assertNull(tags.last())
            assertFalse(file.exists())
        }
        p.refresh()
        row("one")
        assertNotNull(p.snapshot()?.identity)
    }

    @Test fun offlineUpgradeReplacesOnlyOldBundledRowsOnce() = runTest {
        reply = Download.Failed
        seed = body("obsolete")
        provider().refresh()
        row("obsolete", BetaSource.BUNDLED)
        assertTrue(mark.delete()) // A released installation has no slim proof.
        seed = body("new")
        provider().refresh()
        row("new", BetaSource.BUNDLED)
        val before = writes to parses
        files.clear()
        provider().refresh()
        assertTrue(files.isEmpty())
        assertEquals(before, writes to parses)
        seed = body("next")
        provider().refresh()
        row("next", BetaSource.BUNDLED)
    }

    @Test fun offlineBundleCannotDisplaceRemoteRowsEvenWithoutProof() = runTest {
        provider().refresh()
        mark.delete()
        file.delete()
        reply = Download.Failed
        provider().refresh()
        row("one")
        assertEquals(2, writes)
    }

    @Test fun offlineServerSwitchAlsoTracksBundleRevisions() = runTest {
        val visit = CatalogServer(revision = "other")
        provider().reset(visit)
        reply = Download.Failed
        files.clear()
        provider().refresh(visit)
        assertTrue(files.isEmpty())
        seed = body("later")
        provider().refresh(visit)
        row("later", BetaSource.BUNDLED)
    }

    @Test fun refusedTagSavesBytesButCannotValidateTheGoodCopy() = runTest {
        val p = provider()
        p.refresh()
        now += 3_600_000
        val old = file.readText()
        val rejected = "\"broken\""
        reply = Download.Body("{}", rejected)
        assertEquals(CatalogStatus.INCOMPATIBLE, p.refresh())
        reply = Download.Same(null)
        repeat(2) { assertEquals(CatalogStatus.INCOMPATIBLE, p.refresh()) }
        assertEquals(listOf(null, tag, rejected, rejected), tags)
        assertEquals(old, file.readText())
        row("one")
        reply = Download.Body(body("fixed"), "\"fixed\"")
        p.refresh()
        now += 3_600_000
        reply = Download.Same(null)
        assertEquals(CatalogStatus.READY, p.refresh())
        assertEquals("\"fixed\"", tags.last())
        row("fixed")
    }

    @Test fun refusedTagWorksWithoutAPairAndNeverCrossesVisitsOrRestarts() = runTest {
        val p = provider()
        reply = Download.Body("{}", tag)
        p.refresh()
        reply = Download.Same(tag)
        assertEquals(CatalogStatus.INCOMPATIBLE, p.refresh())
        assertEquals(tag, tags.last())
        row("seed", BetaSource.BUNDLED)
        provider().refresh()
        assertNull(tags.last())
        val visit = CatalogServer(revision = "new")
        p.refresh(visit)
        assertNull(tags.last())
    }

    @Test fun coldSnapshotDecodesOffCallerDuringHeldFetch() = runBlocking {
        provider().refresh()
        val cold = provider()
        val started = CompletableDeferred<Unit>()
        val release = CompletableDeferred<Unit>()
        during = { started.complete(Unit); release.await() }
        reply = Download.Same(null)
        val refresh = async { cold.refresh() }
        started.await()
        val caller = Thread.currentThread()
        try {
            val index = withTimeoutOrNull(2000) { cold.snapshot() }
            assertEquals(0L, index?.details?.get("com.one")?.reports)
            assertNotSame(caller, parseThread)
            assertFalse(refresh.isCompleted)
        } finally {
            release.complete(Unit)
        }
        assertEquals(CatalogStatus.READY, refresh.await())
    }

    @Test fun markerFailureInvalidatesPresentProofBeforeReplacement() = runTest {
        provider().refresh()
        failMark = true
        reply = Download.Body(body("new"), "\"new\"")
        provider().refresh()
        assertFalse(mark.exists())
        row("new")
        reply = Download.Failed
        provider().refresh()
        assertNull(tags.last())
    }

    @Test fun irremovableProofBlocksReplacementWhenMarkerFails() = runTest {
        provider().refresh()
        failMark = true
        noDelete = true
        reply = Download.Body(body("new"), "\"new\"")
        assertTrue(runCatching { provider().refresh() }.exceptionOrNull() is IllegalStateException)
        assertEquals(2, writes)
        row("one")
        reply = Download.Same(tag)
        provider().refresh()
        assertEquals(tag, tags.last())
    }

    @Test fun coldProofNeedsExactCountOnBothSidesOfRequest() = runTest {
        reply = Download.Body(body("one").replace("]]", """],["com.two",0]]"""), tag)
        provider().refresh()
        val pair = dao.state.value
        assertEquals(2, pair.size)
        val extra = pair.values.first().copy(packageName = "com.extra")
        for (different in listOf(pair - "com.one", pair + ("com.extra" to extra))) {
            dao.state.value = different
            reply = Download.Failed
            provider().refresh()
            assertNull(tags.last())
            dao.state.value = pair
            reply = Download.Same(tag)
            during = { dao.state.value = different }
            provider().refresh()
            assertEquals(listOf(tag, null), tags.takeLast(2))
            assertEquals(different, dao.state.value)
            during = {}
        }
    }

    @Test fun weakTagColdAndWarm304DoNoWork() = runTest {
        val p = provider()
        p.refresh()
        row("one")
        assertEquals(listOf("catalog.state", "catalog.state", "catalog.state", "catalog.state", "catalog.pair"), files)
        files.clear()
        now = 3_599_999
        p.refresh()
        now++
        reply = Download.Same("\"first\"")
        p.refresh()
        now++
        p.refresh()
        reply = Download.Same(null)
        val cold = provider()
        cold.refresh()
        assertEquals(listOf(null, tag, tag), tags)
        assertEquals(2, writes)
        assertEquals(2, parses)
        assertTrue(files.isEmpty())
        assertEquals(0L, cold.snapshot()!!.details.getValue("com.one").reports)
    }

    @Test fun sameBodyCanRotateOrLoseItsTagWithoutReplacingRows() = runTest {
        provider().refresh()
        reply = Download.Body(body("one"), "\"next\"")
        provider().refresh()
        reply = Download.Body(body("one"), null)
        provider().refresh()
        provider().refresh()
        assertEquals(listOf(null, tag, "\"next\"", null), tags)
        assertEquals(2, writes)
    }

    @Test fun incompatibleOrBrokenNeverOverwritesOrStartsAnHour() = runTest {
        val p = provider()
        p.refresh()
        val previous = file.readText()
        now += 3_600_000
        for (error in listOf(Download.Missing, Download.Body("{}", tag), Download.Body("bad", tag),
            Download.Body("""{"version":2,"programs":[{"packageName":"com.a"}]}""", tag), Download.Failed)) {
            reply = error
            assertNotEquals(CatalogStatus.READY, p.refresh())
            row("one")
            assertEquals(previous, file.readText())
        }
        assertEquals(6, tags.size)
        reply = Download.Body(body("older", 1), null)
        p.refresh()
        row("older")
    }

    @Test fun unsolicitedAndConflicting304NeverBuyFreshness() = runTest {
        reply = Download.Same(null)
        val p = provider()
        p.refresh()
        row("seed", BetaSource.BUNDLED)
        reply = Download.Body(seed, tag)
        p.refresh()
        row("seed")
        now += 3_600_000
        reply = Download.Same("\"other\"")
        p.refresh()
        p.refresh()
        assertEquals(listOf(null, null, tag, null, tag, null), tags)
    }

    @Test fun failedOrCancelledTransactionLeavesOldPairAndRetriesCandidate() = runTest {
        provider().refresh()
        val previous = file.readText()
        for (e in listOf(IOException(), CancellationException())) {
            val p = provider()
            failure = e
            reply = Download.Body(body("two"), "\"two\"")
            assertSame(e, runCatching { p.refresh() }.exceptionOrNull())
            assertEquals("pending", mark.readText())
            assertEquals(previous, file.readText())
            row("one")
        }
        val retry = provider()
        runCatching { retry.refresh() }
        failure = null
        reply = Download.Failed
        val before = tags.size
        retry.refresh()
        assertEquals(before, tags.size)
        row("two")
        provider().refresh()
        assertEquals("\"two\"", tags.last())
    }

    @Test fun noWritableMarkerCanStillInvalidateByRemovingProofAlone() = runTest {
        provider().refresh()
        failMark = true
        failCache = true
        noDelete = true
        mark.delete()
        reply = Download.Body(body("new"), tag)
        provider().refresh()
        row("new")
        reply = Download.Failed
        provider().refresh()
        assertNull(tags.last())
        row("new")
    }

    @Test fun failedCacheAndDeleteCannotRollBackEvenAfterRestart() = runTest {
        provider().refresh()
        failCache = true
        noDelete = true
        reply = Download.Body(body("two"), "\"new\"")
        val p = provider()
        p.refresh()
        row("two")
        now += 3_600_000
        reply = Download.Failed
        p.refresh()
        assertEquals("\"new\"", tags.last())
        provider().refresh()
        assertNull(tags.last())
        row("two")
        noDelete = false
        reply = Download.Body(body("three"), tag)
        provider().refresh()
        assertFalse(file.exists())
        row("three")
    }

    @Test fun restartAtEachBoundaryWithPopulatedTableForcesUnconditional() = runTest {
        provider().refresh()
        val old = file.readText()
        reply = Download.Body(body("two"), "\"two\"")
        provider().refresh()
        val current = mark.readText()
        reply = Download.Failed
        for (state in listOf("pending", current, null, "torn")) {
            file.writeText(old)
            if (state == null) mark.delete() else mark.writeText(state)
            provider().refresh()
            assertNull(tags.last())
            row("two")
        }
        mark.writeText(current)
        file.writeText("bad")
        provider().refresh()
        assertNull(tags.last())
        row("two")
        file.delete()
        provider().refresh()
        assertNull(tags.last())
        row("two")
    }

    @Test fun emptiedTableRecoversFromMemoryDiskThenSeed() = runTest {
        val p = provider()
        p.refresh()
        reply = Download.Failed
        dao.state.value = emptyMap()
        p.refresh()
        row("one")
        assertEquals(1, tags.size)
        dao.state.value = emptyMap()
        provider().refresh()
        row("one")
        file.writeText("bad")
        dao.state.value = emptyMap()
        failMark = true
        provider().refresh()
        row("seed", BetaSource.BUNDLED)
    }

    @Test fun lossDuring304IsRepaired() = runTest {
        provider().refresh()
        reply = Download.Same(null)
        during = { dao.state.value = emptyMap() }
        provider().refresh()
        row("one")
        assertEquals(3, writes)
    }

    @Test fun legacyAheadRecoveredOnlyAtOriginalServerAndOnlyWithFloor() = runTest {
        val legacy = File(dir, "catalog_cache.json")
        val floor = File(dir, "catalog_applied_version")
        reply = Download.Failed
        provider().refresh()
        mark.delete()
        legacy.writeText("""{"version":2,"generatedAt":10,"programs":[{"packageName":"com.old"}]}""")
        for (value in listOf("11", "broken")) {
            floor.writeText(value)
            provider().refresh()
            row("seed", BetaSource.BUNDLED)
        }
        floor.writeText("9")
        provider().refresh()
        row("old")
        reply = Download.Body(body("new", 1), tag)
        provider().refresh()
        row("new")
        reply = Download.Failed
        provider().refresh()
        row("new")
        dao.state.value = emptyMap()
        provider().refresh(CatalogServer(revision = "returned"))
        row("seed", BetaSource.BUNDLED)
        assertTrue(tags.all { it == null || it == tag })
        assertNull(tags.last())
    }

    @Test fun recoveredLegacyCanRestoreEmptyAgainAndNeverOverwritesPopulated() = runTest {
        val old = File(dir, "catalog_cache.json")
        old.writeText("""{"version":2,"generatedAt":10,"programs":[{"packageName":"com.old"}]}""")
        reply = Download.Missing
        val p = provider()
        p.refresh()
        row("old")
        dao.state.value = emptyMap()
        p.refresh()
        row("old")
        old.writeText("""{"version":2,"generatedAt":11,"programs":[{"packageName":"com.other"}]}""")
        provider().refresh()
        row("old")
    }

    @Test fun pendingWithServerRowsCannotRestoreOlderLegacyCache() = runTest {
        reply = Download.Body(body("new"), tag)
        provider().refresh()
        row("new")
        mark.writeText("pending")
        assertTrue(file.delete())
        File(dir, "catalog_cache.json").writeText("""{"version":2,"generatedAt":3,"programs":[{"packageName":"com.old"}]}""")
        File(dir, "catalog_applied_version").writeText("3")
        reply = Download.Failed
        provider().refresh()
        row("new")
    }

    @Test fun pendingWithoutPairRetriesInterruptedLegacyRecovery() = runTest {
        mark.writeText("pending")
        File(dir, "catalog_cache.json").writeText("""{"version":2,"generatedAt":3,"programs":[{"packageName":"com.old"}]}""")
        reply = Download.Failed
        provider().refresh()
        row("old")
    }

    @Test fun emptyLegacyRecoveryIgnoresOrphanedVersion() = runTest {
        File(dir, "catalog_cache.json").writeText("""{"version":2,"generatedAt":3,"programs":[{"packageName":"com.old"}]}""")
        File(dir, "catalog_applied_version").writeText("42")
        reply = Download.Failed
        provider().refresh()
        row("old")
        provider().refresh()
        row("old")
    }
}
