package org.jarsi.betascout.domain

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow

enum class AddResult { ADDED, EXISTS, INSTALLED, LIMIT, FAILED }

interface AppRepository {
    fun history(owner: String, pkg: String): Flow<List<BetaEvent>> = kotlinx.coroutines.flow.flowOf(emptyList())

    suspend fun inspect(pkg: String): BetaProgramInfo? = null
    suspend fun track(pkg: String, hint: String?): AddResult = AddResult.FAILED


    /** Installed and tracked apps, beta info and the user's own marking. Each collection
     *  starts with a fresh query, including writes completed before it began. */
    fun observeApps(): Flow<List<AppBetaOverview>>

    /** One-shot snapshot of [observeApps], for workers: a Room flow's initial
     *  emission can be lost to an invalidation-tracker race, after which first()
     *  suspends forever because nothing rewrites the underlying tables. */
    suspend fun getApps(): List<AppBetaOverview>

    /** True after a batch scan passes its locked cooldown and session checks — including the tail of a
     *  cancelled run that is still unwinding its in-flight page fetch. UIs gate
     *  their scan controls on this, not on WorkManager state, which reports
     *  CANCELLED before the run has actually released the lock. */
    val scanRunning: StateFlow<Boolean>

    /** Runs [block] while holding the scan lock: waits until no scan (full or
     *  single-app) is in flight, and any scan attempted meanwhile is rejected
     *  with [DataError.ScanInProgress]. Sign-out wipes account data inside it
     *  so no run holding the old session can interleave with the cleanup. */
    suspend fun withScanLock(block: suspend () -> Unit)

    /** Loads the bundled seed database into Room (idempotent, never overwrites). */
    suspend fun ensureSeeded(): Result<Unit>

    /** Scans installed apps and replaces the cache. */
    suspend fun refreshApps(): Result<Unit>

    suspend fun setUserState(packageName: String, state: UserBetaState): Result<Unit>

    /** Deletes every scrape observation, whatever account key it was recorded
     *  under (used on sign-out so no account's beta memberships linger on the
     *  device — cookie-hash fallback keys change across re-logins, so rows can
     *  exist under keys no caller knows anymore). */
    suspend fun clearAllObservations(): Result<Unit>

    /** Scrapes the authenticated testing page for the eligible apps that are due a
     *  check, recording live status and observed membership. Returns a run summary.
     *  [onEvent] receives admission, plan and each committed result or failure.
     *  [cap] bounds the number of apps per run (for scheduled background scans);
     *  null scans everything due — the crawl delay still paces the requests.
     *  [force] ignores the freshness TTL so a user-initiated scan always re-checks
     *  every app (memberships can change outside the app). */
    suspend fun refreshBetaStatus(
        session: PlaySession,
        cap: Int? = null,
        force: Boolean = false,
        onEvent: (ScanEvent) -> Unit = {},
    ): Result<ScanSummary>

    /** Re-checks a single app's testing page immediately, ignoring the freshness TTL —
     *  used right after the user visits the app's beta page, where the membership has
     *  likely just changed. Fails with [DataError.ScanInProgress] while a full scan is
     *  running and [DataError.NeedsLogin] when the session has expired. */
    suspend fun refreshSingleBetaStatus(
        session: PlaySession,
        packageName: String,
    ): Result<Unit>

    suspend fun setWatching(
        packageName: String,
        watching: Boolean,
        reminderIntervalDays: Int? = null,
    ): Result<Unit>

    suspend fun setUserNote(packageName: String, note: String?): Result<Unit>

    suspend fun markCheckedNow(packageName: String): Result<Unit>

    /** Stamps lastRemindedAt = now for the given packages (reminder throttling). */
    suspend fun markReminded(packageNames: List<String>): Result<Unit>
}
