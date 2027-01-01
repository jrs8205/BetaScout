package org.jarsi.betascout.work

import java.util.UUID
import kotlinx.coroutines.*
import kotlinx.coroutines.test.runTest
import org.jarsi.betascout.domain.*
import org.junit.Assert.*
import org.junit.Test

class ScanRunStoreTest {
    private val store = ScanRunStore()
    private val id = UUID.randomUUID()
    private fun attempt(manual: Boolean = true) = ScanAttempt(id, 4, manual, manual)
    private val plan = ScanEvent.Plan(listOf(ScanTarget("a", "Alpha"), ScanTarget("b", "Beta")))
    private val transition = StatusTransition("a", LiveBetaStatus.FULL, LiveBetaStatus.OPEN)
    private val page = ScanEvent.Page("a", PageResult.Stored(transition.to, ObservedMembership.NOT_JOINED),
        transition = transition)

    @Test
    fun `admitted attempts alone are visible and an old finalizer cannot touch a retry`() {
        val old = attempt()
        old.finish(ScanEnd.FAILED)
        assertNull(store.latest.value)
        val first = attempt()
        store.publish(first, ScanEvent.Admitted, 10)
        store.publish(first, plan, 11)
        store.publish(first, page, 12)
        assertSame(first, store.active(first.token, 4))
        assertNull(store.active(first.token, 5))
        val retry = attempt()
        store.publish(retry, ScanEvent.Admitted, 20)
        first.finish(ScanEnd.COMPLETE)
        assertNotEquals(first.token, retry.token)
        assertNull(store.active(first.token, 4))
        assertSame(retry, store.active(retry.token, 4))
        assertEquals(0, retry.frame.value.done)
        store.publish(retry, ScanEvent.Expired, 21)
        retry.finish(ScanEnd.COMPLETE)
        assertEquals(ScanEnd.EXPIRED, retry.frame.value.end)
        assertNull(retry.frame.value.targets)
    }

    @Test fun expiryRetainsOnlyTheTwoNumbersEvenAfterSessionDiscard() {
        for (eventFirst in listOf(true, false)) {
            val run = attempt()
            store.publish(run, ScanEvent.Admitted, 10)
            store.publish(run, plan, 11)
            store.publish(run, page, 12)
            if (eventFirst) store.publish(run, ScanEvent.Expired, 13)
            store.discardOtherSessions(null)
            val frame = run.frame.value
            assertEquals(1, frame.ordinal)
            assertEquals(ScanFrame(end = ScanEnd.EXPIRED, expiredProgress = ScanProgress(1, 2)), frame)
            assertNull(store.latest.value)
            assertNull(store.lastManual.value)
        }
    }

    @Test
    fun `periodic stop unwinds only this child and delivers committed transitions exactly once`() = runTest {
        val run = attempt(false)
        val notices = mutableListOf<StatusTransition>()
        var released = false
        val result = run.periodicPages(onStopped = {
            assertTrue(released)
            notices += it
        }) {
            store.publish(run, ScanEvent.Admitted, 0)
            store.publish(run, plan, 1)
            try {
                assertTrue(run.cancel())
                assertFalse(run.cancel())
                // A write already in progress completes after the tap.
                withContext(NonCancellable) { store.publish(run, page, 3) }
                ensureActive()
                delay(1)
                "summary"
            } finally {
                released = true
            }
        }
        assertNull(result)
        assertTrue(isActive)
        assertEquals(listOf(transition), notices)
        assertEquals(ScanEnd.CANCELLED, run.frame.value.end)
        assertEquals(0.5f, run.frame.value.fraction)
    }

    @Test
    fun `parent cancellation propagates during a fetch without taking the skipped slot path`() = runTest {
        val run = attempt(false)
        var skipped = false
        val entered = CompletableDeferred<Unit>()
        val parent = launch {
            run.periodicPages<Unit>({ skipped = true }) {
                entered.complete(Unit)
                awaitCancellation()
            }
        }
        entered.await()
        parent.cancelAndJoin()
        assertTrue(parent.isCancelled)
        assertFalse(skipped)
    }

    @Test
    fun `cancel while pacing ends this slot before another fetch`() = runTest {
        val run = attempt(false)
        val ready = CompletableDeferred<Unit>()
        val waiter = launch {
            ready.await()
            assertTrue(run.cancel())
        }
        val value = run.periodicPages<Unit>({ assertTrue(it.isEmpty()) }) {
            store.publish(run, ScanEvent.Admitted, 0)
            store.publish(run, plan, 1)
            ready.complete(Unit)
            delay(3000)
            fail("reached the next fetch")
        }
        waiter.join()
        assertNull(value)
        assertEquals(ScanEnd.CANCELLED, run.frame.value.end)
    }

    @Test
    fun `session loss drops rows cancels taps and rejects late pages`() {
        val run = attempt()
        store.publish(run, ScanEvent.Admitted, 10)
        store.publish(run, plan, 11)
        store.publish(run, page, 12)
        store.taps.offer(run.token, store)
        store.discardOtherSessions(5)
        store.publish(run, ScanEvent.Page("b", PageResult.Failed), 13)
        assertNull(run.frame.value.targets)
        assertNull(store.latest.value)
        assertNull(store.lastManual.value)
        assertNull(store.taps.pending.value)
    }

    @Test
    fun `shade cancellation may arrive before or after unwind but not for a different request`() {
        for (early in listOf(false, true)) {
            val run = attempt()
            store.publish(run, ScanEvent.Admitted, 10)
            store.publish(run, plan, 11)
            store.publish(run, page, 12)
            if (early) run.confirmCancellation(id)
            run.finish(ScanEnd.INTERRUPTED)
            if (!early) {
                run.confirmCancellation(UUID.randomUUID())
                assertEquals(ScanEnd.INTERRUPTED, run.frame.value.end)
                run.confirmCancellation(id)
            }
            assertEquals(ScanEnd.CANCELLED, run.frame.value.end)
            assertEquals(1, run.frame.value.done)
        }
        val completed = attempt()
        completed.finish(ScanEnd.COMPLETE)
        completed.confirmCancellation(id)
        assertEquals(ScanEnd.COMPLETE, completed.frame.value.end)
    }

    @Test
    fun `manual cancel once targets this request and never a completed or sealed scan`() {
        var cancelled: UUID? = null
        val run = attempt()
        run.installCancel { cancelled = run.workId }
        store.publish(run, ScanEvent.Admitted, 0)
        assertTrue(run.cancel())
        assertFalse(run.cancel())
        assertEquals(id, cancelled)
        val second = attempt()
        second.installCancel { fail() }
        store.publish(second, ScanEvent.Admitted, 1)
        store.publish(second, ScanEvent.Sealed, 2)
        assertFalse(second.cancel())
        second.finish(ScanEnd.UNRECORDED)
        assertEquals(ScanEnd.UNRECORDED, second.frame.value.end)
        assertFalse(second.cancel())
    }
}
