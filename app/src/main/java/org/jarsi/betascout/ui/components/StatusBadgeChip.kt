package org.jarsi.betascout.ui.components

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.*
import androidx.compose.material3.*
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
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
    val openLock: Boolean = false,
)

internal fun StatusBadge.style(colors: ColorScheme): BadgeStyle = with(colors) {
    when (this@style) {
        StatusBadge.OPEN -> BadgeStyle(labelRes, primary, onPrimary, openLock = true)
        StatusBadge.JOINED -> BadgeStyle(labelRes, primaryContainer, onPrimaryContainer)
        else -> BadgeStyle(labelRes, surfaceContainerHighest, onSurfaceVariant)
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
            if (style.openLock) {
                Icon(
                    painterResource(R.drawable.ic_open_lock),
                    contentDescription = null,
                    modifier = Modifier.size(with(LocalDensity.current) { font.fontSize.toDp() * 1.2f })
                        .testTag("open_lock"),
                )
            }
            Text(text, style = font)
        }
    }
}
