package org.jarsi.betascout.ui.account

import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class LoginOriginTest {
    @Test fun onlySettingsAsksForIncrementalWorkAfterACommit() = runTest {
        val requests = mutableListOf<Long>()
        for (origin in LoginOrigin.entries) {
            requests.clear()
            suspend fun capture(fail: Boolean) = origin.saveCaptured("account", "cookie", { email, cookie, guard ->
                assertEquals("account", email)
                assertEquals("cookie", cookie)
                assertEquals(origin == LoginOrigin.INTRODUCTION, guard)
                assertTrue(requests.isEmpty())
                if (fail) error("save")
                41L
            }, requests::add)
            assertTrue(runCatching { capture(true) }.isFailure)
            assertTrue(requests.isEmpty())
            assertEquals(41L, capture(false))
            assertEquals(if (origin == LoginOrigin.SETTINGS) listOf(41L) else emptyList(), requests)
        }
    }
}
