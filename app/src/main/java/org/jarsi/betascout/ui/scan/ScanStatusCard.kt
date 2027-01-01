package org.jarsi.betascout.ui.scan

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.foundation.clickable
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import java.text.DateFormat
import java.util.Date
import org.jarsi.betascout.R

internal data class ProgressActions(val token: String?, val cancel: Boolean)

internal fun ScanUiState.progressActions(): ProgressActions {
    if (!signedIn || needsLogin) return ProgressActions(null, false)
    val live = progress ?: return ProgressActions(null, queued != null && !cancelling)
    val frame = live.view.frame
    return ProgressActions(live.token.takeIf { frame.end == null }, live.manual && frame.canCancel)
}

/** Thin progress row for the main screen: visible only while a scan runs, so an
 *  idle front page spends no space on scanning — the controls live in settings. */
@Composable
fun ScanProgressStrip(
    state: ScanUiState,
    onCancel: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        ProgressRow(state, onCancel, onOpen, Modifier.padding(horizontal = 12.dp, vertical = 4.dp))
    }
}

@Composable
private fun ProgressRow(state: ScanUiState, cancel: () -> Unit, open: (String) -> Unit, modifier: Modifier) {
    val live = state.progress
    val frame = live?.view?.frame
    val actions = state.progressActions()
    val sent = remember(actions.token, state.queued) { mutableStateOf(false) }
    val show = actions.token?.let { token -> { open(token) } }
    // Match the visible gap below the last button label, including the
    // extra height of a one-line minimum touch target.
    val hasActions = show != null || actions.cancel
    val line = with(LocalDensity.current) { MaterialTheme.typography.labelLarge.lineHeight.toDp() }
    val topInset = maxOf(8.dp, (48.dp - line) / 2)
    Column(
        modifier.fillMaxWidth().then(if (show != null) Modifier.clickable(onClick = show) else Modifier)
            .padding(top = if (hasActions) topInset else 4.dp, bottom = if (hasActions) 0.dp else 4.dp),
        verticalArrangement = Arrangement.spacedBy(4.dp),
    ) {
        val current = frame?.current
        val text = when {
            frame?.cancelling == true || (live == null && state.cancelling) ->
                stringResource(R.string.account_scan_cancelling)
            frame != null && current != null ->
                stringResource(R.string.account_scan_progress, frame.ordinal, frame.total, current.label)
            frame?.targets != null -> stringResource(R.string.scan_finishing)
            live?.manual == false -> stringResource(R.string.account_scan_background_running)
            else -> stringResource(R.string.scan_card_starting)
        }
        Text(text, Modifier.fillMaxWidth(), style = MaterialTheme.typography.bodyMedium, maxLines = 2)
        if (frame?.showFraction == true) {
            Text(stringResource(R.string.scan_fraction, frame.ordinal, frame.total),
                Modifier.fillMaxWidth(), style = MaterialTheme.typography.labelMedium)
            ScanBar(frame)
        }
        if (hasActions) {
            // Measure each button with the whole width available. A long
            // translation gets its own line instead of squeezing its sibling.
            Layout(modifier = Modifier.fillMaxWidth(), content = {
                if (show != null) {
                    TextButton(onClick = show, modifier = Modifier.testTag("progress_show")) {
                        Text(stringResource(R.string.scan_show))
                    }
                }
                if (actions.cancel) {
                    TextButton(modifier = Modifier.testTag("progress_cancel"), enabled = !sent.value, onClick = {
                        if (!sent.value) {
                            sent.value = true
                            cancel()
                        }
                    }) { Text(stringResource(R.string.account_scan_cancel)) }
                }
            }) { children, constraints ->
                val buttons = children.map { it.measure(constraints.copy(minWidth = 0, minHeight = 0)) }
                val start = buttons.firstOrNull().takeIf { show != null }
                val end = buttons.lastOrNull().takeIf { actions.cancel }
                val width = constraints.maxWidth
                val wrap = (start?.width ?: 0) + (end?.width ?: 0) > width
                val top = if (wrap) start?.height ?: 0 else 0
                val height = maxOf(start?.height ?: 0, top + (end?.height ?: 0))
                layout(width, height) {
                    start?.placeRelative(0, 0)
                    end?.placeRelative(width - end.width, top)
                }
            }
        }
    }
}

