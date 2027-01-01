package org.jarsi.betascout.domain

data class ScanProgress(val checked: Int, val total: Int)

data class ScanTarget(val packageName: String, val label: String)

sealed interface PageResult {
    data class Stored(val live: LiveBetaStatus, val membership: ObservedMembership,
        val change: BetaChange? = null) : PageResult
    data object Skipped : PageResult
    data object Failed : PageResult
}

enum class ScanEnd { COMPLETE, CANCELLED, BLOCKED, REPEATED, FAILED, EXPIRED, INTERRUPTED, UNRECORDED }

sealed interface ScanEvent {
    data object Admitted : ScanEvent
    data class Plan(val targets: List<ScanTarget>) : ScanEvent
    data class Page(
        val packageName: String,
        val result: PageResult,
        val stop: ScanEnd? = null,
        val transition: StatusTransition? = null,
    ) : ScanEvent
    data object Expired : ScanEvent
    data object Sealed : ScanEvent
}

/** Pages always form a prefix of the fixed plan. No account or session material. */
data class ScanFrame(
    val targets: List<ScanTarget>? = null,
    val pages: List<PageResult> = emptyList(),
    val firstMs: Long = 0,
    val lastMs: Long = 0,
    val stop: ScanEnd? = null,
    val finishing: Boolean = false,
    val cancelling: Boolean = false,
    val end: ScanEnd? = null,
    /** Elapsed time at admission and termination, separate from the page intervals used for ETA. */
    val admittedMs: Long? = null,
    val endedMs: Long? = null,
    /** Only the two counts can outlive the session on its open scan screen. */
    val expiredProgress: ScanProgress? = null,
) {
    val total get() = targets.orEmpty().size
    val showFraction get() = total > 0
    val cursor get() = pages.size
    val done get() = pages.count { it != PageResult.Skipped }
    /** Visible position. Counts and progress indicators always use done. */
    val ordinal get() = if (current != null) done + 1 else expiredProgress?.checked ?: done
    val fraction get() = if (total == 0) 0f else done.toFloat() / total
    val current get() = targets?.getOrNull(cursor)?.takeIf { end == null && stop == null && !finishing }
    val canCancel get() = end == null && !finishing && !cancelling && stop == null &&
        (targets == null || current != null)

    fun next(event: ScanEvent, nowMs: Long): ScanFrame = when (event) {
        ScanEvent.Admitted -> copy(admittedMs = admittedMs ?: nowMs)
        is ScanEvent.Plan -> copy(targets = event.targets)
        is ScanEvent.Page -> {
            check(current?.packageName == event.packageName)
            copy(
                pages = pages + event.result,
                firstMs = if (done == 0 && event.result != PageResult.Skipped) nowMs else firstMs,
                lastMs = if (event.result == PageResult.Skipped) lastMs else nowMs,
                stop = event.stop,
            )
        }
        ScanEvent.Expired -> expired()
        ScanEvent.Sealed -> copy(finishing = true)
    }

    internal val progress get() = expiredProgress ?: if (total > 0) ScanProgress(done, total) else null

    internal fun expired() = ScanFrame(
        end = ScanEnd.EXPIRED,
        expiredProgress = progress,
    )

    /** Measure between completions so the first fetch does not dilute the crawl delay. */
    fun secondsLeft(nowMs: Long): Long? {
        if (current == null || cancelling || done < 2 || lastMs <= firstMs) return null
        val remaining = (lastMs - firstMs) * (total - cursor) / (done - 1) - (nowMs - lastMs).coerceAtLeast(0)
        return if (remaining > 0) (remaining + 999) / 1000 else null
    }
}

enum class ScanResult { JOINED, OPEN, FULL, NONE, CLOSED, FAILED, BETA }

data class ScanView(
    val frame: ScanFrame,
    val results: List<ScanResult?>,
    val counts: Map<ScanResult, Int>,
)

fun ScanFrame.project(
    marks: Map<String, UserBetaState> = emptyMap(),
    catalog: Map<String, KnownBetaStatus> = emptyMap(),
): ScanView {
    val results = pages.mapIndexed { index, page ->
        when (page) {
            PageResult.Skipped -> null
            PageResult.Failed -> ScanResult.FAILED
            is PageResult.Stored -> {
                val pkg = requireNotNull(targets)[index].packageName
                when (classifyBeta(page.live, page.membership, marks[pkg], catalog[pkg])) {
                    BetaResult.JOINED -> ScanResult.JOINED
                    BetaResult.OPEN -> ScanResult.OPEN
                    BetaResult.FULL -> ScanResult.FULL
                    BetaResult.NONE -> ScanResult.NONE
                    BetaResult.CLOSED -> ScanResult.CLOSED
                    BetaResult.BETA -> ScanResult.BETA
                }
            }
        }
    }
    val counts = results.filterNotNull().groupingBy { it }.eachCount()
    val visible = ScanResult.entries.filter {
        it in counts || it == ScanResult.JOINED || it == ScanResult.OPEN ||
            it == ScanResult.FULL || it == ScanResult.NONE
    }
    return ScanView(this, results, visible.associateWith { counts[it] ?: 0 })
}
