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

    @Test fun chipsUseTheListLabelsColorsAndOnlyOpenHasALock() {
        val expected = with(colors) {
            mapOf(
                ScanResult.OPEN to BadgeStyle(R.string.badge_open, primary, onPrimary, true),
                ScanResult.JOINED to BadgeStyle(R.string.badge_joined, primaryContainer, onPrimaryContainer),
                ScanResult.FULL to BadgeStyle(R.string.badge_full, surfaceContainerHighest, onSurfaceVariant),
                ScanResult.CLOSED to BadgeStyle(R.string.badge_closed, surfaceContainerHighest, onSurfaceVariant),
                ScanResult.BETA to BadgeStyle(R.string.badge_beta, surfaceContainerHighest, onSurfaceVariant),
            )
        }
        for ((result, style) in expected) {
            for (ended in listOf(false, true)) {
                assertEquals(ScanPresentation.Chip(style), result.presentation(false, ended, colors))
            }
        }
    }

    @Test fun noBetaHasRegularWeight() {
        val item = ScanResult.NONE.presentation(false, true, colors) as ScanPresentation.Plain
        assertEquals(androidx.compose.ui.text.font.FontWeight.Normal, item.weight)
    }

    @Test fun onlyFailuresWarnAndOnlyTheCurrentPageSpins() {
        val empty: ScanResult? = null
        assertEquals(ScanPresentation.Plain(R.string.tab_no_beta, colors.onSurfaceVariant,
            weight = androidx.compose.ui.text.font.FontWeight.Normal),
            ScanResult.NONE.presentation(false, false, colors))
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
                    .project(catalog = catalog).results.single()
                seen += result
                val rendered = result.presentation(false, false, colors)
                assertEquals(result.name, row.statusBadge()?.style(colors), (rendered as? ScanPresentation.Chip)?.style)
            }
        }
        assertEquals(ScanResult.entries.toSet() - ScanResult.FAILED, seen)
    }
}
