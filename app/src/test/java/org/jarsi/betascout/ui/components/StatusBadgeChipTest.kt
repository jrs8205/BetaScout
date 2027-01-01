package org.jarsi.betascout.ui.components

import androidx.compose.material3.darkColorScheme
import org.jarsi.betascout.R
import org.jarsi.betascout.ui.applist.StatusBadge
import org.junit.Assert.*
import org.junit.Test

class StatusBadgeChipTest {
    @Test fun keepHalfTheSharedWidthForTheScanName() {
        // 360 wide, two 16 insets, 32 initial and two 10 gaps.
        assertEquals(138, statusRoom(276))
        assertEquals(138, statusRoom(277)) // The name keeps the odd pixel.
        assertEquals(164, statusRoom(328)) // 412 dp.
        assertEquals(0, statusRoom(0))
    }

    @Test fun appsAndSearchSplitOnlyTheSpaceSharedWithTheBadge() {
        // Apps at 360 dp, including the list margins, card insets, icon and gaps.
        val shared = 360 - 32 - 24 - 40 - 12 - 12
        assertEquals(120, statusRoom(shared))
        assertEquals(112, statusRoom(shared - 20 + 4)) // Star and 8 dp trailing gap.
        assertEquals(144, statusRoom(336 - 36 - 6 - 6)) // Search.
        assertEquals(0, statusRoom(-1))
    }

    @Test fun twoLinesFitOnlyWithWholeWordsAndRoomForBothLines() {
        val room = statusRoom(276)
        assertTrue(canWrapStatus(room, word = 111, lineHeight = 16, wrappedHeight = 32))
        assertTrue(canWrapStatus(room, 138, 16, 32))
        assertFalse(canWrapStatus(room, 139, 16, 32))
        assertFalse(canWrapStatus(room, 111, 16, 48))
        assertFalse(canWrapStatus(0, 1, 16, 16))
    }

    @Test fun absentIconUsesTheFirstCompleteCharacter() {
        assertEquals("?", appInitial("  "))
        assertEquals("Ä", appInitial(" äly"))
        assertEquals("📷", appInitial("📷 Camera"))
    }

    @Test fun installedChipsUseDistinctDrawablesAndThemeColors() {
        val colors = darkColorScheme()
        val icons = mapOf(StatusBadge.OPEN to R.drawable.ic_open_lock, StatusBadge.JOINED to R.drawable.ic_joined,
            StatusBadge.CLOSED to R.drawable.ic_closed_lock, StatusBadge.FULL to R.drawable.ic_group,
            StatusBadge.UNCHECKED to R.drawable.ic_unchecked, StatusBadge.BETA to R.drawable.ic_test_tube)
        for (badge in StatusBadge.entries) {
            val (surface, ink) = with(colors) {
                when (badge) {
                    StatusBadge.OPEN -> primary to onPrimary
                    StatusBadge.JOINED -> primaryContainer to onPrimaryContainer
                    else -> surfaceContainerHighest to onSurfaceVariant
                }
            }
            assertEquals(BadgeStyle(badge.labelRes, surface, ink, icons.getValue(badge)), badge.style(colors))
        }
    }
}
