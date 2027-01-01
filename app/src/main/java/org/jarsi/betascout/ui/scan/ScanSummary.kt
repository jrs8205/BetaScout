package org.jarsi.betascout.ui.scan

import org.jarsi.betascout.R
import org.jarsi.betascout.domain.ScanProgress
import org.jarsi.betascout.domain.ScanEnd
import org.jarsi.betascout.domain.ScanResult
import org.jarsi.betascout.domain.ScanView
import org.jarsi.betascout.domain.PageResult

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
internal data class ScanSections(
    val compact: Boolean,
    val joinNow: List<Int>,
    val rows: List<Int>,
    val changes: List<Int> = emptyList(),
) {
    val allTitle get() = changes.isNotEmpty() || joinNow.isNotEmpty()
    val headers get() = if (compact) 0 else 2
    val changeStart get() = headers + 1
    val joinTitle get() = headers + if (changes.isEmpty()) 0 else changes.size + 1
    val promotedStart get() = joinTitle + 1
    val firstResult get() = joinTitle + (if (joinNow.isEmpty()) 0 else joinNow.size + 1) + (if (allTitle) 1 else 0)
}

internal fun ScanView.sections(choice: ScanChoice, compact: Boolean): ScanSections {
    val selected = summary().resolve(choice)
    val promote = !compact && frame.end != null && selected == ScanChoice.ALL
    val open = if (promote) results.indices.filter { results[it] == ScanResult.OPEN } else emptyList()
    val changed = if (selected == ScanChoice.ALL && summary() != null) {
        frame.pages.mapIndexedNotNull { i, page ->
            (page as? PageResult.Stored)?.change?.takeIf { it.programme }?.let { i to it }
        }.sortedBy { it.second.ordinal }.map { it.first }
    } else emptyList()
    return ScanSections(compact, open, rowIndices(selected), changed)
}

internal fun countColumns(available: Int, cell: Int, gap: Int) =
    ((available + gap) / (cell + gap)).coerceIn(1, 3)

// The same package can be in three sections. Keep its original plan index, never
// its position in a changing filter. Only the leading items use list indices.
internal enum class ScanGroup { HEADER, PROMOTED, ALL_TITLE, RESULTS, CHANGE_TITLE, CHANGE, JOIN_TITLE }

internal data class ScanAnchor(
    val group: ScanGroup = ScanGroup.HEADER,
    val index: Int = 0,
    val offset: Int = 0,
)

internal fun ScanSections.anchor(index: Int, offset: Int): ScanAnchor = when {
    index < headers -> ScanAnchor(ScanGroup.HEADER, index, offset)
    index >= firstResult -> ScanAnchor(ScanGroup.RESULTS, rows[index - firstResult], offset)
    index == firstResult - 1 -> ScanAnchor(ScanGroup.ALL_TITLE, 0, offset)
    index >= promotedStart -> ScanAnchor(ScanGroup.PROMOTED, joinNow[index - promotedStart], offset)
    index == joinTitle -> ScanAnchor(ScanGroup.JOIN_TITLE, 0, offset)
    index >= changeStart -> ScanAnchor(ScanGroup.CHANGE, changes[index - changeStart], offset)
    else -> ScanAnchor(ScanGroup.CHANGE_TITLE, 0, offset)
}

internal fun ScanSections.indexOf(anchor: ScanAnchor): Int {
    fun List<Int>.sameOrNext(): Int {
        val found = binarySearch(anchor.index)
        return if (found >= 0) found else (-found - 1).coerceAtMost(lastIndex)
    }
    return when (anchor.group) {
        ScanGroup.HEADER -> anchor.index
        ScanGroup.CHANGE_TITLE -> headers
        ScanGroup.CHANGE -> {
            val position = changes.indexOf(anchor.index)
            if (position >= 0) changeStart + position else firstResult + rows.sameOrNext()
        }
        ScanGroup.JOIN_TITLE -> joinTitle
        ScanGroup.ALL_TITLE -> if (allTitle) firstResult - 1 else firstResult
        ScanGroup.PROMOTED -> if (joinNow.isEmpty()) firstResult + rows.sameOrNext()
            else promotedStart + joinNow.sameOrNext()
        ScanGroup.RESULTS -> firstResult + rows.sameOrNext()
    }
}
