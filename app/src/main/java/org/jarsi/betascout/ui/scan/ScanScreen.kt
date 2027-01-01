package org.jarsi.betascout.ui.scan

import android.os.SystemClock
import androidx.activity.compose.BackHandler
import androidx.compose.animation.core.FastOutSlowInEasing
import androidx.compose.animation.core.tween
import androidx.compose.foundation.gestures.animateScrollBy
import androidx.compose.foundation.background
import androidx.compose.ui.layout.SubcomposeLayout
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.LazyListState
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Warning
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.testTag
import org.jarsi.betascout.ui.components.StatusBadgeChip
import org.jarsi.betascout.ui.applist.StatusBadge
import org.jarsi.betascout.ui.components.style
import org.jarsi.betascout.ui.appdetail.title
import org.jarsi.betascout.ui.components.NameAndStatus
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.Saver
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
import androidx.compose.ui.unit.sp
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
    openDetail: (String) -> Unit,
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
    ScanScreen(shown, owner.needsLogin, owner.blocked, back, openDetail,
        cancel = { if (shown != null) screen.cancel(shown.token, owner.sessionGeneration) },
        expiryProgress = if (owner.needsLogin) screen.expiryProgress else null,
    )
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
    openDetail: (String) -> Unit,
    cancel: () -> Unit,
    expiryProgress: ScanProgress? = null,
) {
    val frame = live?.view?.frame
    val end = when {
        expired -> ScanEnd.EXPIRED
        frame == null -> ScanEnd.INTERRUPTED
        else -> frame.end
    }
    BoxWithConstraints(Modifier.fillMaxSize()) {
        val summary = live?.view?.summary()?.takeUnless { expired }
        val compact = compactScanHeader(maxHeight)
        var filtering by remember(live?.token, compact) { mutableStateOf(false) }
        val close = if (filtering) ({ filtering = false }) else back
        BackHandler(enabled = filtering) { filtering = false }
        Column(Modifier.fillMaxSize()) {
            if (!compact || summary == null) ScanTitle(back)
            when {
                live == null || end == ScanEnd.EXPIRED || (end != null && summary == null) -> {
                    // There is no plan to display after expiry or process loss.
                    val progress = if (end == ScanEnd.EXPIRED) expiryProgress ?: frame?.progress else null
                    val message = ScanSummary(end ?: ScanEnd.INTERRUPTED, progress?.checked ?: 0,
                        progress?.total ?: 0, null, emptyMap())
                    LazyColumn(Modifier.weight(1f)) { item { ScanResultBlock(message, blocked) } }
                }
                summary != null -> key(live.token) {
                    var choice by rememberSaveable { mutableStateOf(ScanChoice.ALL) }
                    val selected = summary.resolve(choice)
                    val sections = remember(live.view, selected, compact) { live.view.sections(selected, compact) }
                    // Consume the same slot on every restore. A separate key per form
                    // would leave the old portrait anchor waiting across landscape.
                    val scroll = rememberSaveable(compact, saver = SummaryScroll.saver(compact)) { SummaryScroll() }
                    val list = remember(sections, scroll) { scroll.restore(sections) }
                    SideEffect { scroll.bind(sections, list) }
                    fun choose(next: ScanChoice) {
                        choice = selected.toggle(next)
                        scroll.reset()
                        list.requestScrollToItem(0)
                    }
                    LaunchedEffect(selected, choice) {
                        if (selected != choice) choice = selected
                    }
                    if (compact) {
                        CompactSummary(summary, blocked, selected, filtering, close) { filtering = !filtering }
                    }
                    if (filtering) {
                        CompactFilters(summary, selected, Modifier.weight(1f)) {
                            choose(it)
                            filtering = false
                        }
                    } else {
                        val targets = live.view.frame.targets.orEmpty()
                        val filter = if (selected == ScanChoice.ALL) null
                            else stringResource(selected.filterStyle(MaterialTheme.colorScheme).label)
                        LazyColumn(Modifier.weight(1f).fillMaxWidth().testTag("scan_list")
                            .semantics { if (filter != null) stateDescription = filter }, state = list) {
                            if (!compact) {
                                item("#result") { ScanResultBlock(summary, blocked) }
                                item("#counts") { ScanCounts(summary, selected, ::choose) }
                            }
                            if (sections.changes.isNotEmpty()) {
                                item("#changes") { ResultSection(R.string.scan_changed) }
                                items(sections.changes.size, key = { "#change:" + targets[sections.changes[it]].packageName }) {
                                    val index = sections.changes[it]
                                    val target = targets[index]
                                    val page = live.view.frame.pages[index] as PageResult.Stored
                                    ScanRow(target, null, false, true, compact,
                                        change = requireNotNull(page.change), openDetail = openDetail)
                                }
                            }
                            fun rows(indices: List<Int>, prefix: String) {
                                items(indices.size, key = { prefix + targets[indices[it]].packageName }) { position ->
                                    val i = indices[position]
                                    ScanRow(targets[i], live.view.results.getOrNull(i), false, true,
                                        compact, openDetail = openDetail)
                                }
                            }
                            if (sections.joinNow.isNotEmpty()) {
                                item("#join") { ResultSection(R.string.scan_join_now) }
                                rows(sections.joinNow, "#join:")
                            }
                            if (sections.allTitle) {
                                item("#all") { ResultSection(R.string.scan_all_results) }
                            }
                            rows(sections.rows, "")
                        }
                    }
                }
                else -> key(live.token) {
                    val following = rememberSaveable { mutableStateOf(true) }
                    ScanHeader(live.view, compact, following.value)
                    ScanList(live.view, following, Modifier.weight(1f), compact, openDetail)
                }
            }
            val action = when {
                end != null -> R.string.back
                frame?.cancelling == true -> R.string.account_scan_cancelling
                frame?.canCancel == true -> R.string.account_scan_cancel
                else -> R.string.scan_finishing
            }
            OutlinedButton(
                onClick = if (end != null) close else cancel,
                enabled = end != null || frame?.canCancel == true,
                modifier = Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (compact) 0.dp else 8.dp)
                    .testTag("scan_action"),
            ) {
                Text(stringResource(action), maxLines = 1, overflow = TextOverflow.Ellipsis)
            }
        }
    }
}

