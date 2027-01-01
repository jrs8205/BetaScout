package org.jarsi.betascout.domain

enum class BetaResult { JOINED, OPEN, FULL, CLOSED, NONE, BETA }

fun classifyBeta(
    live: LiveBetaStatus?,
    membership: ObservedMembership?,
    mark: UserBetaState?,
    catalog: KnownBetaStatus?,
): BetaResult {
    if (membership == ObservedMembership.JOINED || mark == UserBetaState.JOINED) return BetaResult.JOINED
    if (!knownProgram(live, catalog)) return BetaResult.NONE
    if (membership != ObservedMembership.NOT_JOINED && mark == UserBetaState.NO_PROGRAM) return BetaResult.NONE
    return when (live) {
        LiveBetaStatus.OPEN -> BetaResult.OPEN
        LiveBetaStatus.FULL -> BetaResult.FULL
        LiveBetaStatus.CLOSED -> BetaResult.CLOSED
        else -> BetaResult.BETA
    }
}

fun knownProgram(live: LiveBetaStatus?, catalog: KnownBetaStatus?): Boolean = when (live) {
    LiveBetaStatus.OPEN, LiveBetaStatus.FULL, LiveBetaStatus.CLOSED -> true
    LiveBetaStatus.NO_PROGRAM -> false
    LiveBetaStatus.UNKNOWN, null -> catalog != null && catalog != KnownBetaStatus.NO_PROGRAM
}
