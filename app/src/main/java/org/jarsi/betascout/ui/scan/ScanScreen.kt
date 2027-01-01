package org.jarsi.betascout.ui.scan

import android.os.SystemClock
import androidx.compose.foundation.background
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.itemsIndexed
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import org.jarsi.betascout.ui.components.StatusBadgeChip
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.*
import kotlinx.coroutines.flow.collectLatest

@Composable
internal fun ScanDestination(
    status: ScanStatusViewModel,
    back: () -> Unit,
    onBound: (String) -> Unit,
    screen: ScanScreenViewModel = hiltViewModel(),
) {
    val live by screen.state.collectAsStateWithLifecycle()
    val owner by status.state.collectAsStateWithLifecycle()
    LaunchedEffect(live?.token) { live?.let { onBound(it.token) } }
    LifecycleResumeEffect(Unit) {
        status.recheckCooldown()
        onPauseOrDispose { }
    }
    val shown = live?.takeIf { owner.signedIn && !owner.needsLogin && it.generation == owner.sessionGeneration }
    ScanScreen(shown, owner.needsLogin, owner.blocked, back) {
        if (shown != null) screen.cancel(shown.token, owner.sessionGeneration)
    }
}

// Keep the counts on their own line at every font scale when height permits.
internal fun compactScanHeader(height: Dp): Boolean =
    height < 380.dp

