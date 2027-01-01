package org.jarsi.betascout.work

import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import org.jarsi.betascout.domain.*
import org.junit.Assert.*
import org.junit.Test

class ScanNotificationTest {
    private val plan = ScanFrame(targets = (1..28).map { ScanTarget("p$it", "App $it") })
    private val joined = PageResult.Stored(LiveBetaStatus.OPEN, ObservedMembership.JOINED)

    @Test
    fun `preparation is generic and periodic never posts`() {
        assertNull(scanPost(false, plan.project()))
        val preparing = requireNotNull(scanPost(true, null))
        assertTrue(preparing.cancel)
        assertTrue(preparing.onlyOnce)
        assertNull(preparing.label)
        assertNull(preparing.total)
        assertTrue(preparing.counts.isEmpty())
        assertNull(preparing.seconds)
        assertFalse(preparing.tap)
    }

    @Test
    fun `title advances ahead of the bar and expanded values share the page projection`() {
        val one = requireNotNull(scanPost(true, ScanFrame(targets = plan.targets!!.take(1)).project()))
        assertEquals(0, one.done)
        assertEquals(1, one.total)
        assertEquals(1, one.ordinal)
        assertNull(one.seconds)
        val frame = plan.copy(pages = List(12) { joined } + PageResult.Failed, firstMs = 1, lastMs = 36001)
        val post = requireNotNull(scanPost(true, frame.project()))
        assertEquals("App 14", post.label)
        assertEquals(14, post.ordinal)
        assertEquals(28, post.total)
        assertEquals(13, post.done)
        assertEquals(45L, post.seconds)
        assertEquals(12, post.counts[ScanResult.JOINED])
        assertEquals(1, post.counts[ScanResult.FAILED])
        assertFalse(ScanResult.CLOSED in post.counts)
        assertTrue(post.cancel && post.tap && post.onlyOnce)
    }

    @Test
    fun `finishing removes the label and actions and retains the actual fraction`() {
        val end = plan.copy(pages = listOf(joined), end = ScanEnd.CANCELLED)
        val post = requireNotNull(scanPost(true, end.project()))
        assertEquals(1, post.done)
        assertEquals(1, post.ordinal)
        assertEquals(28, post.total)
        assertNull(post.label)
        assertFalse(post.tap || post.cancel)
        assertNull(post.seconds)
        val expired = requireNotNull(scanPost(true, ScanFrame(end = ScanEnd.EXPIRED).project()))
        assertTrue(expired.counts.isEmpty())
        assertFalse(expired.cancel || expired.tap)
    }

    @Test
    fun `foreground errors are isolated but cancellation propagates`() = runTest {
        assertFalse(tryForeground { error("denied") })
        assertTrue(tryForeground { })
        try {
            tryForeground { throw CancellationException() }
            fail("swallowed cancellation")
        } catch (_: CancellationException) {
            // The work must unwind.
        }
    }

    @Test
    fun `a pending tap is one shot and stale attempts cannot open`() {
        val run = ScanAttempt(UUID.randomUUID(), 7, true, false)
        val store = ScanRunStore()
        store.publish(run, ScanEvent.Admitted, 0)
        val taps = ScanTaps()
        taps.offer(run.token, store)
        assertNull(taps.take(store, 8))
        taps.offer(run.token, store)
        assertEquals(run.token, taps.take(store, 7))
        assertNull(taps.take(store, 7))
        taps.offer(run.token, store)
        run.finish(ScanEnd.COMPLETE)
        assertNull(taps.take(store, 7))
        taps.offer(run.token, store)
        assertNull(taps.pending.value)
    }
}
