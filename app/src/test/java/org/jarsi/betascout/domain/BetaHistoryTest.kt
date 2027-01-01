package org.jarsi.betascout.domain

import org.junit.Assert.*
import org.junit.Test

class BetaHistoryTest {
    @Test fun unknownAndFailedAreGapsOnEitherSide() {
        val known = BetaObservation("a", "org.demo", LiveBetaStatus.OPEN, ObservedMembership.NOT_JOINED, 1)
        for (status in LiveBetaStatus.entries) for (member in ObservedMembership.entries) {
            val row = known.copy(liveStatus = status, observedMembership = member)
            val bad = row.copy(lastError = "failed")
            val unknown = row.copy(liveStatus = LiveBetaStatus.UNKNOWN)
            for (gap in listOf(bad, unknown)) {
                assertTrue(changes(known, gap, true).isEmpty())
                assertTrue(changes(gap, known, true).isEmpty())
                assertTrue(changes(null, gap, false).isEmpty())
            }
            assertTrue(changes(row, row, true).isEmpty())
        }
    }
}
