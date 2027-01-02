package org.jarsi.betascout.ui.account

import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.async
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class CleanupReadyTest {
    @Test fun signInCanArriveBeforeTheDialogKey() = runTest {
        val model = MutableStateFlow(AccountUiState(sessionGeneration = 1))
        val ready = async(start = CoroutineStart.UNDISPATCHED) {
            model.first { it.cleanupReady(2, true) }
        }
        model.value = AccountUiState(signedIn = true, sessionGeneration = 1)
        kotlinx.coroutines.yield()
        assertFalse(ready.isCompleted)
        model.value = model.value.copy(sessionGeneration = 2)
        assertEquals(2L, ready.await().sessionGeneration)
        assertFalse(model.value.cleanupReady(2, false))
    }
}
