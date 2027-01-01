package org.jarsi.betascout.domain

import org.junit.Assert.*
import org.junit.Test

class ScanFrameTest {
    private val targets = (1..5).map { ScanTarget("p$it", "App $it") }
    private val plan = ScanFrame(targets = targets)
    private val open = PageResult.Stored(LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED)

    @Test fun fractionRequiresANonemptyPlan() {
        assertFalse(ScanFrame().showFraction)
        assertFalse(ScanFrame(targets = emptyList()).showFraction)
        assertTrue(plan.showFraction)
    }

    @Test fun counterShowsTheCurrentAppOnlyWhileOneIsBeingChecked() {
        val jobs = List(27) { ScanTarget("app.$it", "Sample $it") }
        val run = ScanFrame(targets = jobs)
        assertEquals(0, ScanFrame().ordinal)
        for (done in listOf(0, 13, 26)) {
            val frame = run.copy(pages = List(done) { open })
            assertEquals(done + 1, frame.ordinal)
            assertEquals(done, frame.done)
            assertEquals(done / 27f, frame.fraction)
            assertEquals(done, frame.project().counts[ScanResult.OPEN])
            assertEquals(done, frame.next(ScanEvent.Sealed, 1).ordinal)
            for (end in ScanEnd.entries) {
                assertEquals(end.name, done, frame.copy(end = end).ordinal)
                assertEquals(end.name, done, frame.copy(stop = end).ordinal)
            }
        }
        assertEquals(27, run.copy(pages = List(27) { open }).ordinal)
    }

    @Test
    fun `one immutable page list drives all counters including later manual edits`() {
        var frame = plan
        val pages = listOf(open.copy(membership = ObservedMembership.JOINED), open,
            PageResult.Failed, open.copy(live = LiveBetaStatus.CLOSED), open.copy(live = LiveBetaStatus.NO_PROGRAM))
        for ((i, page) in pages.withIndex()) {
            val old = frame
            frame = frame.next(ScanEvent.Page(targets[i].packageName, page), i * 3000L)
            assertEquals(i, old.pages.size)
            val ui = frame.project()
            assertEquals(i + 1, ui.counts.values.sum())
            assertEquals(targets.getOrNull(i + 1), frame.current)
            assertEquals(i >= 2, ScanResult.FAILED in ui.counts)
            assertEquals(i >= 3, ScanResult.CLOSED in ui.counts)
            assertEquals(if (i == 0) 0 else 1, ui.counts[ScanResult.OPEN])
            assertEquals(0, ui.counts[ScanResult.FULL])
        }
        val end = frame.copy(end = ScanEnd.COMPLETE)
        val changed = end.project(mapOf("p2" to UserBetaState.JOINED, "p3" to UserBetaState.JOINED))
        assertEquals(2, changed.counts[ScanResult.JOINED])
        assertEquals(ScanResult.FAILED, changed.results[2])
        assertEquals(1, end.project().counts[ScanResult.JOINED])
        assertEquals(5, changed.counts.values.sum())
    }

    @Test
    fun `estimate uses completed intervals and suppresses unsupported or stale values`() {
        val first = plan.next(ScanEvent.Page("p1", open), 8000)
        assertNull(first.secondsLeft(9000))
        val second = first.next(ScanEvent.Page("p2", PageResult.Failed), 32000)
        assertEquals(72L, second.secondsLeft(32000))
        assertEquals(60L, second.secondsLeft(44999))
        assertEquals(40L, second.secondsLeft(64000))
        assertNull(second.secondsLeft(104000))
        assertNull(second.copy(end = ScanEnd.CANCELLED).secondsLeft(32000))
        assertNull(second.copy(lastMs = 7000).secondsLeft(7000))
        val third = second.next(ScanEvent.Page("p3", open), 36000)
        assertEquals(28L, third.secondsLeft(36000))
    }

    @Test
    fun `empty and exhausted plans close without inventing a current item or cancel target`() {
        val empty = ScanFrame().next(ScanEvent.Plan(emptyList()), 1)
        assertEquals(0, empty.total)
        assertFalse(empty.canCancel)
        assertNull(empty.current)
        val single = ScanFrame(targets = targets.take(1))
        assertTrue(single.canCancel)
        val last = single.next(ScanEvent.Page("p1", open), 100)
        assertFalse(last.canCancel)
        assertNull(last.current)
        assertEquals(1f, last.fraction)
        assertEquals(1, last.project().counts[ScanResult.OPEN])
        assertEquals(0, last.next(ScanEvent.Expired, 101).done)
    }

    @Test
    fun `stops leave untouched rows uncounted even on fifth or final failure`() {
        for (reason in listOf(ScanEnd.BLOCKED, ScanEnd.REPEATED)) {
            val frame = plan.next(ScanEvent.Page("p1", PageResult.Failed, reason), 1)
            assertNull(frame.current)
            assertEquals(reason, frame.stop)
            assertEquals(1, frame.project().counts.values.sum())
            assertEquals(0.2f, frame.fraction)
        }
        assertEquals(0f, ScanFrame(targets = emptyList()).fraction)
    }
}
