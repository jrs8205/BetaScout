package org.jarsi.betascout.ui.appdetail

import androidx.compose.foundation.background
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalConfiguration
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.BetaChange
import org.jarsi.betascout.domain.BetaEvent

internal val BetaChange.title: Int
    get() = when (this) {
        BetaChange.FIRST -> R.string.history_first
        BetaChange.OPENED -> R.string.history_opened
        BetaChange.NEW_BETA -> R.string.history_new
        BetaChange.FILLED -> R.string.history_filled
        BetaChange.CLOSED -> R.string.history_closed
        BetaChange.MEMBER -> R.string.history_member
        BetaChange.LEFT -> R.string.history_left
    }

internal fun visibleHistory(events: List<BetaEvent>, expanded: Boolean) =
    if (expanded) events else events.take(5)

@Composable
internal fun History(events: List<BetaEvent>, generation: Long?) {
    if (events.isEmpty()) return
    var expandedFor by rememberSaveable(generation) { mutableStateOf<Long?>(null) }
    val expanded = generation != null && expandedFor == generation
    val locale = LocalConfiguration.current.locales[0]
    val date = remember(locale) { DateFormat.getDateInstance(DateFormat.MEDIUM, locale) }
    Column(Modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(stringResource(R.string.history_title), Modifier.semantics { heading() },
            style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
        for (event in visibleHistory(events, expanded)) {
            val positive = event.kind in listOf(BetaChange.OPENED, BetaChange.NEW_BETA, BetaChange.MEMBER)
            Row(Modifier.fillMaxWidth().semantics(mergeDescendants = true) {},
                horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.CenterVertically) {
                Box(Modifier.size(8.dp).background(
                    if (positive) MaterialTheme.colorScheme.primary else MaterialTheme.colorScheme.outline, CircleShape))
                val label = stringResource(event.kind.title)
                val text = if (event.kind == BetaChange.FIRST) {
                    label + " · " + stringResource(event.liveStatus.labelRes()) +
                        " · " + stringResource(event.membership.labelRes())
                } else label
                Text(text, Modifier.weight(1f), style = MaterialTheme.typography.bodyMedium)
                Text(date.format(Date(event.observedAt)), style = MaterialTheme.typography.bodySmall)
            }
        }
        if (!expanded && events.size > 5) TextButton(onClick = { expandedFor = generation }) {
            Text(stringResource(R.string.history_all, events.size))
        }
    }
}
