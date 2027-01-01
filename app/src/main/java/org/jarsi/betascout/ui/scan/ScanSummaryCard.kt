package org.jarsi.betascout.ui.scan

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.pluralStringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jarsi.betascout.R
import org.jarsi.betascout.ui.components.BadgeStyle
import org.jarsi.betascout.ui.components.StatusBadgeChip

@Composable
private fun ScanSummary.endText(title: ScanHeadline): String =
    if (title.message == R.string.account_last_scan_failed) stringResource(title.message, checked)
    else stringResource(title.message)

@Composable
internal fun CompactSummary(
    summary: ScanSummary,
    blocked: Boolean,
    selected: ScanChoice,
    expanded: Boolean,
    back: () -> Unit,
    toggle: () -> Unit,
) {
    val label = stringResource(selected.filterStyle(MaterialTheme.colorScheme).label)
    val state = stringResource(if (expanded) R.string.catalog_expanded else R.string.catalog_collapsed)
    Row(
        Modifier.fillMaxWidth().testTag("scan_summary").semantics { isTraversalGroup = true },
        verticalAlignment = Alignment.CenterVertically,
    ) {
        IconButton(onClick = back) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
        }
        Column(Modifier.weight(1f)) {
            Text(summary.endText(summary.headline(blocked)), Modifier.semantics { heading() },
                style = MaterialTheme.typography.labelMedium)
            val fraction = stringResource(R.string.scan_fraction, summary.checked, summary.total)
            val duration = summary.seconds?.let { stringResource(R.string.scan_elapsed, it / 60, it % 60) }
            val checked = stringResource(R.string.scan_checked_total, summary.checked, summary.total)
            val elapsed = summary.seconds?.let { stringResource(R.string.scan_duration, it / 60, it % 60) }
            Text(listOfNotNull(fraction, duration).joinToString(" · "),
                modifier = Modifier.clearAndSetSemantics {
                    contentDescription = listOfNotNull(checked, elapsed).joinToString(", ")
                },
                style = MaterialTheme.typography.labelSmall)
        }
        FilledTonalButton(
            onClick = toggle, contentPadding = PaddingValues(horizontal = 8.dp),
            colors = if (selected == ScanChoice.ALL) ButtonDefaults.filledTonalButtonColors()
                else ButtonDefaults.buttonColors(),
            modifier = Modifier.testTag("scan_filters").heightIn(min = 48.dp)
                .semantics { stateDescription = "$label, $state" },
        ) {
            Text(stringResource(R.string.scan_filters), style = MaterialTheme.typography.labelMedium)
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier
                .size(20.dp).rotate(if (expanded) 180f else 0f))
        }
    }
}

@Composable
internal fun ScanResultBlock(summary: ScanSummary, blocked: Boolean) {
    val title = summary.headline(blocked)
    val colors = MaterialTheme.colorScheme
    val style = MaterialTheme.typography
    Surface(
        modifier = Modifier.fillMaxWidth().padding(horizontal = 12.dp).testTag("scan_summary"),
        shape = MaterialTheme.shapes.extraLarge,
        color = if (title.check) colors.primaryContainer else colors.surfaceContainerHigh,
    ) {
        Column(
            Modifier.padding(horizontal = 12.dp, vertical = 16.dp),
            horizontalAlignment = Alignment.CenterHorizontally,
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            if (title.check) {
                Icon(
                    painterResource(R.drawable.ic_joined), contentDescription = null, tint = colors.onPrimary,
                    modifier = Modifier.testTag("scan_check").size(36.dp)
                        .background(colors.primary, CircleShape).padding(5.dp),
                )
            }
            Column(
                Modifier.testTag("scan_headline").semantics(mergeDescendants = true) { heading() },
                horizontalAlignment = Alignment.CenterHorizontally,
            ) {
                val text = if (title.open > 0) pluralStringResource(R.plurals.scan_open_betas, title.open, title.open)
                    else summary.endText(title)
                // Centre within the same width in layout and in the accessibility text result.
                Text(text, Modifier.fillMaxWidth(), style = if (title.check) style.headlineLarge else style.headlineSmall,
                    fontWeight = FontWeight.Bold, textAlign = TextAlign.Center)
                title.progress?.let {
                    Text(stringResource(R.string.scan_checked_total, it.checked, it.total),
                        modifier = Modifier.fillMaxWidth(), style = style.titleMedium, textAlign = TextAlign.Center)
                }
            }
            val details = mutableListOf<String>()
            if (title.open > 0) details += stringResource(R.string.scan_complete)
            if (title.check) details += pluralStringResource(R.plurals.scan_app_count, summary.checked, summary.checked)
            summary.seconds?.let { details += stringResource(R.string.scan_elapsed, it / 60, it % 60) }
            if (details.isNotEmpty()) {
                Text(details.joinToString(" · "), Modifier.fillMaxWidth(), style = style.bodySmall, textAlign = TextAlign.Center,
                    color = if (title.check) colors.onPrimaryContainer else colors.onSurfaceVariant)
            }
        }
    }
}

