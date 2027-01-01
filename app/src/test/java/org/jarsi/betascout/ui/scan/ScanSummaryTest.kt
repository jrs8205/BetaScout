package org.jarsi.betascout.ui.scan

import androidx.compose.ui.unit.dp
import org.jarsi.betascout.R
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

    @Test fun changeChipDistinguishesOpeningsFromLossOfPlaces() {
        for (change in BetaChange.entries.filter { it.programme }) {
            val badge = change.badge
            val positive = change == BetaChange.OPENED || change == BetaChange.NEW_BETA
            assertEquals(change.name, positive, badge == org.jarsi.betascout.ui.applist.StatusBadge.OPEN)
        }
    }

    @Test fun committedChangesKeepOrderAndAllCopiesKeepTheirPlace() {
        val changes = listOf(BetaChange.FILLED, BetaChange.OPENED, BetaChange.CLOSED, BetaChange.NEW_BETA,
            BetaChange.OPENED, BetaChange.MEMBER, BetaChange.LEFT, BetaChange.FIRST)
        val frame = ended.copy(pages = changes.map { open.copy(change = it) })
        for (compact in listOf(false, true)) {
            val view = frame.project()
            val section = view.sections(ScanChoice.ALL, compact)
            assertEquals(listOf(1, 4, 3, 0, 2), section.changes)
            assertEquals(8, view.summary()!!.checked)
            assertEquals(10, section.rows.size)
            val marked = frame.project(mapOf("app.1" to UserBetaState.JOINED)).sections(ScanChoice.ALL, compact)
            assertEquals(section.changes, marked.changes)
            for (i in 0 until section.firstResult + section.rows.size) {
                val anchor = section.anchor(i, 11)
                assertEquals(i, section.indexOf(anchor))
                assertEquals(11, anchor.offset)
                if (anchor.group == ScanGroup.CHANGE || anchor.group == ScanGroup.RESULTS) {
                    assertEquals(anchor, marked.anchor(marked.indexOf(anchor), anchor.offset))
                }
            }
            assertTrue(view.sections(ScanChoice.OPEN, compact).changes.isEmpty())
            assertTrue(frame.copy(end = null).project().sections(ScanChoice.ALL, compact).changes.isEmpty())
            val noOpen = frame.copy(pages = listOf(open.copy(live = LiveBetaStatus.FULL, change = BetaChange.FILLED)))
                .project().sections(ScanChoice.ALL, compact)
            assertEquals(listOf(0), noOpen.changes)
            assertTrue(noOpen.joinNow.isEmpty())
            assertEquals(0, noOpen.anchor(noOpen.firstResult, 4).index)
        }
    }

    @Test fun sectionContentsFollowFormFilterAndMembership() {
        val view = ended.project(catalog = catalog)
        val large = view.sections(ScanChoice.ALL, false)
        val compact = view.sections(ScanChoice.ALL, true)
        val marked = ended.project(mapOf("app.0" to UserBetaState.JOINED), catalog)
        assertEquals(large, ended.project(catalog = catalog).sections(ScanChoice.ALL, false))
        assertNotEquals(large, compact)
        assertNotEquals(large, marked.sections(ScanChoice.ALL, false))
        assertEquals(compact, marked.sections(ScanChoice.ALL, true))
        assertNotEquals(view.sections(ScanChoice.OPEN, false), view.sections(ScanChoice.OPEN, true))
        assertNotEquals(view.sections(ScanChoice.OPEN, false), marked.sections(ScanChoice.OPEN, false))
    }

    @Test fun membershipChangesKeepTheSamePackageAndOffsetOrItsNextNeighbour() {
        val original = ScanSections(false, listOf(0, 2, 4, 6), targets.indices.toList())
        val after = original.copy(joinNow = listOf(2, 6))
        // Promoted copies start at 3. The copy of app 4 disappears together with app 0.
        assertEquals(3, after.indexOf(original.anchor(4, 9)))
        val removed = original.anchor(5, 17)
        assertEquals(17, removed.offset)
        assertEquals(4, after.indexOf(removed)) // app 6, the next open app
        // App 4 remains in the full results. Its original copy must stay in that section.
        assertEquals(10, after.indexOf(original.anchor(12, 0)))
        val noPromotions = original.copy(joinNow = emptyList())
        assertEquals(6, noPromotions.indexOf(original.anchor(12, 0)))
        assertEquals(1, after.indexOf(original.anchor(1, 12)))
    }

    @Test fun lastPromotionFallsBackToItsOriginalResult() {
        val before = ScanSections(false, listOf(7), targets.indices.toList())
        val promoted = before.anchor(3, 11)
        assertEquals(ScanAnchor(ScanGroup.PROMOTED, 7, 11), promoted)
        assertEquals(9, before.copy(joinNow = emptyList()).indexOf(promoted))
    }

    @Test fun allTitleFollowsPromotionsOrFallsBackToTheFirstResult() {
        val before = ScanSections(false, listOf(1, 7), targets.indices.toList())
        val title = before.anchor(5, 13)
        assertEquals(ScanAnchor(ScanGroup.ALL_TITLE, 0, 13), title)
        assertEquals(4, before.copy(joinNow = listOf(1)).indexOf(title))
        assertEquals(2, before.copy(joinNow = emptyList()).indexOf(title))
    }

    @Test fun filteredResultsKeepAnAnchorEvenWhenEarlierRowsAlsoLeave() {
        for (compact in listOf(false, true)) {
            val headers = if (compact) 0 else 2
            val before = ScanSections(compact, emptyList(), listOf(0, 1, 4, 7, 9))
            val after = before.copy(rows = listOf(1, 7))
            assertEquals(headers, after.indexOf(before.anchor(headers + 1, 5)))
            assertEquals(headers + 1, after.indexOf(before.anchor(headers + 2, 5)))
            assertEquals(headers + 1, after.indexOf(before.anchor(headers + 4, 0)))
        }
    }

    @Test fun headlineUsesOpenCountOnlyForSuccessfulScans() {
        for (number in listOf(0, 1, 3)) {
            val view = ended.copy(targets = targets.take(3), end = ScanEnd.COMPLETE,
                pages = List(3) { if (it < number) open else open.copy(live = LiveBetaStatus.NO_PROGRAM) }).project()
            val title = view.summary()!!.headline(blocked = false)
            assertTrue(title.check)
            assertEquals(number, title.open)
            assertEquals(R.string.scan_complete, title.message)
        }
    }

    @Test fun earlyEndOverridesOpenBetasAndCarriesProgress() {
        val expected = mapOf(
            ScanEnd.CANCELLED to R.string.scan_cancelled, ScanEnd.INTERRUPTED to R.string.scan_interrupted,
            ScanEnd.EXPIRED to R.string.account_relogin, ScanEnd.FAILED to R.string.scan_failed,
            ScanEnd.REPEATED to R.string.scan_repeated, ScanEnd.BLOCKED to R.string.scan_limited,
            ScanEnd.UNRECORDED to R.string.scan_unrecorded,
        )
        for (end in ScanEnd.entries - ScanEnd.COMPLETE) {
            val summary = ended.project().summary()!!.copy(end = end)
            val title = summary.headline(blocked = false)
            assertFalse(title.check)
            assertEquals(0, title.open)
            assertEquals(expected.getValue(end), title.message)
            assertEquals(ScanProgress(8, 10), title.progress)
        }
        val blocked = ended.copy(end = ScanEnd.BLOCKED).project().summary()!!
        assertEquals(R.string.account_scan_blocked, blocked.headline(true).message)
        val failed = ended.copy(end = ScanEnd.FAILED, pages = listOf(PageResult.Failed)).project().summary()!!
        assertEquals(R.string.account_last_scan_failed, failed.headline(false).message)
    }

    @Test fun sixTilesKeepZerosDisabledAndOnlyRealExtrasCanFilter() {
        val choices = listOf(ScanChoice.OPEN, ScanChoice.JOINED, ScanChoice.FULL, ScanChoice.CLOSED,
            ScanChoice.NONE, ScanChoice.FAILED)
        val summary = ended.copy(pages = List(10) { open }, end = ScanEnd.COMPLETE).project().summary()!!
        assertEquals(choices, summary.tiles.map { it.choice })
        assertEquals(listOf(10, 0, 0, 0, 0, 0), summary.tiles.map { it.count })
        assertEquals(listOf(ScanChoice.OPEN), summary.tiles.filter { it.enabled }.map { it.choice })
        assertEquals(ScanChoice.ALL, summary.resolve(ScanChoice.FAILED))
        val partial = ended.project(catalog = catalog).summary()!!
        assertEquals(choices + ScanChoice.UNCHECKED, partial.tiles.map { it.choice })
        assertEquals(listOf(2, 1, 1, 1, 1, 1, 2), partial.tiles.map { it.count })
        assertTrue(partial.tiles.all { it.enabled })
        assertEquals(1, partial.counts[ScanChoice.BETA])
        assertEquals(ScanChoice.BETA, partial.resolve(ScanChoice.BETA))
    }

    @Test fun openSectionDuplicatesOnlyOpenRowsAndKeepsScanOrder() {
        val view = ended.project(catalog = catalog)
        val both = view.sections(ScanChoice.ALL, compact = false)
        assertEquals(listOf(0, 7), both.joinNow)
        assertEquals(targets.indices.toList(), both.rows)
        for (choice in ScanChoice.entries.drop(1)) {
            val single = view.sections(choice, compact = false)
            assertTrue(single.joinNow.isEmpty())
            assertEquals(view.rowIndices(choice), single.rows)
        }
        val noOpen = ended.copy(pages = listOf(PageResult.Failed)).project()
        assertTrue(noOpen.sections(ScanChoice.ALL, false).joinNow.isEmpty())
        assertTrue(view.sections(ScanChoice.ALL, true).joinNow.isEmpty())
        assertTrue(ended.copy(end = null).project().sections(ScanChoice.ALL, false).joinNow.isEmpty())
    }

    @Test fun compactSummaryDependsOnlyOnWindowHeight() {
        assertTrue(compactScanHeader(312.dp))
        assertTrue(compactScanHeader(379.dp))
        assertFalse(compactScanHeader(380.dp))
        assertFalse(compactScanHeader(720.dp))
    }

    @Test fun countsUseTheWidestCellIncludingGaps() {
        assertEquals(3, countColumns(312, 100, 6))
        assertEquals(2, countColumns(311, 100, 6))
        assertEquals(2, countColumns(206, 100, 6))
        assertEquals(1, countColumns(205, 100, 6))
        assertEquals(1, countColumns(90, 100, 6))
    }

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
