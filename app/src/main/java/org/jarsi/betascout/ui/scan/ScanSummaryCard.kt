package org.jarsi.betascout.ui.scan

import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.ScanEnd
import org.jarsi.betascout.ui.components.BadgeStyle
import org.jarsi.betascout.ui.components.StatusBadgeChip

@Composable
internal fun ScanSummaryCard(
    summary: ScanSummary,
    blocked: Boolean,
    selected: ScanChoice,
    compact: Boolean,
    choose: (ScanChoice) -> Unit,
) {
    val endText = if (summary.end == ScanEnd.FAILED && summary.checked > 0 &&
        summary.counts[ScanChoice.FAILED] == summary.checked
    ) {
        stringResource(R.string.account_last_scan_failed, summary.checked)
    } else stringResource(summary.end.message(blocked))
    val checked = stringResource(R.string.scan_checked_total, summary.checked, summary.total)
    val duration = summary.seconds?.let { stringResource(R.string.scan_duration, it / 60, it % 60) }
    Card(
        modifier = Modifier.fillMaxWidth().padding(horizontal = if (compact) 0.dp else 12.dp)
            .testTag("scan_summary").semantics { isTraversalGroup = true },
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        if (compact) {
            Row(
                Modifier.horizontalScroll(rememberScrollState()).padding(horizontal = 8.dp),
                horizontalArrangement = Arrangement.spacedBy(12.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(endText, style = MaterialTheme.typography.titleSmall)
                Text(checked, style = MaterialTheme.typography.labelLarge)
                if (duration != null) Text(duration, style = MaterialTheme.typography.labelLarge)
                Filters(summary, selected, choose)
            }
        } else {
            Column(Modifier.fillMaxWidth().padding(start = 12.dp, end = 12.dp, top = 8.dp)) {
                Text(endText, Modifier.horizontalScroll(rememberScrollState()), style = MaterialTheme.typography.titleMedium)
                Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    Text(checked, style = MaterialTheme.typography.bodyMedium)
                    if (duration != null) Text(duration, style = MaterialTheme.typography.bodyMedium)
                }
                Row(Modifier.horizontalScroll(rememberScrollState())) { Filters(summary, selected, choose) }
            }
        }
    }
}

@Composable
private fun Filters(summary: ScanSummary, selected: ScanChoice, choose: (ScanChoice) -> Unit) {
    Row(Modifier.selectableGroup(), horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        Filter(ScanChoice.ALL, summary.total, selected, choose)
        for ((choice, count) in summary.counts) Filter(choice, count, selected, choose)
    }
}

internal fun ScanChoice.filterStyle(colors: ColorScheme): BadgeStyle = with(colors) {
    when (this@filterStyle) {
        ScanChoice.ALL -> BadgeStyle(R.string.scan_all, secondaryContainer, onSecondaryContainer, R.drawable.ic_list)
        ScanChoice.UNCHECKED -> BadgeStyle(R.string.scan_untouched, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_pending)
        ScanChoice.FAILED -> BadgeStyle(R.string.scan_failed_count, errorContainer, onErrorContainer, R.drawable.ic_warning)
        else -> (result.presentation(false, true, colors) as ScanPresentation.Chip).style
    }
}

@Composable
private fun Filter(choice: ScanChoice, count: Int, selected: ScanChoice, choose: (ScanChoice) -> Unit) {
    val style = choice.filterStyle(MaterialTheme.colorScheme)
    val text = stringResource(R.string.scan_count, stringResource(style.label), count)
    val active = choice == selected
    Box(
        Modifier.testTag("filter_${choice.name}")
            .selectable(selected = active, role = Role.RadioButton, onClick = { choose(choice) })
            .sizeIn(minHeight = 48.dp, minWidth = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        StatusBadgeChip(style, text = text, selected = active)
    }
}
