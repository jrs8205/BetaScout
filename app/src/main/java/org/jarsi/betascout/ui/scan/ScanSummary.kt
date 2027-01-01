package org.jarsi.betascout.ui.scan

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