// Capture the visible package on demand, both for a live membership update
// and when Navigation saves the destination while its detail page is open.
private class SummaryScroll(initial: ScanAnchor = ScanAnchor()) {
    private var capture: () -> ScanAnchor = { initial }

    fun bind(sections: ScanSections, list: LazyListState) {
        capture = { sections.anchor(list.firstVisibleItemIndex, list.firstVisibleItemScrollOffset) }
    }

    fun reset() {
        capture = { ScanAnchor() }
    }

    fun restore(sections: ScanSections): LazyListState {
        val anchor = capture()
        return LazyListState(sections.indexOf(anchor), anchor.offset)
    }

    companion object {
        fun saver(compact: Boolean): Saver<SummaryScroll, IntArray> {
            val form = if (compact) 1 else 0
            return Saver(
                save = { scroll -> scroll.capture().let { intArrayOf(form, it.group.ordinal, it.index, it.offset) } },
                restore = {
                    if (it.size != 4 || it[0] != form) null
                    else SummaryScroll(ScanAnchor(ScanGroup.entries[it[1]], it[2], it[3]))
                },
            )
        }
    }
}

@Composable
internal fun ResultSection(label: Int) {
    SectionTitle(stringResource(label), Modifier.padding(horizontal = 16.dp, vertical = 6.dp))
}

@Composable
internal fun SectionTitle(text: String, modifier: Modifier) {
    Text(text, modifier.semantics { heading() },
        style = MaterialTheme.typography.titleSmall, color = MaterialTheme.colorScheme.primary)
}

