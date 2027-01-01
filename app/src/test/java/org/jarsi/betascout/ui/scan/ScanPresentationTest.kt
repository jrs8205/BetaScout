package org.jarsi.betascout.ui.scan

import androidx.compose.material3.lightColorScheme
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.applist.statusBadge
import org.jarsi.betascout.ui.components.BadgeStyle
import org.jarsi.betascout.ui.components.style
import org.junit.Assert.*
import org.junit.Test

class ScanPresentationTest {
    private val colors = lightColorScheme()

    @Test fun everyStatusUsesItsOwnIconAndColorsInBothLists() {
        val expected = with(colors) {
            mapOf(
                ScanResult.OPEN to BadgeStyle(R.string.badge_open, primary, onPrimary, R.drawable.ic_open_lock),
                ScanResult.JOINED to BadgeStyle(R.string.badge_joined, primaryContainer, onPrimaryContainer, R.drawable.ic_joined),
                ScanResult.FULL to BadgeStyle(R.string.badge_full, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_group),
                ScanResult.CLOSED to BadgeStyle(R.string.badge_closed, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_closed_lock),
                ScanResult.BETA to BadgeStyle(R.string.badge_beta, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_test_tube),
                ScanResult.NONE to BadgeStyle(R.string.tab_no_beta, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_no_beta),
            )
        }
        for ((result, style) in expected) {
            assertEquals(style, ScanChoice.entries.single { it.result == result }.filterStyle(colors))
            for (ended in listOf(false, true)) {
                assertEquals(ScanPresentation.Chip(style), result.presentation(false, ended, colors))
            }
        }
    }

    @Test fun summaryControlsKeepDistinctMeanings() = with(colors) {
        assertEquals(BadgeStyle(R.string.scan_all, secondaryContainer, onSecondaryContainer, R.drawable.ic_list),
            ScanChoice.ALL.filterStyle(colors))
        assertEquals(BadgeStyle(R.string.scan_untouched, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_pending),
            ScanChoice.UNCHECKED.filterStyle(colors))
        assertEquals(BadgeStyle(R.string.scan_failed_count, errorContainer, onErrorContainer, R.drawable.ic_warning),
            ScanChoice.FAILED.filterStyle(colors))
    }

    @Test fun onlyFailuresWarnAndOnlyTheCurrentPageSpins() {
        val empty: ScanResult? = null
        assertEquals(ScanPresentation.Plain(R.string.scan_check_failed, colors.error, warning = true),
            ScanResult.FAILED.presentation(false, true, colors))
        assertEquals(ScanPresentation.Plain(R.string.scan_untouched, colors.onSurfaceVariant),
            empty.presentation(false, true, colors))
        assertEquals(ScanPresentation.Checking, empty.presentation(true, false, colors))
        assertEquals(ScanPresentation.Waiting, empty.presentation(false, false, colors))
    }

    @Test fun installedListAndScanAgreeForEveryClassification() {
        val app = InstalledAppInfo("org.example", "Example", null, 1, null, false, true, 1)
        val frame = ScanFrame(targets = listOf(ScanTarget(app.packageName, app.label)))
        val seen = mutableSetOf<ScanResult>()
        for (live in LiveBetaStatus.entries) for (membership in ObservedMembership.entries) {
            for (known in listOf(null, KnownBetaStatus.UNKNOWN)) {
                val row = AppBetaOverview(
                    app,
                    betaProgram = known?.let { BetaProgramInfo(app.packageName, app.label, knownStatus = it, source = BetaSource.REMOTE) },
                    observation = BetaObservation("session", app.packageName, live, membership, 10),
                )
                val catalog = known?.let { mapOf(app.packageName to it) }.orEmpty()
                val result = frame.copy(pages = listOf(PageResult.Stored(live, membership)))
                    .project(catalog = catalog).results.requireNoNulls().single()
                seen += result
                val rendered = result.presentation(false, false, colors)
                if (result == ScanResult.NONE) {
                    assertNull(row.statusBadge())
                    assertTrue(rendered is ScanPresentation.Chip)
                } else assertEquals(result.name, row.statusBadge()?.style(colors), (rendered as? ScanPresentation.Chip)?.style)
            }
        }
        assertEquals(ScanResult.entries.toSet() - ScanResult.FAILED, seen)
    }
}
