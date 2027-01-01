package org.jarsi.betascout.ui.scan

import java.util.UUID
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.work.ScanAttempt
import org.junit.Assert.*
import org.junit.Test

class ScanSummaryTest {
    private val targets = List(10) { ScanTarget("app.$it", "Sample $it") }
    private val open = PageResult.Stored(LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED)
    private val pages = listOf(
        open, open.copy(membership = ObservedMembership.JOINED), open.copy(live = LiveBetaStatus.FULL),
        open.copy(live = LiveBetaStatus.CLOSED), open.copy(live = LiveBetaStatus.UNKNOWN),
        open.copy(live = LiveBetaStatus.NO_PROGRAM), PageResult.Failed, open,
    )
    private val catalog = mapOf("app.4" to KnownBetaStatus.UNKNOWN)
    private val ended = ScanFrame(targets, pages, end = ScanEnd.CANCELLED, admittedMs = 0, endedMs = 671_900)

    @Test fun durationStartsAtAdmissionAndStopsOnceEvenWithOnePage() {
        val attempt = ScanAttempt(UUID.randomUUID(), 1, manual = true, full = false)
        attempt.accept(ScanEvent.Admitted, 13_000)
        attempt.accept(ScanEvent.Plan(targets.take(1)), 14_000)
        attempt.accept(ScanEvent.Page("app.0", open), 18_000)
        attempt.finish(ScanEnd.COMPLETE, 23_999)
        attempt.finish(ScanEnd.FAILED, 42_000)
        val frame = attempt.frame.value
        assertEquals(13_000L, frame.admittedMs)
        assertEquals(23_999L, frame.endedMs)
        assertEquals(18_000L, frame.firstMs)
        assertEquals(ScanSummary(ScanEnd.COMPLETE, 1, 1, 10, mapOf(ScanChoice.OPEN to 1)), frame.project().summary())
        assertNull(frame.copy(endedMs = null).project().summary()!!.seconds)
        assertEquals(0L, frame.copy(endedMs = 1).project().summary()!!.seconds)
    }

    @Test fun everyEndedPlanHasExactlyOneBucketForEachRow() {
        for (end in ScanEnd.entries - ScanEnd.EXPIRED) {
            val view = ended.copy(end = end).project(catalog = catalog)
            val summary = requireNotNull(view.summary())
            assertEquals(end, summary.end)
            assertEquals(8, summary.checked)
            assertEquals(10, summary.total)
            assertEquals(671L, summary.seconds)
            assertEquals(10, summary.counts.values.sum())
            assertEquals(ScanChoice.entries.drop(1), summary.counts.keys.toList())
            assertEquals(listOf(2, 1, 1, 1, 1, 1, 1, 2), summary.counts.values.toList())
        }
        val untouched = ended.copy(pages = emptyList()).project().summary()!!
        assertEquals(mapOf(ScanChoice.UNCHECKED to 10), untouched.counts)
        assertEquals(0, untouched.checked)
        val failed = ended.copy(end = ScanEnd.FAILED, pages = List(10) { PageResult.Failed })
        assertEquals(mapOf(ScanChoice.FAILED to 10), failed.project().summary()!!.counts)
    }

    @Test fun noSummaryOrFilterUntilTheRunEndsWithRows() {
        val running = ended.copy(end = null, endedMs = null).project()
        assertNull(running.summary())
        assertNull(ended.copy(end = ScanEnd.EXPIRED).project().summary())
        assertNull(ScanFrame(end = ScanEnd.INTERRUPTED).project().summary())
        assertNull(ScanFrame(targets = emptyList(), end = ScanEnd.COMPLETE).project().summary())
        for (choice in ScanChoice.entries) {
            assertEquals(ScanChoice.ALL, running.summary().resolve(choice))
            assertEquals(targets.indices.toList(), running.rowIndices(choice))
        }
    }

    @Test fun filtersUseOriginalIndicesAndToggleOrAllClearsTheChoice() {
        val view = ended.project(catalog = catalog)
        val expected = listOf(targets.indices.toList(), listOf(0, 7), listOf(1), listOf(2), listOf(3),
            listOf(4), listOf(5), listOf(6), listOf(8, 9))
        for ((i, choice) in ScanChoice.entries.withIndex()) {
            assertEquals(choice, view.summary().resolve(choice))
            assertEquals(expected[i], view.rowIndices(choice))
            assertEquals(choice, ScanChoice.ALL.toggle(choice))
            assertEquals(ScanChoice.ALL, choice.toggle(choice))
            assertEquals(ScanChoice.ALL, choice.toggle(ScanChoice.ALL))
        }
        assertEquals(ScanChoice.FULL, ScanChoice.OPEN.toggle(ScanChoice.FULL))
    }

    @Test fun newMarksAndCatalogChangesCannotLeaveAnEmptyFilter() {
        val changed = ended.project(mapOf("app.0" to UserBetaState.JOINED, "app.7" to UserBetaState.JOINED))
        for (gone in listOf(ScanChoice.OPEN, ScanChoice.BETA)) {
            assertEquals(ScanChoice.ALL, changed.summary().resolve(gone))
            assertEquals(targets.indices.toList(), changed.rowIndices(gone))
        }
        assertEquals(listOf(0, 1, 7), changed.rowIndices(ScanChoice.JOINED))
    }
}
