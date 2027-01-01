package org.jarsi.betascout.ui.appdetail

import org.jarsi.betascout.domain.*
import org.junit.Assert.*
import org.junit.Test

class HistoryTest {
    @Test fun fiveNewestOrAll() {
        for (n in listOf(0, 1, 5, 6, 100)) {
            val rows = List(n) { BetaEvent(100L - it, BetaChange.OPENED, LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED) }
            assertEquals(rows.take(5), visibleHistory(rows, false))
            assertEquals(rows, visibleHistory(rows, true))
        }
        assertEquals(BetaChange.entries.size, BetaChange.entries.map { it.title }.distinct().size)
    }
}