@Composable
private fun ScanTitle(back: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        IconButton(onClick = back) {
            Icon(Icons.AutoMirrored.Filled.ArrowBack, stringResource(R.string.back))
        }
        Text(
            stringResource(R.string.scan_title),
            style = MaterialTheme.typography.titleLarge,
            maxLines = 1, overflow = TextOverflow.Ellipsis,
        )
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
private fun ScanHeader(view: ScanView, compact: Boolean, following: Boolean) {
    val frame = view.frame
    val current = frame.current
    val context = LocalContext.current
    val eta = frame.secondsLeft(SystemClock.elapsedRealtime())
    val message = when {
        frame.targets == null -> stringResource(R.string.scan_card_starting)
        !following && current != null -> stringResource(R.string.account_scan_progress,
            frame.ordinal, frame.total, current.label)
        else -> null
    }
    Column(
        Modifier.fillMaxWidth().padding(horizontal = 16.dp, vertical = if (compact) 0.dp else 8.dp),
        verticalArrangement = Arrangement.spacedBy(if (compact) 0.dp else 8.dp),
    ) {
        if (frame.showFraction) ScanBar(frame)
        val scroll = key(following) { rememberScrollState() }
        val line = Modifier.horizontalScroll(scroll)
        Row(line, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
            if (frame.showFraction) {
                Text(stringResource(R.string.scan_fraction, frame.ordinal, frame.total),
                    modifier = Modifier.semantics { hideFromAccessibility() },
                    style = if (compact) MaterialTheme.typography.labelLarge else MaterialTheme.typography.titleLarge)
            }
            if (message != null) Text(message, style = MaterialTheme.typography.bodyMedium)
            if (eta != null) Text(context.estimate(eta), style = MaterialTheme.typography.bodyMedium)
            if (compact && frame.showFraction) Counts(view)
        }
        if (!compact && frame.showFraction) {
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

private data class FollowInput(val row: Int?, val browsing: Boolean, val height: Int, val stride: Int)

@Composable
private fun FollowScan(list: LazyListState, index: Int?, following: MutableState<Boolean>) {
    val current by rememberUpdatedState(index)
    LaunchedEffect(list) {
        var positioned = false
        var manual = false
        var automatic by mutableStateOf(false)
        snapshotFlow {
            val info = list.layoutInfo
            FollowInput(current, !automatic && list.isScrollInProgress, info.viewportSize.height,
                info.visibleItemsInfo.firstOrNull()?.size ?: 0)
        }.collectLatest { (row, browsing, height, stride) ->
            if (browsing) {
                manual = true
                return@collectLatest
            }
            if (row == null || stride == 0 || height == 0) return@collectLatest
            val visible = list.layoutInfo.visibleItemsInfo.any { it.index == row }
            following.value = followAfterScroll(following.value, manual, visible)
            manual = false
            val first = followTarget(row, following.value, height / stride) ?: return@collectLatest
            // A newer page cancels this tween. Measure from the actual
            // fractional position, including any interrupted animation.
            val distance = (first - list.firstVisibleItemIndex) * stride - list.firstVisibleItemScrollOffset
            val animate = animateFollow(positioned, distance, height)
            positioned = true
            if (distance == 0) return@collectLatest
            automatic = true
            try {
                if (animate) list.animateScrollBy(distance.toFloat(), tween(260, easing = FastOutSlowInEasing))
                else list.scrollToItem(first)
            } finally {
                automatic = false
            }
        }
    }
}

@Composable
private fun ScanList(
    view: ScanView,
    following: MutableState<Boolean>,
    modifier: Modifier,
    compact: Boolean,
    openDetail: (String) -> Unit,
) {
    val frame = view.frame
    val index = frame.current?.let { frame.cursor }
    val anchor = index ?: (frame.cursor - 1).takeIf { it >= 0 }
    val targets = frame.targets.orEmpty()
    val rows: @Composable (LazyListState, Dp) -> Unit = { state, height ->
        LazyColumn(Modifier.fillMaxWidth().testTag("scan_list"), state = state) {
            items(targets.size, key = { targets[it].packageName }) { i ->
                ScanRow(targets[i], view.results.getOrNull(i), i == index, false,
                    compact = compact, height = height, openDetail = { pkg ->
                        // Looking at a result is deliberate browsing. Keep the
                        // anchor on return even if the run advanced meanwhile.
                        following.value = false
                        openDetail(pkg)
                    })
            }
        }
    }
    if (targets.isEmpty()) {
        Spacer(modifier)
    } else {
        // A result replacing a spinner must not resize a visible row. Measure
        // one of each localized presentation, independent of the list length.
        SubcomposeLayout(modifier.fillMaxWidth()) { constraints ->
            val available = constraints.maxHeight
            val sample = targets.first()
            val minimum = subcompose("samples") {
                ScanResult.entries.forEach { result ->
                    ScanRow(sample, result, false, false, compact, openDetail = null)
                }
            }.maxOf { it.measure(constraints.copy(minHeight = 0)).height }.coerceAtLeast(1)
            val capacity = (available / minimum).coerceAtLeast(1)
            // Keep the natural row height. Leave any spare pixels above
            // the list instead of stretching every row to fill the viewport.
            val stride = minimum.coerceAtMost(available)
            val height = stride * capacity
            val column = subcompose("rows") {
                val first = followTarget(anchor, following.value, capacity) ?: 0
                val liveList = rememberLazyListState(initialFirstVisibleItemIndex = first)
                FollowScan(liveList, anchor, following)
                rows(liveList, stride.toDp())
            }.single().measure(constraints.copy(minHeight = height, maxHeight = height))
            layout(constraints.maxWidth, available) {
                column.placeRelative(0, available - height)
            }
        }
    }
}

@Composable
internal fun ScanRow(
    app: ScanTarget,
    result: ScanResult?,
    active: Boolean,
    ended: Boolean,
    compact: Boolean = false,
    height: Dp? = null,
    change: BetaChange? = null,
    openDetail: ((String) -> Unit)?,
) {
    val colors = MaterialTheme.colorScheme
    // A null callback is a measurement sample, never a result or a tap target.
    val semantics = if (openDetail == null) Modifier.clearAndSetSemantics { } else
        Modifier.testTag(if (change == null) "scan_row" else "change_" + app.packageName)
    val action = if (openDetail == null || (result == null && change == null)) Modifier else Modifier.clickable(
        onClickLabel = stringResource(R.string.scan_open_detail),
    ) { openDetail(app.packageName) }
    val checking = if (active) stringResource(R.string.scan_notification_title) else null
    Row(
        Modifier.fillMaxWidth().then(semantics).background(if (active) colors.secondaryContainer else colors.surface)
            .then(action)
            .semantics(mergeDescendants = true) { if (checking != null) stateDescription = checking }
            .then(if (height == null) Modifier.heightIn(min = 48.dp) else Modifier.height(height))
            .padding(horizontal = 16.dp, vertical = if (compact) 2.dp else 10.dp),
        horizontalArrangement = Arrangement.spacedBy(10.dp),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        Box(Modifier.size(32.dp).background(colors.surfaceContainerHigh, CircleShape)
            .clearAndSetSemantics { testTag = "scan_avatar" }, contentAlignment = Alignment.Center) {
            Text(org.jarsi.betascout.ui.components.appInitial(app.label), style = MaterialTheme.typography.labelMedium)
        }
        val color = when {
            active -> colors.onSecondaryContainer
            result == null && change == null -> colors.onSurfaceVariant.copy(alpha = 0.78f)
            else -> colors.onSurface
        }
        NameAndStatus(
            gap = 10.dp,
            modifier = Modifier.weight(1f),
            name = {
                Text(app.label, color = color, maxLines = 1, overflow = TextOverflow.Ellipsis,
                    style = if (compact) MaterialTheme.typography.bodyMedium else MaterialTheme.typography.bodyLarge)
            },
        ) {
            if (change != null) {
                StatusBadgeChip(change.badge.style(colors).copy(label = change.title))
            } else when (val item = result.presentation(active, ended, colors)) {
                ScanPresentation.Checking ->
                    CircularProgressIndicator(Modifier.size(18.dp).clearAndSetSemantics { }, strokeWidth = 2.dp)
                ScanPresentation.Waiting -> Unit
                is ScanPresentation.Chip -> StatusBadgeChip(item.style)
                is ScanPresentation.Plain -> Row(
                    verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(4.dp),
                ) {
                    // Two lines fit beside the 32 dp initial at normal scale.
                    val font = MaterialTheme.typography.labelMedium.copy(lineHeight = 15.sp)
                    if (item.warning) {
                        Icon(
                            Icons.Default.Warning, contentDescription = null, tint = item.color,
                            modifier = Modifier.size(with(LocalDensity.current) { font.fontSize.toDp() })
                                .testTag("failure_warning"),
                        )
                    }
                    Text(stringResource(item.label), style = font,
                        textAlign = TextAlign.Start, color = item.color)
                }
            }
        }
    }
}

internal val BetaChange.badge: StatusBadge
    get() = when (this) {
        BetaChange.OPENED, BetaChange.NEW_BETA -> StatusBadge.OPEN
        BetaChange.FILLED -> StatusBadge.FULL
        BetaChange.CLOSED -> StatusBadge.CLOSED
        else -> error("Only programme changes have summary badges")
    }
