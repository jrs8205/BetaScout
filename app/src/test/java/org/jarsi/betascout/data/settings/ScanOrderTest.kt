package org.jarsi.betascout.data.settings

import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import androidx.work.WorkInfo
import java.io.IOException
import java.util.UUID
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import org.jarsi.betascout.domain.PlaySession
import org.jarsi.betascout.ui.scan.FailedRequest
import org.jarsi.betascout.ui.scan.UnknownFailureWatch
import org.jarsi.betascout.ui.scan.asFailedRequest
import org.jarsi.betascout.ui.scan.unrecordedFailure
import org.jarsi.betascout.work.BetaScanWorker
import org.junit.Assert.assertEquals
import org.junit.Assert.assertNull
import org.junit.Assert.assertTrue
import org.junit.Test

/**
 * The place of an outcome the store would not take. It travels in the request's
 * work result instead, and a place of 0 there means "not known" — such a
 * stand-in needs a separate record to retire. So order should be known whenever it
 * can be: the process needs the store only to find out where it starts.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class ScanOrderTest {

    private val session = PlaySession("user@example.com", "SID=plain", generation = 1)

    private fun TestScope.settings(store: DataStore<Preferences>) =
        SettingsRepository(store, SessionCookieCipher(), io = StandardTestDispatcher(testScheduler))

    @Test
    fun `an outcome the store takes neither as a record nor as a read still gets its place`() = runTest {
        // The process has recorded a scan before, so it knows where it counts
        // from. Then the store fails altogether: the refusal cannot be
        // written, and the read that used to be made for its order fails too.
        val store = FlakyStore()
        val settings = settings(store)
        store.edit { SessionPrefs.signIn(it, "user@example.com", "SID=plain") }
        settings.saveScanDone(session, settings.scanTicket(), summary = null, ordersOnRecord = 0)
        val refused = settings.scanTicket()
        store.failingWrites = true
        store.failingReads = Int.MAX_VALUE
        val written = runCatching { settings.saveScanRefusal(session, "scan_failed", refused, ordersOnRecord = 0) }

        val order = settings.scanOrder(refused, ordersOnRecord = 0)

        assertTrue("was $written", written.exceptionOrNull() is IOException)
        assertEquals(2L, order)
    }

    @Test
    fun `a scan that gets through afterwards retires the stand-in of that outcome`() = runTest {
        // The whole way round: with its place known, the failed request is
        // answered by the background scan that gets through once the store
        // works again. An unknown order needs a separate record.
        val store = FlakyStore()
        val settings = settings(store)
        store.edit { SessionPrefs.signIn(it, "user@example.com", "SID=plain") }
        settings.saveScanDone(session, settings.scanTicket(), summary = null, ordersOnRecord = 0)
        val refused = settings.scanTicket()
        store.failingWrites = true
        store.failingReads = Int.MAX_VALUE
        val request = FailedRequest(
            sessionGeneration = session.generation,
            outcome = BetaScanWorker.OUTCOME_UNRECORDED,
            code = "scan_failed",
            order = settings.scanOrder(refused, ordersOnRecord = 0) ?: 0L,
        )

        store.failingWrites = false
        store.failingReads = 0
        settings.saveScanDone(session, settings.scanTicket(), summary = null, ordersOnRecord = request.order)
        val done = settings.scanDone.first()

        assertEquals(ScanDone("user@example.com", order = 3), done)
        assertNull(unrecordedFailure(listOf(request), session, done))
    }

    @Test
    fun `recovering work history places a new completion above an older failed request`() = runTest {
        val store = FlakyStore()
        val settings = settings(store)
        store.edit {
            SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader)
            ScanOutcomes.recordDone(it, session.accountKey, 10, null)
        }
        val failure = FailedRequest(session.generation, BetaScanWorker.OUTCOME_UNRECORDED, "scan_failed", 14)
        suspend fun runScan(history: suspend () -> Long) {
            val base = settings.priorScanOrder(history) ?: return
            settings.saveScanDone(session, settings.scanTicket(), summary = null, ordersOnRecord = base)
        }

        runScan { throw IOException("work history unavailable") }
        runScan { 14 }
        val done = settings.scanDone.first()
        assertNull(unrecordedFailure(listOf(failure), session, done))
        assertEquals(15L, done?.order)
        assertEquals(14L, settings.priorScanOrder { error("the base was already established") })
    }

    @Test
    fun `before the process has counted anything, an unreadable store leaves the place unknown`() = runTest {
        // Nothing to go by: where this process starts is not settled, and
        // cannot be without the store.
        val store = FlakyStore(failingReads = Int.MAX_VALUE)

        assertNull(settings(store).scanOrder(1, ordersOnRecord = 0))
    }

    @Test
    fun stalledHistoryTimesOutWithoutSettingTheBaseOrSwallowingCancellation() = runTest {
        val settings = settings(FlakyStore())
        val result = settings.priorScanOrder {
            kotlinx.coroutines.delay(5_001)
            42
        }
        assertNull(result)
        assertEquals(5_000L, testScheduler.currentTime)
        assertNull(settings.priorScanOrder { throw IOException("history") })
        val cancelled = runCatching { settings.priorScanOrder { throw kotlinx.coroutines.CancellationException() } }
        assertTrue(cancelled.exceptionOrNull() is kotlinx.coroutines.CancellationException)
        assertEquals(14L, settings.priorScanOrder { 14 })
    }

    @Test
    fun unknownFailureIsRetiredByNewCompletionEvenAfterRestart() = runTest {
        val store = FlakyStore()
        store.edit { SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader) }
        val id = java.util.UUID.randomUUID()
        val second = java.util.UUID.randomUUID()
        val initial = settings(store)
        initial.saveScanDone(session, initial.scanTicket(), null, 8)
        assertTrue(initial.watchUnknownFailure(session, id).first())
        // The completion already present when work first appeared is old.
        val restarted = settings(store)
        assertTrue(restarted.watchUnknownFailure(session, id).first())
        assertEquals(false, restarted.watchUnknownFailure(session.copy(generation = 99), id).first())
        restarted.saveScanDone(session, restarted.scanTicket(), null, 0)
        assertEquals(false, restarted.watchUnknownFailure(session, id).first())
        assertEquals(id.toString(), store.data.first()[UnknownFailure.key])
        assertEquals(false, settings(store).watchUnknownFailure(session, id).first())
        store.failingWrites = true
        assertEquals(false, settings(store).watchUnknownFailure(session, id).first())
        store.failingWrites = false
        assertTrue(settings(store).watchUnknownFailure(session, second).first())
        restarted.clearPlaySession()
        assertNull(store.data.first()[UnknownFailure.key])
        assertEquals(false, settings(store).watchUnknownFailure(session, second).first())
    }

    @Test
    fun firstSightUsesTheStoredCompletionAndRespectsEventOrder() = runTest {
        val store = FlakyStore()
        store.edit {
            SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader)
            ScanOutcomes.recordDone(it, session.accountKey, 15, null)
        }
        val id = java.util.UUID.randomUUID()
        val settings = settings(store)
        assertTrue(settings.watchUnknownFailure(session, id).first())
        assertEquals("$id:1:15", store.data.first()[UnknownFailure.key])
        store.edit {
            val failure = UnknownFailure()
            failure.retire(it, 2, 20)
            failure.retire(it, 1, 14)
        }
        assertTrue(settings.watchUnknownFailure(session, id).first())
        settings.saveScanRefusal(session, "scan_failed", settings.scanTicket(), 0)
        assertEquals(false, settings.watchUnknownFailure(session, id).first())
        assertEquals("scan_failed", settings.scanRefusal.first()?.code)
        assertEquals(false, settings(store).watchUnknownFailure(session, id).first())
        assertTrue(settings.watchUnknownFailure(session, java.util.UUID.randomUUID()).first())
        store.edit { SessionPrefs.signIn(it, "other@example.test", "SID=other") }
        assertNull(store.data.first()[UnknownFailure.key])
    }

    @Test
    fun completionDuringAFirstSightWriteFailureStillAnswersIt() = runTest {
        val store = FlakyStore()
        val settings = settings(store)
        store.edit { SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader) }
        val id = java.util.UUID.randomUUID()
        store.failingWrites = true
        assertTrue(settings.watchUnknownFailure(session, id).first())
        store.failingWrites = false
        settings.saveScanDone(session, settings.scanTicket(), null, 0)
        assertEquals(false, settings.watchUnknownFailure(session, id).first())
        assertEquals(id.toString(), store.data.first()[UnknownFailure.key])
        assertEquals(false, settings(store).watchUnknownFailure(session, id).first())
    }

    @Test
    fun newFailureReplacesAnUnwritableOne() = runTest {
        val store = FlakyStore()
        val settings = settings(store)
        store.edit { SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader) }
        store.failingWrites = true
        assertTrue(settings.watchUnknownFailure(session, java.util.UUID.randomUUID()).first())
        store.failingWrites = false
        val second = java.util.UUID.randomUUID()
        assertTrue(settings.watchUnknownFailure(session, second).first())
        settings.saveScanDone(session, settings.scanTicket(), null, 0)
        assertEquals(false, settings.watchUnknownFailure(session, second).first())
    }

    @Test
    fun supersededScanCannotDecideForAnotherSignIn() = runTest {
        val store = FlakyStore()
        val settings = settings(store)
        repeat(2) { store.edit { SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader) } }
        assertEquals(false, settings.expireScanSession(session) { error("stale expiry") })
        val current = session.copy(generation = 2)
        assertTrue(settings.expireScanSession(current) { true })
        assertEquals(true, settings.readReloginNoticeState()?.owed)
    }

    @Test
    fun workHistoryAndSignInCanArriveInEitherOrder() = runTest {
        val store = FlakyStore()
        store.edit { SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader) }
        val settings = settings(store)
        fun report() = checkNotNull(
            WorkInfo(
                UUID.randomUUID(), WorkInfo.State.FAILED,
                setOf(BetaScanWorker.sessionTag(session.generation)),
            ).asFailedRequest(),
        )
        val first = report()
        val second = report()
        var updates = 0
        val watch = UnknownFailureWatch(backgroundScope, settings) { updates++ }
        watch.update(null, listOf(first))
        runCurrent()
        assertNull(watch.visibleId)
        watch.update(session, listOf(first))
        runCurrent()
        assertEquals(first.workId, watch.visibleId)
        assertEquals(1, updates)
        settings.saveScanDone(session, settings.scanTicket(), null, 0)
        runCurrent()
        assertNull(watch.visibleId)
        assertEquals(2, updates)

        watch.update(session, emptyList())
        watch.update(session, listOf(second))
        runCurrent()
        assertEquals(second.workId, watch.visibleId)
        watch.update(session.copy(generation = 2), listOf(second))
        runCurrent()
        assertNull(watch.visibleId)
    }

    @Test
    fun completionBeforeRetryRetiresASightingEvenWhenTheFallbackReadFailed() = runTest {
        val store = FlakyStore()
        store.edit { SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader) }
        val settings = settings(store)
        val id = UUID.randomUUID()
        store.failingWrites = true
        store.failingReads = 1
        val visible = mutableListOf<Boolean>()
        backgroundScope.launch { settings.watchUnknownFailure(session, id).collect { visible += it } }
        runCurrent()
        assertEquals(0, store.failingReads)
        assertTrue(visible.isEmpty())

        store.failingWrites = false
        settings.saveScanDone(session, settings.scanTicket(), null, 0)
        advanceTimeBy(1_000)
        runCurrent()
        assertEquals(listOf(false), visible)
        assertEquals(false, settings(store).watchUnknownFailure(session, id).first())
    }

    @Test
    fun completionDuringTheFallbackReadRetiresTheSighting() = runTest {
        val store = FlakyStore()
        store.edit { SessionPrefs.signIn(it, session.accountEmail, session.cookieHeader) }
        val releaseRead = CompletableDeferred<Unit>()
        val settings = settings(object : DataStore<Preferences> by store {
            override val data = flow {
                releaseRead.await()
                emitAll(store.data)
            }
        })
        val id = UUID.randomUUID()
        store.failingWrites = true
        val visible = mutableListOf<Boolean>()
        backgroundScope.launch { settings.watchUnknownFailure(session, id).collect { visible += it } }
        runCurrent()
        store.failingWrites = false
        settings.saveScanDone(session, settings.scanTicket(), null, 0)
        releaseRead.complete(Unit)
        runCurrent()
        assertEquals(listOf(false), visible)
    }
}
