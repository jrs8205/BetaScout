package org.jarsi.betascout.ui.search

import androidx.compose.foundation.layout.*
import androidx.compose.foundation.selection.toggleable
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jarsi.betascout.R
import org.jarsi.betascout.data.remote.Trouble
import org.jarsi.betascout.ui.components.PlayResult
import org.jarsi.betascout.ui.components.openPlaySearch
import java.util.Locale

@Composable
internal fun PlaySwitch(controller: PlaySearch) {
    val state by controller.state.collectAsStateWithLifecycle()
    val on = state.enabled == true
    val enabled = state.enabled != null && !state.saving
    Card {
        Column(Modifier.fillMaxWidth()
            .toggleable(on, enabled = enabled, role = Role.Switch, onValueChange = controller::toggle)
            .padding(16.dp)) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(stringResource(R.string.search_also), Modifier.weight(1f))
                Switch(on, onCheckedChange = null, enabled = enabled)
            }
            Text(stringResource(R.string.search_notice), style = MaterialTheme.typography.bodySmall)
            if (state.failed) Text(stringResource(R.string.search_setting_error), color = MaterialTheme.colorScheme.error)
        }
    }
}

@Composable
internal fun PlayFooter(state: SearchState, locale: Locale, enable: () -> Unit) {
    if (org.jarsi.betascout.domain.localInput(state.query)) return
    val play = state.play
    val context = LocalContext.current
    val page = play.page
    val language = playLanguage(locale)
    var feedback by remember(state.query, page, language) { mutableStateOf<PlayResult?>(null) }
    Column(Modifier.fillMaxWidth().padding(vertical = 8.dp), verticalArrangement = Arrangement.spacedBy(4.dp)) {
        if (play.failed) Text(stringResource(R.string.search_setting_error), color = MaterialTheme.colorScheme.error)
        if (play.enabled == false) {
            Card(onClick = enable, enabled = !play.saving) {
                Column(Modifier.fillMaxWidth().padding(12.dp)) {
                    Text(stringResource(R.string.search_also), style = MaterialTheme.typography.titleSmall)
                    Text(stringResource(R.string.search_offer), style = MaterialTheme.typography.bodySmall)
                    Text(stringResource(R.string.search_enable), color = MaterialTheme.colorScheme.primary)
                }
            }
        } else if (play.enabled == true) {
            val message = when (page?.trouble) {
                Trouble.OFFLINE -> R.string.search_offline
                Trouble.BLOCKED -> R.string.search_blocked
                Trouble.UNKNOWN_LAYOUT -> R.string.search_layout
                Trouble.PAUSED -> R.string.search_paused
                Trouble.UNAVAILABLE -> R.string.search_service
                null -> when {
                    play.loading -> R.string.search_busy
                    page == null -> R.string.search_how
                    page.hits.isEmpty() -> R.string.search_no_play
                    state.matches.play.isEmpty() -> R.string.search_no_extra
                    else -> null
                }
            }
            if (message != null) {
                Text(stringResource(message))
                if (page != null && !play.loading) {
                    TextButton(onClick = { feedback = openPlaySearch(context, state.query, language) }) {
                        Text(stringResource(R.string.open_play_page))
                    }
                    PlayFeedback(feedback)
                }
            }
        }
    }
}
