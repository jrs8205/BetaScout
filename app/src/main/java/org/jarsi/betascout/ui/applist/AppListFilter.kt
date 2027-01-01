package org.jarsi.betascout.ui.applist

import org.jarsi.betascout.R
import org.jarsi.betascout.domain.CheckFeedback
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.domain.BetaResult
import org.jarsi.betascout.domain.classifyBeta
import org.jarsi.betascout.domain.knownProgram
import org.jarsi.betascout.domain.LiveBetaStatus
import org.jarsi.betascout.domain.ObservedMembership
import org.jarsi.betascout.domain.UserBetaState

data class AppFilters(
    val onlyBeta: Boolean = false,
    val onlyWatched: Boolean = false,
    val onlySystem: Boolean = false,
)

fun filterApps(rows: List<AppBetaOverview>, filters: AppFilters): List<AppBetaOverview> {
    return rows.asSequence()
        // Framework packages (no launcher, never store-updated) are never shown —
        // they are not apps to the user and have no Play page.
        .filter { it.eligible }
        .filter { !filters.onlySystem || it.installation?.isSystem == true }
        .filter { !filters.onlyBeta || it.hasKnownBeta() }
        .filter { !filters.onlyWatched || it.userStatus?.watching == true }
        .toList()
}

/** A list tab: every listed app, or the apps of one membership class. */
enum class AppListTab(val membership: BetaMembership?) {
    ALL(null),
    AVAILABLE(BetaMembership.AVAILABLE),
    JOINED(BetaMembership.JOINED),
    NONE(BetaMembership.NONE),
}

/** The rows [tab] lists out of the already-filtered rows, in their order. */
fun appsForTab(filteredRows: List<AppBetaOverview>, tab: AppListTab): List<AppBetaOverview> {
    val membership = tab.membership ?: return filteredRows
    return filteredRows.filter { it.betaMembership() == membership }
}

/** Whether a filter is narrowing the list right now. */
fun AppFilters.isActive(): Boolean = onlyBeta || onlyWatched || onlySystem

/** The text an empty [tab] shows. The per-tab texts are statements about the
 *  user's apps ("you have not joined any yet"); when a filter emptied
 *  the tab they would be false, so the filters take the blame instead — and
 *  only then: an "All" tab that is empty with no filter on (the package read
 *  failed, say) gets a neutral text, not advice about filters nobody set. */
fun emptyStateRes(tab: AppListTab, filters: AppFilters): Int = when {
    filters.isActive() -> R.string.empty_list
    tab == AppListTab.AVAILABLE -> R.string.empty_not_joined
    tab == AppListTab.JOINED -> R.string.empty_joined
    tab == AppListTab.NONE -> R.string.empty_no_beta
    else -> R.string.empty_all
}

/** Per-tab totals of the already-filtered rows, shown in the tab titles. Every
 *  tab has an entry, so an empty tab reads 0 instead of being absent. */
fun tabCounts(filteredRows: List<AppBetaOverview>): Map<AppListTab, Int> {
    val byMembership = filteredRows.groupingBy { it.betaMembership() }.eachCount()
    return AppListTab.entries.associateWith { tab ->
        val membership = tab.membership
        if (membership == null) filteredRows.size else byMembership[membership] ?: 0
    }
}

/** Row badge for an app's beta state; null = nothing worth badging. */
enum class StatusBadge(val labelRes: Int) {
    OPEN(R.string.badge_open),
    FULL(R.string.badge_full),
    CLOSED(R.string.badge_closed),
    JOINED(R.string.badge_joined),
    BETA(R.string.badge_beta),
    UNCHECKED(R.string.not_checked),
}

private fun AppBetaOverview.result() = classifyBeta(
    observation?.liveStatus, observation?.observedMembership, userStatus?.state, betaProgram?.knownStatus,
)

