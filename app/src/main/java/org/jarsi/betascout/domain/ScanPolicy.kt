package org.jarsi.betascout.domain

/** A package eligible for a status scan, with its last known observation. */
data class ScanCandidate(
    val packageName: String,
    val lastStatus: LiveBetaStatus,
    val checkedAt: Long?,
)

/**
 * Decides which installed packages to scan on a given run and how long an
 * observation stays fresh. This is the throttle that keeps request volume — and
 * therefore account risk — low: a package is only re-checked once its status-based
 * TTL has elapsed, and each run is capped.
 */
object ScanPolicy {

    private const val HOUR = 3_600_000L

    fun ttlMillis(status: LiveBetaStatus): Long = when (status) {
        LiveBetaStatus.OPEN, LiveBetaStatus.FULL -> 24 * HOUR
        LiveBetaStatus.CLOSED -> 72 * HOUR
        LiveBetaStatus.NO_PROGRAM -> 168 * HOUR
        // Inconclusive: retry sooner than a settled status, but not every run.
        LiveBetaStatus.UNKNOWN -> 12 * HOUR
    }

    fun isDue(status: LiveBetaStatus, checkedAt: Long?, now: Long): Boolean {
        if (checkedAt == null) return true
        return now - checkedAt >= ttlMillis(status)
    }

    /**
     * Full runs keep list order. Incremental runs put never-checked packages
     * first, then the stalest observations, preserving list order for ties.
     */
    fun selectDue(
        candidates: List<ScanCandidate>,
        now: Long,
        cap: Int,
        ignoreTtl: Boolean = false,
    ): List<ScanCandidate> =
        if (ignoreTtl) candidates.take(cap) else candidates
            .filter { isDue(it.lastStatus, it.checkedAt, now) }
            .sortedWith(compareBy(nullsFirst()) { it.checkedAt })
            .take(cap)
}
