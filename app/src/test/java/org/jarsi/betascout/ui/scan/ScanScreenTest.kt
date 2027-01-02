package org.jarsi.betascout.ui.scan

import androidx.compose.ui.unit.dp
import java.util.UUID
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.project
import org.jarsi.betascout.domain.ScanEnd
import org.jarsi.betascout.work.ScanAttempt
import org.junit.Assert.*
import org.junit.Test

class ScanScreenTest {
    private val id = UUID.randomUUID()
    private val run = ScanAttempt(id, 3, manual = true, full = true)

    @Test fun firstFullScanWaitsForOwnerAndAdmissionEvenWhenAlreadyFinished() {
        val auto = AutoOpen(null)
        val requests = mutableListOf<androidx.work.OneTimeWorkRequest>()
        repeat(2) { auto.requestFull(42, requests::add) }
        val request = requests.single()
        assertTrue(request.workSpec.input.getBoolean(org.jarsi.betascout.work.BetaScanWorker.KEY_FORCE, false))
        assertEquals(42L, org.jarsi.betascout.work.BetaScanWorker.sessionOfTags(request.tags))
        val attempt = ScanAttempt(request.id, 42, true, true)
        assertNull(auto.take(null, 42, true))
        attempt.finish(ScanEnd.COMPLETE)
        assertNull(auto.take(attempt, null, true))
        assertEquals(attempt.token, auto.take(attempt, 42, true))
        assertNull(auto.take(attempt, 42, true))
    }

    @Test fun onlyNearbyStepsAfterPositioningAnimate() {
        assertFalse(animateFollow(false, 50, 500))
        assertTrue(animateFollow(true, 50, 500))
        assertTrue(animateFollow(true, 77, 500))
        assertFalse(animateFollow(true, 501, 500))
        assertFalse(animateFollow(true, -501, 500))
        assertFalse(animateFollow(true, 0, 500))
    }

    @Test
    fun `only short windows put counts beside the fraction`() {
        assertTrue(compactScanHeader(320.dp))
        assertTrue(compactScanHeader(379.dp))
        assertFalse(compactScanHeader(720.dp))
        assertFalse(compactScanHeader(380.dp))
    }

    @Test
    fun `follow only moves for a live row and user return resumes it`() {
        assertEquals(listOf(0, 0, 0), (0..2).map { followTarget(it, true, 6) })
        assertEquals(0, followTarget(5, true, 6))
        assertEquals(1, followTarget(6, true, 6))
        assertEquals(3, followTarget(8, true, 6))
        assertEquals(990, followTarget(999, true, 10))
        assertEquals(42, followTarget(42, true, 1))
        assertEquals(7, followTarget(8, true, 2))
        assertEquals(0, followTarget(0, true, 1))
        assertNull(followTarget(null, true, 5))
        assertNull(followTarget(8, false, 5))
        assertFalse(followAfterScroll(true, true, false))
        assertFalse(followAfterScroll(false, false, true))
        assertTrue(followAfterScroll(false, true, true))
    }

    @Test
    fun `admission consumes only a matching full request once and refusal opens nothing`() {
        val pending = AutoOpen(id.toString())
        assertNull(pending.take(null, 3, true))
        assertNull(pending.take(run, 4, true))
        assertNull(pending.take(ScanAttempt(id, 3, true, false), 3, true))
        assertNull(pending.take(ScanAttempt(UUID.randomUUID(), 3, true, true), 3, true))
        assertNull(pending.take(run, 3, false))
        assertEquals(run.token, pending.take(run, 3, true))
        assertNull(pending.take(run, 3, true))
        run.finish(ScanEnd.COMPLETE)
        assertEquals(run.token, AutoOpen(id.toString()).take(run, 3, true))
        assertNull(AutoOpen(id.toString()).take(ScanAttempt(id, 3, true, true, false).apply {
            finish(ScanEnd.COMPLETE)
        }, 3, true))
    }

    @Test
    fun `an ignored second press cannot replace the admission being awaited`() {
        val pending = AutoOpen(id.toString())
        assertFalse(pending.reserve(UUID.randomUUID().toString()))
        assertEquals(run.token, pending.take(run, 3, true))
        assertTrue(pending.reserve(id.toString()))
        pending.retire(id.toString())
        assertNull(pending.take(run, 3, true))
    }

    @Test
    fun `a restored live request can bind only to its own manual retry`() {
        assertTrue(canReattach(id.toString(), 3, run))
        assertFalse(canReattach(null, 3, run))
        assertFalse(canReattach(id.toString(), 4, run))
        assertFalse(canReattach(id.toString(), 3, ScanAttempt(id, 3, false, false)))
        assertFalse(canReattach(UUID.randomUUID().toString(), 3, run))
        run.finish(ScanEnd.COMPLETE)
        assertFalse(canReattach(id.toString(), 3, run))
    }

    @Test
    fun `a queued manual request cannot mask periodic progress or expose a foreign attempt`() {
        val live = LiveScan(run.token, 3, false, org.jarsi.betascout.domain.ScanFrame().project())
        val state = ScanUiState(signedIn = true, sessionGeneration = 3, queued = id, attempt = live)
        assertSame(live, state.progress)
        assertTrue(state.showStrip)
        assertFalse(state.canStartQuickScan())
        assertFalse(state.canRequestScan())
        assertNull(state.copy(sessionGeneration = 4).progress)
        assertFalse(state.copy(signedIn = false).showStrip)
    }

    @Test
    fun `estimates and screen endings use distinct text`() {
        assertEquals(listOf(40L), etaParts(40))
        assertEquals(listOf(1L, 0L), etaParts(60))
        assertEquals(listOf(1L, 12L), etaParts(72))
        assertEquals(R.string.account_relogin, ScanEnd.EXPIRED.message(false))
        assertEquals(R.string.account_scan_blocked, ScanEnd.BLOCKED.message(true))
        assertEquals(R.string.scan_unrecorded, ScanEnd.UNRECORDED.message(false))
        assertEquals(ScanEnd.entries.size, ScanEnd.entries.map { it.message(false) }.distinct().size)
    }
}
