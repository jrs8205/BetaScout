package org.jarsi.betascout.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainHeight
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.painterResource
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import org.jarsi.betascout.R
import androidx.compose.ui.graphics.Color
import org.jarsi.betascout.ui.applist.StatusBadge

internal data class BadgeStyle(
    val label: Int,
    val container: Color,
    val content: Color,
    val icon: Int,
)

internal fun StatusBadge.style(colors: ColorScheme): BadgeStyle = with(colors) {
    when (this@style) {
        StatusBadge.OPEN -> BadgeStyle(labelRes, primary, onPrimary, R.drawable.ic_open_lock)
        StatusBadge.JOINED -> BadgeStyle(labelRes, primaryContainer, onPrimaryContainer, R.drawable.ic_joined)
        StatusBadge.FULL -> BadgeStyle(labelRes, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_group)
        StatusBadge.CLOSED -> BadgeStyle(labelRes, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_closed_lock)
        StatusBadge.UNCHECKED -> BadgeStyle(labelRes, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_unchecked)
        StatusBadge.BETA -> BadgeStyle(labelRes, surfaceContainerHighest, onSurfaceVariant, R.drawable.ic_test_tube)
    }
}

@Composable
internal fun StatusBadgeChip(
    style: BadgeStyle,
    modifier: Modifier = Modifier,
    text: String = stringResource(style.label),
    selected: Boolean = false,
) {
    Surface(
        modifier = modifier.testTag("status_badge"),
        shape = MaterialTheme.shapes.small,
        color = style.container,
        contentColor = style.content,
        border = if (selected) BorderStroke(2.dp, style.content) else null,
    ) {
        val font = MaterialTheme.typography.labelMedium
        Row(
            Modifier.padding(horizontal = 8.dp, vertical = 3.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(4.dp),
        ) {
            Icon(
                painterResource(style.icon),
                contentDescription = null,
                modifier = Modifier.size(with(LocalDensity.current) { font.fontSize.toDp() * 1.2f })
                    .testTag("badge_icon:" + style.icon),
            )
            Text(text, style = font)
        }
    }
}

internal fun statusRoom(shared: Int) = shared.coerceAtLeast(0) / 2

internal fun canWrapStatus(room: Int, word: Int, lineHeight: Int, wrappedHeight: Int) =
    room >= word && wrappedHeight <= 2 * lineHeight

/**
 * Split only the space left after the gaps and any watch star. The name
 * keeps the odd pixel and any space the status does not need. Try two
 * whole-word lines before stacking the status below the name.
 */
@Composable
internal fun NameAndStatus(
    gap: Dp,
    modifier: Modifier = Modifier,
    nameAdornment: Dp = 0.dp,
    name: @Composable () -> Unit,
    status: @Composable () -> Unit,
) {
    Layout(content = {
        Box(propagateMinConstraints = true) { name() }
        Box { status() }
    }, modifier = modifier) { children, constraints ->
        val width = constraints.maxWidth
        val loose = constraints.copy(minWidth = 0, minHeight = 0)
        val result = children[1]
        val natural = result.maxIntrinsicWidth(Constraints.Infinity)
        val space = if (natural == 0) 0 else gap.roundToPx()
        val shared = width - space - nameAdornment.roundToPx()
        val room = statusRoom(shared)
        val inline = natural <= room || room > 0 && canWrapStatus(
            room, result.minIntrinsicWidth(Constraints.Infinity),
            result.maxIntrinsicHeight(Constraints.Infinity), result.maxIntrinsicHeight(room),
        )
        val badge = result.measure(if (inline) loose.copy(maxWidth = room) else loose)
        val nameWidth = if (inline) width - space - badge.width else width
        val label = children[0].measure(loose.copy(minWidth = nameWidth, maxWidth = nameWidth))
        val height = if (inline) maxOf(label.height, badge.height) else label.height + badge.height
        layout(width, constraints.constrainHeight(height)) {
            if (inline) {
                label.placeRelative(0, (height - label.height) / 2)
                badge.placeRelative(width - badge.width, (height - badge.height) / 2)
            } else {
                label.placeRelative(0, 0)
                badge.placeRelative(0, label.height)
            }
        }
    }
}