/**
 * The scanning system's face in the UI: what happened last, what is happening
 * now, and the one action that makes sense in that state. Shown on the account
 * screen only while signed in — signed-out prompting (and its sign-in button)
 * is the account card's job, so the two never show duplicate buttons.
 */
@Composable
fun ScanStatusCard(
    state: ScanUiState,
    onScanNow: () -> Unit,
    onCancel: () -> Unit,
    onOpen: (String) -> Unit,
    modifier: Modifier = Modifier,
) {
    Card(
        modifier = modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(8.dp),
        ) {
            when {
                state.showStrip -> ProgressRow(state, onCancel, onOpen, Modifier)
                state.busy -> Text(stringResource(R.string.scan_finishing))
                else -> {
                    Row(
                        modifier = Modifier.fillMaxWidth(),
                        horizontalArrangement = Arrangement.spacedBy(12.dp),
                        verticalAlignment = Alignment.CenterVertically,
                    ) {
                        Column(
                            modifier = Modifier.weight(1f),
                            verticalArrangement = Arrangement.spacedBy(2.dp),
                        ) {
                            val lastScan = state.lastScan
                            if (lastScan != null) {
                                val dateFormat = remember {
                                    DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
                                }
                                Text(
                                    text = stringResource(
                                        R.string.scan_card_title_scanned,
                                        dateFormat.format(Date(lastScan.at)),
                                    ),
                                    style = MaterialTheme.typography.titleMedium,
                                )
                                Text(
                                    text = stringResource(R.string.scan_card_subtitle, lastScan.joined),
                                    style = MaterialTheme.typography.bodySmall,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            } else {
                                Text(
                                    text = stringResource(R.string.account_no_scan_yet),
                                    style = MaterialTheme.typography.bodyMedium,
                                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                                )
                            }
                        }
                        Button(onClick = onScanNow, enabled = state.canRequestScan()) {
                            Text(stringResource(R.string.scan_card_button))
                        }
                    }
                }
            }
            // A scan that was asked for and did not run, in words that are
            // true right now: see refusalNotice().
            state.refusalNotice()?.let { notice ->
                Text(
                    text = scanNoticeText(notice),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.error,
                )
            }
        }
    }
}

/** The words for a [ScanNotice]. Which notice applies, and for how long it stays
 *  true, is decided where the notice is made. */
@Composable
fun scanNoticeText(notice: ScanNotice): String = when (notice) {
    is ScanNotice.Error -> scanErrorText(notice.code)
    is ScanNotice.RunFailed -> scanRunFailureText(notice.failure)
    ScanNotice.NotStarted -> stringResource(R.string.scan_not_started)
    ScanNotice.OtherScanRunning -> stringResource(R.string.account_scan_in_progress)
}

/** What to tell the user about a run in which every check failed. Past tense,
 *  like the settings screen's last-scan card: it reports an outcome. */
@Composable
fun scanRunFailureText(failure: ScanRunFailure): String {
    val reason = failure.reason
    return if (reason != null) {
        stringResource(R.string.account_last_scan_failed_reason, failure.failed, reason)
    } else {
        stringResource(R.string.account_last_scan_failed, failure.failed)
    }
}

/** What to tell the user about a failed manual scan. */
@Composable
fun scanErrorText(error: String): String {
    val dedicated = scanErrorRes(error)
    return if (dedicated != null) {
        stringResource(dedicated)
    } else {
        stringResource(R.string.account_error, error)
    }
}
