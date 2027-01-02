package org.jarsi.betascout.ui.scan

import android.content.Context
import androidx.compose.material3.ColorScheme
import androidx.compose.ui.graphics.Color
import org.jarsi.betascout.ui.components.BadgeStyle
import org.jarsi.betascout.ui.components.style
import org.jarsi.betascout.ui.applist.StatusBadge
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.jarsi.betascout.domain.ScanResult
import org.jarsi.betascout.domain.ScanView
import org.jarsi.betascout.domain.ScanFrame
import org.jarsi.betascout.domain.project
import org.jarsi.betascout.work.ScanRunStore
import org.jarsi.betascout.work.ScanViews
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.ScanEnd
import org.jarsi.betascout.work.ScanAttempt

internal fun animateFollow(positioned: Boolean, distance: Int, viewport: Int) =
    positioned && distance != 0 && distance in -viewport..viewport

internal fun followTarget(current: Int?, following: Boolean, rows: Int): Int? =
    current?.takeIf { following }?.let { (it - (rows - 1).coerceAtLeast(0)).coerceAtLeast(0) }

internal fun followAfterScroll(following: Boolean, manual: Boolean, visible: Boolean) =
    if (manual) visible else following

internal class AutoOpen(var pending: String?) {
    fun requestFull(generation: Long, enqueue: (androidx.work.OneTimeWorkRequest) -> Unit) {
        val request = org.jarsi.betascout.work.BetaScanScheduler.manualScanRequest(
            force = true, sessionGeneration = generation,
        )
        if (reserve(request.id.toString())) enqueue(request)
    }

    fun reserve(id: String): Boolean {
        if (pending != null) return false
        pending = id
        return true
    }

    fun retire(id: String) {
        if (pending == id) pending = null
    }

    fun take(run: ScanAttempt?, generation: Long?, resumed: Boolean): String? {
        if (!resumed || run == null || !run.full || !run.manual || run.generation != generation ||
            pending != run.workId.toString()) return null
        pending = null
        return run.token.takeIf { run.visibleAtAdmission || run.frame.value.end == null }
    }
}

internal fun canReattach(id: String?, generation: Long?, run: ScanAttempt): Boolean =
    run.manual && run.workId.toString() == id && generation == run.generation && run.frame.value.end == null

internal fun etaParts(seconds: Long): List<Long> =
    if (seconds < 60) listOf(seconds) else listOf(seconds / 60, seconds % 60)

internal fun Context.estimate(seconds: Long): String {
    val parts = etaParts(seconds)
    return if (parts.size == 1) getString(R.string.scan_eta_short, parts[0])
    else getString(R.string.scan_eta_long, parts[0], parts[1])
}

internal sealed interface ScanPresentation {
    data class Chip(val style: BadgeStyle) : ScanPresentation
    data class Plain(
        val label: Int,
        val color: Color,
        val warning: Boolean = false,
    ) : ScanPresentation
    data object Checking : ScanPresentation
    data object Waiting : ScanPresentation
}

internal fun ScanResult?.presentation(active: Boolean, ended: Boolean, colors: ColorScheme): ScanPresentation {
    if (active) return ScanPresentation.Checking
    val badge = when (this) {
        ScanResult.JOINED -> StatusBadge.JOINED
        ScanResult.OPEN -> StatusBadge.OPEN
        ScanResult.FULL -> StatusBadge.FULL
        ScanResult.CLOSED -> StatusBadge.CLOSED
        ScanResult.BETA -> StatusBadge.BETA
        ScanResult.NONE -> return ScanPresentation.Chip(
            BadgeStyle(R.string.tab_no_beta, colors.surfaceContainerHighest, colors.onSurfaceVariant, R.drawable.ic_no_beta),
        )
        ScanResult.FAILED -> return ScanPresentation.Plain(R.string.scan_check_failed, colors.error, warning = true)
        null -> return if (ended) ScanPresentation.Plain(R.string.scan_untouched, colors.onSurfaceVariant)
            else ScanPresentation.Waiting
    }
    return ScanPresentation.Chip(badge.style(colors))
}

internal fun ScanResult.label(count: Boolean = false): Int = when (this) {
    ScanResult.JOINED -> R.string.tab_joined
    ScanResult.OPEN -> R.string.badge_open
    ScanResult.FULL -> R.string.badge_full
    ScanResult.NONE -> R.string.tab_no_beta
    ScanResult.CLOSED -> R.string.badge_closed
    ScanResult.FAILED -> if (count) R.string.scan_failed_count else R.string.scan_check_failed
    ScanResult.BETA -> R.string.badge_beta
}

internal fun ScanEnd.message(blocked: Boolean): Int = when (this) {
    ScanEnd.COMPLETE -> R.string.scan_complete
    ScanEnd.CANCELLED -> R.string.scan_cancelled
    ScanEnd.BLOCKED -> if (blocked) R.string.account_scan_blocked else R.string.scan_limited
    ScanEnd.REPEATED -> R.string.scan_repeated
    ScanEnd.FAILED -> R.string.scan_failed
    ScanEnd.EXPIRED -> R.string.account_relogin
    ScanEnd.INTERRUPTED -> R.string.scan_interrupted
    ScanEnd.UNRECORDED -> R.string.scan_unrecorded
}

data class LiveScan(val token: String, val generation: Long, val manual: Boolean, val view: ScanView)

/** Scoped to one back stack entry. Only the identity of a still live request
 * can survive process death. Never bind to the next periodic slot. */
@HiltViewModel
class ScanScreenViewModel @Inject constructor(
    private val saved: SavedStateHandle,
    private val runs: ScanRunStore,
    views: ScanViews,
) : ViewModel() {
    private val bound = MutableStateFlow<ScanAttempt?>(null)
    private val display = MutableStateFlow<LiveScan?>(null)
    val state = display.asStateFlow()

    // The session observer may hide the projection before the expiry event
    // clears the plan. Only read the numbers from this destination's attempt.
    internal val expiryProgress get() = bound.value?.frame?.value?.progress

    init {
        viewModelScope.launch {
            combine(runs.latest, runs.lastManual) { current, requested -> current to requested }
                .collect { (current, requested) ->
                    val token = saved.get<String>("bound") ?: saved.get<String>("attemptId")
                    val exact = listOfNotNull(current, requested).firstOrNull { it.token == token }
                    val retry = requested?.takeIf { canReattach(saved["work"], saved["generation"], it) }
                    val match = exact ?: retry ?: return@collect
                    saved["bound"] = match.token
                    saved["generation"] = match.generation
                    saved["work"] = match.workId.toString().takeIf {
                        match.manual && (match.frame.value.end == null || match.frame.value.end == ScanEnd.INTERRUPTED)
                    }
                    bound.value = match
                }
        }
        viewModelScope.launch {
            bound.collectLatest { run ->
                display.value = run?.let { LiveScan(it.token, it.generation, it.manual, ScanFrame().project()) }
                if (run != null) views.observe(run).collect { view ->
                    val end = run.frame.value.end
                    if (end != null && end != ScanEnd.INTERRUPTED) saved.remove<String>("work")
                    display.value = view?.let { LiveScan(run.token, run.generation, run.manual, it) }
                }
            }
        }
    }

    fun cancel(token: String, generation: Long?) {
        runs.active(token, generation)?.takeIf { it == bound.value }?.cancel()
    }
}
