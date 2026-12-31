package org.jarsi.betascout.ui.account

import java.io.IOException
import java.util.concurrent.ExecutionException
import org.jarsi.betascout.data.settings.ReloginNoticeState
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.domain.DataError
import org.jarsi.betascout.localFailureText
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test

class SignOutFailureTest {
    private val failure = AccountUiState(signOutFailed = true)
    private val expired = ReloginNoticeState(SessionStanding.EXPIRED, true, 1)

    @Test fun loginDismissesFailure() {
        assertFalse(failure.startingLogin().signOutFailed)
    }

    @Test fun onlyConfirmedChangesDismissFailure() {
        assertTrue(failure.sessionChanged(null, expired).signOutFailed)
        assertTrue(failure.sessionChanged(expired, expired.copy(owed = false)).signOutFailed)
        assertFalse(failure.sessionChanged(expired, expired.copy(generation = 2)).signOutFailed)
        assertFalse(failure.sessionChanged(expired, expired.copy(standing = SessionStanding.SIGNED_IN)).signOutFailed)
    }

    @Test fun diagnosticsExcludeUntrustedContent() {
        val safe = localFailureText(IOException("No space left on device"))
        assertTrue(safe == "IOException: No space left on device")
        val unsafe = "test@example.test SID=secret token=value <html>"
        assertTrue(localFailureText(IOException(unsafe)) == "IOException")
    }

    @Test fun diagnosticsKeepOnlyTheKnownFragmentInsideALongerMessage() {
        val error = IOException("/data/test@example.test: open failed: ENOSPC (No space left on device) SID=secret")
        assertTrue(localFailureText(error) == "IOException: No space left on device")
    }

    @Test fun packageAndHistoryFailuresKeepOnlyTheSafeCause() {
        val scan = DataError.Scan(IOException("open /private/path: permission denied (SID=secret)"))
        assertEquals("IOException: Permission denied", localFailureText(scan))
        assertEquals("IOException: Permission denied", localFailureText(ExecutionException(scan)))
        assertEquals("IOException", localFailureText(ExecutionException(IOException("user@example.test"))))
        val disk = IOException("/private/path: disk I/O error", IllegalStateException("SID=secret"))
        assertEquals("IllegalStateException: disk I/O error", localFailureText(DataError.Local(disk)))
    }

    @Test fun aCycleInTheCauseChainTerminates() {
        val first = IOException("SID=secret")
        first.initCause(IllegalStateException("database is locked", first))
        assertEquals("IllegalStateException: database is locked", localFailureText(first))
    }
}
