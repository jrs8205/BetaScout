package org.jarsi.betascout.ui.scan

import java.util.UUID
import org.jarsi.betascout.domain.ScanEnd
import org.jarsi.betascout.domain.ScanFrame
import org.jarsi.betascout.domain.project
import org.junit.Assert.assertEquals
import org.junit.Test

class ScanProgressActionsTest {
    private val queued = ScanUiState(signedIn = true, sessionGeneration = 3, queued = UUID.randomUUID())
    private val manual = LiveScan("shown", 3, true, ScanFrame().project())
    private val admitted = queued.copy(queued = null, attempt = manual)
    private val neither = ProgressActions(null, false)

    @Test fun requestedShowsBothOnlyAfterAdmission() {
        assertEquals(ProgressActions("shown", true), admitted.progressActions())
        assertEquals(ProgressActions(null, true), queued.progressActions())
        assertEquals(neither, queued.copy(queued = null).progressActions())
    }

    @Test fun periodicTakesPrecedenceOverWaitingRequest() {
        val periodic = manual.copy(manual = false)
        assertEquals(ProgressActions("shown", false), queued.copy(attempt = periodic).progressActions())
        assertEquals(ProgressActions("shown", false), admitted.copy(attempt = periodic).progressActions())
    }

    @Test fun cancellationAndFinishingLeaveOnlyLiveNavigation() {
        for (frame in listOf(ScanFrame(cancelling = true), ScanFrame(finishing = true), ScanFrame(stop = ScanEnd.BLOCKED))) {
            val state = admitted.copy(attempt = manual.copy(view = frame.project()))
            assertEquals(ProgressActions("shown", false), state.progressActions())
        }
        assertEquals(neither, queued.copy(cancelling = true).progressActions())
        assertEquals(neither, admitted.copy(attempt = manual.copy(view = ScanFrame(end = ScanEnd.COMPLETE).project())).progressActions())
    }

    @Test fun staleOrSignedOutAttemptsHaveNoControls() {
        assertEquals(neither, admitted.copy(sessionGeneration = 4).progressActions())
        assertEquals(neither, admitted.copy(signedIn = false).progressActions())
        assertEquals(neither, queued.copy(signedIn = false).progressActions())
        assertEquals(neither, admitted.copy(needsLogin = true).progressActions())
    }
}