internal val AppBetaOverview.unchecked: Boolean
    get() = installation == null && betaProgram == null && result() == BetaResult.NONE &&
        (observation == null || observation.liveStatus == LiveBetaStatus.UNKNOWN)

fun AppBetaOverview.statusLineRes(): Int = when (result()) {
    BetaResult.JOINED -> R.string.status_line_joined
    BetaResult.NONE -> if (unchecked) R.string.not_checked else R.string.status_line_no_beta
    BetaResult.OPEN -> R.string.status_line_open
    BetaResult.FULL -> R.string.status_line_full
    BetaResult.CLOSED -> R.string.status_line_closed
    BetaResult.BETA -> R.string.status_line_has_beta
}

fun AppBetaOverview.statusBadge(): StatusBadge? = when (result()) {
    BetaResult.JOINED -> StatusBadge.JOINED
    BetaResult.NONE -> if (unchecked) StatusBadge.UNCHECKED else null
    BetaResult.OPEN -> StatusBadge.OPEN
    BetaResult.FULL -> StatusBadge.FULL
    BetaResult.CLOSED -> StatusBadge.CLOSED
    BetaResult.BETA -> StatusBadge.BETA
}

/** Label for the user's own manual marking (detail screen and status chips). */
fun UserBetaState.labelRes(): Int = when (this) {
    UserBetaState.UNKNOWN -> R.string.state_unknown
    UserBetaState.JOINED -> R.string.state_joined
    UserBetaState.NOT_JOINED -> R.string.state_not_joined
    UserBetaState.FULL -> R.string.state_full
    UserBetaState.NO_PROGRAM -> R.string.state_no_program
}

/** The "Open betas" rail: joinable-right-now apps, freshest reading first. */
fun openBetas(rows: List<AppBetaOverview>): List<AppBetaOverview> = rows
    .filter { it.observation?.liveStatus == LiveBetaStatus.OPEN }
    .filter { it.betaMembership() == BetaMembership.AVAILABLE }
    .sortedByDescending { it.observation?.checkedAt ?: 0L }
    .take(OPEN_BETAS_CAP)

private const val OPEN_BETAS_CAP = 10

/** Rule for the "Beta available" badge: the program is known and not marked non-existent. */
fun AppBetaOverview.hasKnownBeta(): Boolean =
    observation?.observedMembership == ObservedMembership.JOINED ||
        userStatus?.state == UserBetaState.JOINED ||
        knownProgram(observation?.liveStatus, betaProgram?.knownStatus)

/** Which beta tab an app belongs to. */
enum class BetaMembership { JOINED, AVAILABLE, NONE }

/**
 * Classifies an app for the Joined / Available tabs from the recorded status.
 * A version-comparison guess was tried and removed: it produced both false
 * positives (stale production reference) and false negatives (beta and production
 * sharing a version code). Authoritative membership requires the user's Google
 * account, which the sign-in feature writes into this status.
 *
 * Positive membership signals (scraped JOINED, or a manual JOINED marking) win over
 * any "no program" reading so a single wrong scrape cannot hide a beta the user has
 * actually joined. FULL/CLOSED programs the user is not in stay in the Available tab
 * (that is the "not joined" tab); their live status is surfaced on the detail screen.
 */
/** Whether the detail screen should offer joining this app's testing program. */
fun AppBetaOverview.canJoinBeta(): Boolean = betaMembership() == BetaMembership.AVAILABLE

fun AppBetaOverview.betaMembership(): BetaMembership = when (result()) {
    BetaResult.JOINED -> BetaMembership.JOINED
    BetaResult.NONE -> BetaMembership.NONE
    else -> BetaMembership.AVAILABLE
}

internal val CheckFeedback.message: Int
    get() = when (this) {
        CheckFeedback.CHECKING -> R.string.detail_checking_status
        CheckFeedback.BUSY -> R.string.account_scan_in_progress
        CheckFeedback.BLOCKED -> R.string.account_scan_blocked
        CheckFeedback.FAILED -> R.string.detail_check_failed
    }
