package org.jarsi.betascout.domain

enum class BetaChange {
    OPENED, NEW_BETA, FILLED, CLOSED, FIRST, MEMBER, LEFT;

    val programme get() = this == OPENED || this == NEW_BETA || this == FILLED || this == CLOSED
}

data class BetaEvent(
    val observedAt: Long,
    val kind: BetaChange,
    val liveStatus: LiveBetaStatus,
    val membership: ObservedMembership,
)

/** Only adjacent successful readings for this package and account are comparable. */
internal fun changes(previous: BetaObservation?, current: BetaObservation, started: Boolean): List<BetaChange> {
    val now = current.liveStatus
    if (now == LiveBetaStatus.UNKNOWN || current.lastError != null) return emptyList()
    if (!started) return listOf(BetaChange.FIRST)
    if (previous == null || previous.lastError != null || previous.liveStatus == LiveBetaStatus.UNKNOWN ||
        now == LiveBetaStatus.NO_PROGRAM) return emptyList()
    val was = previous.liveStatus
    return buildList {
        if (was != now) when {
            was == LiveBetaStatus.NO_PROGRAM -> add(BetaChange.NEW_BETA)
            now == LiveBetaStatus.FULL -> add(BetaChange.FILLED)
            now == LiveBetaStatus.CLOSED -> add(BetaChange.CLOSED)
            now == LiveBetaStatus.OPEN && current.observedMembership == ObservedMembership.NOT_JOINED ->
                add(BetaChange.OPENED)
        }
        val before = previous.observedMembership
        val after = current.observedMembership
        if (before == ObservedMembership.NOT_JOINED && after == ObservedMembership.JOINED) add(BetaChange.MEMBER)
        if (before == ObservedMembership.JOINED && after == ObservedMembership.NOT_JOINED) add(BetaChange.LEFT)
    }
}