@Composable
internal fun ScanScreen(
    live: LiveScan?,
    expired: Boolean,
    blocked: Boolean,
    back: () -> Unit,
    cancel: () -> Unit,
) {
    val frame = live?.view?.frame
    val end = when {
        expired -> ScanEnd.EXPIRED
        frame == null -> ScanEnd.INTERRUPTED
        else -> frame.end
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val compact = compactScanHeader(maxHeight)
        val resultMaxWidth = maxWidth * 0.4f
        Column(Modifier.fillMaxSize()) {
            Row(verticalAlignment = Alignment.CenterVertically) {
                IconButton(onClick = back) {
                    Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
                }
                Text(stringResource(R.string.scan_title), style = MaterialTheme.typography.titleLarge,
                    maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
            if (live == null || end == ScanEnd.EXPIRED) {
                Text(stringResource((end ?: ScanEnd.INTERRUPTED).message(blocked)),
                    Modifier.weight(1f).padding(horizontal = 16.dp))
            } else {
                key(live.token) {
                    val list = rememberLazyListState()
                    val following = rememberSaveable { mutableStateOf(true) }
                    ScanHeader(live.view, blocked, compact, following.value)
                    ScanList(live.view, list, following, resultMaxWidth, Modifier.weight(1f))
                }
            }
            val action = when {
                end != null -> R.string.back
                frame?.cancelling == true -> R.string.account_scan_cancelling
                frame?.canCancel == true -> R.string.account_scan_cancel
                else -> R.string.scan_finishing
            }
            OutlinedButton(
                onClick = if (end != null) back else cancel,
                enabled = end != null || frame?.canCancel == true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (compact) 0.dp else 8.dp),
            ) {
                Text(stringResource(action), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

@Composable
internal fun ScanBar(frame: ScanFrame) {
    val label = stringResource(R.string.scan_processed, frame.done, frame.total)
    LinearProgressIndicator(
        progress = { frame.fraction },
        modifier = Modifier.fillMaxWidth().clearAndSetSemantics {
            stateDescription = label
            progressBarRangeInfo = ProgressBarRangeInfo(frame.fraction, 0f..1f)
        },
    )
}

@Composable
private fun ScanHeader(view: ScanView, blocked: Boolean, compact: Boolean, following: Boolean) {
    val frame = view.frame
    val current = frame.current
    val context = LocalContext.current
    val eta = frame.secondsLeft(SystemClock.elapsedRealtime())
    val message = when {
        frame.end == ScanEnd.FAILED && frame.done > 0 && frame.pages.all { it == PageResult.Failed } ->
            stringResource(R.string.account_last_scan_failed, frame.done)
        frame.end != null -> stringResource(frame.end.message(blocked))
        frame.targets == null -> stringResource(R.string.scan_card_starting)
        !following && current != null -> stringResource(R.string.account_scan_progress,
            frame.done + 1, frame.total, current.label)
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (compact) 0.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 8.dp),
    ) {
        if (frame.targets != null) ScanBar(frame)
        val scroll = key(frame.end, following) { rememberScrollState() }
        val line = Modifier.horizontalScroll(scroll)
        Row(line, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (frame.targets != null) {
                Text(stringResource(R.string.scan_fraction, frame.done, frame.total),
                    modifier = Modifier.clearAndSetSemantics { },
                    style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleLarge)
            }
            if (message != null) Text(message, style = MaterialTheme.typography.bodyMedium)
            if (eta != null) Text(context.estimate(eta), style = MaterialTheme.typography.bodyMedium)
            if (compact && frame.targets != null) Counts(view)
        }
        if (!compact && frame.targets != null) {
            Row(Modifier.horizontalScroll(rememberScrollState()), horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                Counts(view)
            }
        }
    }
}

@Composable
private fun Counts(view: ScanView) {
    for ((result, count) in view.counts) {
        Text(stringResource(R.string.scan_count, stringResource(result.label(true)), count),
            style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun ScanList(
    view: ScanView,
    list: LazyListState,
    following: MutableState<Boolean>,
    resultMaxWidth: Dp,
    modifier: Modifier,
) {
    val frame = view.frame
    val index = frame.current?.let { frame.done }
    val current by rememberUpdatedState(index)
    // Immediate position requests below do not start a scroll gesture. Observe
    // real scroll sessions, including flings and accessibility scroll actions.
    LaunchedEffect(list) {
        var manual = false
        snapshotFlow { Triple(current, list.isScrollInProgress, list.layoutInfo.viewportSize.height) }
            .collectLatest { (row, scrolling, height) ->
                if (scrolling) {
                    manual = true
                    return@collectLatest
                }
                val layout = list.layoutInfo
                val visible = layout.visibleItemsInfo.any { it.index == row }
                following.value = followAfterScroll(following.value, manual, visible)
                manual = false
                if (row == null || height == 0) return@collectLatest
                val size = layout.visibleItemsInfo.maxOfOrNull { it.size } ?: 1
                val target = followTarget(row, following.value, height / size.coerceAtLeast(1))
                    ?: return@collectLatest
                list.requestScrollToItem(target)
                withFrameNanos { }
                withFrameNanos { }
                val measured = list.layoutInfo
                val item = measured.visibleItemsInfo.find { it.index == row }
                if (!list.isScrollInProgress && (item == null || item.offset + item.size > measured.viewportEndOffset)) {
                    list.requestScrollToItem(row)
                }
            }
    }
    LazyColumn(modifier.fillMaxWidth(), state = list) {
        itemsIndexed(frame.targets.orEmpty(), key = { _, app -> app.packageName }) { i, app ->
            ScanRow(app, view.results.getOrNull(i), i == index, frame.end != null, resultMaxWidth)
        }
    }
}

@Composable
internal fun ScanRow(
    app: ScanTarget,
    result: ScanResult?,
    active: Boolean,
    ended: Boolean,
    resultMaxWidth: Dp,
) {
    val colors = MaterialTheme.colorScheme
    val checking = if (active) stringResource(R.string.scan_notification_title) else null
    Row(
        Modifier.fillMaxWidth().testTag("scan_row").background(if (active) colors.secondaryContainer else colors.surface)
            .semantics(mergeDescendants = true) { if (checking != null) stateDescription = checking }
            .padding(horizontal = 16.dp, vertical = 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).background(colors.surfaceContainerHigh, CircleShape)
            .clearAndSetSemantics { }, contentAlignment = Alignment.Center) {
            Text(app.label.take(1).uppercase(), style = MaterialTheme.typography.labelMedium)
        }
        val color = when {
            active -> colors.onSecondaryContainer
            result == null -> colors.onSurfaceVariant.copy(alpha = 0.78f)
            else -> colors.onSurface
        }
        Text(app.label, Modifier.weight(1f), color = color, maxLines = 1, overflow = TextOverflow.Ellipsis)
        val limit = Modifier.widthIn(max = resultMaxWidth)
        when (val item = result.presentation(active, ended, colors)) {
            ScanPresentation.Checking ->
                CircularProgressIndicator(Modifier.size(18.dp).clearAndSetSemantics { }, strokeWidth = 2.dp)
            ScanPresentation.Waiting -> Unit
            is ScanPresentation.Chip -> StatusBadgeChip(item.style, limit)
            is ScanPresentation.Plain -> Row(
                limit,
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(4.dp),
            ) {
                val font = MaterialTheme.typography.labelLarge
                if (item.warning) {
                    Icon(
                        Icons.Default.Warning, contentDescription = null, tint = item.color,
                        modifier = Modifier.size(with(LocalDensity.current) { font.fontSize.toDp() })
                            .testTag("failure_warning"),
                    )
                }
                Text(stringResource(item.label), style = font, fontWeight = item.weight,
                    textAlign = TextAlign.End, color = item.color)
            }
        }
    }
}
