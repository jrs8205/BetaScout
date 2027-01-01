package org.jarsi.betascout.ui.scan

import org.jarsi.betascout.R
import org.jarsi.betascout.domain.ScanProgress
import org.jarsi.betascout.domain.ScanEnd
import org.jarsi.betascout.domain.ScanResult
import org.jarsi.betascout.domain.ScanView

internal enum class ScanChoice(val result: ScanResult?) {
    ALL(null), OPEN(ScanResult.OPEN), JOINED(ScanResult.JOINED), FULL(ScanResult.FULL),
    CLOSED(ScanResult.CLOSED), BETA(ScanResult.BETA), NONE(ScanResult.NONE),
    FAILED(ScanResult.FAILED), UNCHECKED(null),
}

internal data class ScanSummary(
    val end: ScanEnd,
    val checked: Int,
    val total: Int,
    val seconds: Long?,
    val counts: Map<ScanChoice, Int>,
)

internal fun ScanView.summary(): ScanSummary? {
    val end = frame.end ?: return null
    if (frame.total == 0 || end == ScanEnd.EXPIRED) return null
    val buckets = buildMap {
        for (choice in ScanChoice.entries) {
            if (choice == ScanChoice.ALL) continue
            val count = choice.result?.let { counts[it] ?: 0 } ?: (frame.total - frame.done)
            if (count > 0) put(choice, count)
        }
    }
    val start = frame.admittedMs
    val finish = frame.endedMs
    val seconds = if (start != null && finish != null) (finish - start).coerceAtLeast(0) / 1000 else null
    return ScanSummary(end, frame.done, frame.total, seconds, buckets)
}

internal fun ScanSummary?.resolve(choice: ScanChoice): ScanChoice =
    choice.takeIf { this != null && it in counts } ?: ScanChoice.ALL

internal fun ScanChoice.toggle(next: ScanChoice): ScanChoice = if (next == this) ScanChoice.ALL else next

/** A filtered index still addresses the original target and its page result. */
internal fun ScanView.rowIndices(choice: ScanChoice): List<Int> {
    val selected = summary().resolve(choice)
    return frame.targets.orEmpty().indices.filter {
        selected == ScanChoice.ALL || results.getOrNull(it) == selected.result
    }
}

internal data class ScanHeadline(
    val message: Int,
    val check: Boolean,
    val open: Int,
    val progress: ScanProgress?,
)

internal fun ScanSummary.headline(blocked: Boolean): ScanHeadline {
    val complete = end == ScanEnd.COMPLETE
    val failedAll = end == ScanEnd.FAILED && checked > 0 && counts[ScanChoice.FAILED] == checked
    return ScanHeadline(
        message = if (failedAll) R.string.account_last_scan_failed else end.message(blocked),
        check = complete,
        open = if (complete) counts[ScanChoice.OPEN] ?: 0 else 0,
        progress = if (complete || total == 0) null else ScanProgress(checked, total),
    )
}

internal data class ScanTile(val choice: ScanChoice, val count: Int) {
    val enabled get() = count > 0
}

private val grid = listOf(
    ScanChoice.OPEN, ScanChoice.JOINED, ScanChoice.FULL,
    ScanChoice.CLOSED, ScanChoice.NONE, ScanChoice.FAILED,
)

internal val ScanSummary.tiles: List<ScanTile>
    get() = buildList {
        for (choice in grid) add(ScanTile(choice, counts[choice] ?: 0))
        counts[ScanChoice.UNCHECKED]?.let { add(ScanTile(ScanChoice.UNCHECKED, it)) }
    }

/** Entries are indices into the immutable, package-unique plan for this scan token. */
internal data class ScanSections(val compact: Boolean, val joinNow: List<Int>, val rows: List<Int>)

internal fun ScanView.sections(choice: ScanChoice, compact: Boolean): ScanSections {
    val selected = summary().resolve(choice)
    val promote = !compact && frame.end != null && selected == ScanChoice.ALL
    val open = if (promote) results.indices.filter { results[it] == ScanResult.OPEN } else emptyList()
    return ScanSections(compact, open, rowIndices(selected))
}

internal fun countColumns(available: Int, cell: Int, gap: Int) =
    ((available + gap) / (cell + gap)).coerceIn(1, 3)

// The same package can be in two sections. Keep its original plan index, never
// its position in a changing filter. Only the leading items use list indices.
internal enum class ScanGroup { HEADER, PROMOTED, ALL_TITLE, RESULTS }

internal data class ScanAnchor(
    val group: ScanGroup = ScanGroup.HEADER,
    val index: Int = 0,
    val offset: Int = 0,
)

private const val FIRST_PROMOTED = 3 // headline, counts, join-now title

private val ScanSections.firstResult: Int
    get() = when {
        compact -> 0
        joinNow.isEmpty() -> 2
        else -> FIRST_PROMOTED + joinNow.size + 1
    }

internal fun ScanSections.anchor(index: Int, offset: Int): ScanAnchor = when {
    index >= firstResult -> ScanAnchor(ScanGroup.RESULTS, rows[index - firstResult], offset)
    joinNow.isNotEmpty() && index == firstResult - 1 -> ScanAnchor(ScanGroup.ALL_TITLE, 0, offset)
    index >= FIRST_PROMOTED -> ScanAnchor(ScanGroup.PROMOTED, joinNow[index - FIRST_PROMOTED], offset)
    else -> ScanAnchor(ScanGroup.HEADER, index, offset)
}

internal fun ScanSections.indexOf(anchor: ScanAnchor): Int {
    fun List<Int>.sameOrNext(): Int {
        val found = binarySearch(anchor.index)
        return if (found >= 0) found else (-found - 1).coerceAtMost(lastIndex)
    }
    return when (anchor.group) {
        ScanGroup.HEADER -> anchor.index
        ScanGroup.ALL_TITLE -> if (joinNow.isEmpty()) firstResult else firstResult - 1
        ScanGroup.PROMOTED -> if (joinNow.isEmpty()) firstResult + rows.sameOrNext()
            else FIRST_PROMOTED + joinNow.sameOrNext()
        ScanGroup.RESULTS -> firstResult + rows.sameOrNext()
    }
}