@Composable
internal fun ScanCounts(summary: ScanSummary, selected: ScanChoice, choose: (ScanChoice) -> Unit) {
    Column(Modifier.fillMaxWidth().padding(12.dp).testTag("scan_counts"),
        verticalArrangement = Arrangement.spacedBy(6.dp)) {
        // Measure the actual number and localized label, including button padding.
        // Keep this grid as one list item even when the column count changes.
        Layout(content = {
            for (tile in summary.tiles) CountButton(tile, selected, choose, Modifier)
        }) { cells, constraints ->
            val gap = 6.dp.roundToPx()
            val minimum = cells.maxOf { it.maxIntrinsicWidth(Constraints.Infinity) }.coerceAtLeast(48.dp.roundToPx())
            val columns = countColumns(constraints.maxWidth, minimum, gap)
            val width = (constraints.maxWidth - gap * (columns - 1)) / columns
            val rows = cells.chunked(columns).map { row ->
                val height = row.maxOf { it.maxIntrinsicHeight(width) }.coerceAtLeast(48.dp.roundToPx())
                row.map { it.measure(Constraints.fixed(width, height)) }
            }
            val total = rows.sumOf { it.first().height } + gap * (rows.size - 1)
            layout(constraints.maxWidth, total) {
                var y = 0
                for (row in rows) {
                    row.forEachIndexed { column, cell -> cell.placeRelative(column * (width + gap), y) }
                    y += row.first().height + gap
                }
            }
        }
        // The catalog can confirm a program without knowing its live status.
        // Keep this distinct filter outside the six live-result cells.
        summary.counts[ScanChoice.BETA]?.let {
            CountButton(ScanTile(ScanChoice.BETA, it), selected, choose, Modifier.fillMaxWidth())
        }
    }
}

@Composable
private fun CountButton(tile: ScanTile, selected: ScanChoice, choose: (ScanChoice) -> Unit, modifier: Modifier) {
    val colors = MaterialTheme.colorScheme
    val shape = MaterialTheme.shapes.large
    val active = tile.choice == selected
    val open = tile.choice == ScanChoice.OPEN && tile.enabled
    val failed = tile.choice == ScanChoice.FAILED && tile.enabled
    val label = tile.choice.result?.label(count = true) ?: R.string.scan_untouched
    Column(
        modifier.sizeIn(minWidth = 48.dp, minHeight = 48.dp).testTag("filter_" + tile.choice.name)
            .clip(shape).background(if (open) colors.primary else colors.surfaceContainer)
            .then(if (active) Modifier.border(2.dp, colors.onSurface, shape) else Modifier)
            .selectable(selected = active, enabled = tile.enabled, role = Role.Button) {
                if (tile.enabled) choose(tile.choice)
            }
            .padding(horizontal = 4.dp, vertical = 8.dp),
        horizontalAlignment = Alignment.CenterHorizontally,
        verticalArrangement = Arrangement.Center,
    ) {
        Text(tile.count.toString(), style = MaterialTheme.typography.titleLarge, fontWeight = FontWeight.Bold,
            color = when {
                failed -> colors.error
                open -> colors.onPrimary
                else -> colors.onSurface
            })
        Text(stringResource(label), Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelMedium,
            textAlign = TextAlign.Center,
            color = if (open) colors.onPrimary else colors.onSurfaceVariant)
    }
}

@Composable
internal fun CompactFilters(summary: ScanSummary, selected: ScanChoice, modifier: Modifier, choose: (ScanChoice) -> Unit) {
    Column(modifier.fillMaxWidth().verticalScroll(rememberScrollState()).selectableGroup(),
        horizontalAlignment = Alignment.CenterHorizontally) {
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
        Modifier.fillMaxWidth().testTag("filter_${choice.name}")
            .selectable(selected = active, role = Role.RadioButton, onClick = { choose(choice) })
            .sizeIn(minHeight = 48.dp, minWidth = 48.dp),
        contentAlignment = Alignment.Center,
    ) {
        StatusBadgeChip(style, text = text, selected = active)
    }
}
