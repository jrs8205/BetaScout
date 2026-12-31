package org.jarsi.betascout.domain

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.advanceUntilIdle
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test

@OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
class SignOutUseCaseTest {

    private val calls = mutableListOf<String>()

    private fun useCase() = SignOutUseCase(
        cancelScanWork = { calls += "cancelScanWork" },
        withScanLock = { block ->
            calls += "lock:acquired"
            block()
            calls += "lock:released"
        },
        clearObservations = {
            calls += "clearObservations"
            Result.success(Unit)
        },
        clearSession = { calls += "clearSession" },
        clearWebViewCookies = { calls += "clearWebViewCookies" },
        rescheduleBackgroundScans = { calls += "reschedule" },
    )

    @Test
    fun `wipes account data inside the scan lock and reschedules only at the very end`() = runTest {
        useCase().signOut()

        assertEquals(
            listOf(
                "cancelScanWork",
                "lock:acquired",
                "clearObservations",
                "clearWebViewCookies",
                "clearSession",
                "lock:released",
                // Only on success is the session gone and an immediate run harmless.
                "reschedule",
            ),
            calls,
        )
    }

    @Test
    fun `failed observation deletion keeps the session for retry and restores scheduling`() = runTest {
        var deleteFails = true
        val signOut = SignOutUseCase(
            cancelScanWork = {},
            withScanLock = { it() },
            clearObservations = {
                if (deleteFails) Result.failure<Unit>(java.io.IOException("disk")) else Result.success(Unit)
            },
            clearSession = { calls += "session" },
            clearWebViewCookies = { calls += "cookies" },
            rescheduleBackgroundScans = { calls += "schedule" },
        )
        assertTrue(runCatching { signOut.signOut() }.exceptionOrNull() is java.io.IOException)
        assertEquals(listOf("schedule"), calls)
        deleteFails = false
        signOut.signOut()
        assertEquals(listOf("schedule", "cookies", "session", "schedule"), calls)
    }

    @Test
    fun `sign-out runs to completion even when its caller is cancelled mid-way`() = runTest {
        // The account screen's ViewModel can be cleared mid-cleanup (back
        // navigation pops the destination); the wipe must still finish, or the
        // session would be gone while the WebView cookies survive.
        val removingCookies = CompletableDeferred<Unit>()
        val useCase = SignOutUseCase(
            cancelScanWork = { calls += "cancelScanWork" },
            withScanLock = { block -> block() },
            clearObservations = {
                calls += "clearObservations"
                Result.success(Unit)
            },
            clearSession = {
                calls += "clearSession"
            },
            clearWebViewCookies = {
                removingCookies.complete(Unit)
                delay(1)
                calls += "clearWebViewCookies"
            },
            rescheduleBackgroundScans = { calls += "reschedule" },
        )

        val job = launch { useCase.signOut() }
        removingCookies.await()
        job.cancel()
        advanceUntilIdle()

        assertTrue("clearWebViewCookies" in calls)
        assertTrue("clearSession" in calls)
        assertEquals("reschedule", calls.last())
    }

    @Test
    fun `wipes observations unconditionally so orphaned account keys cannot linger`() = runTest {
        // A failed email capture keys observations by a cookie hash; a re-login
        // mints a new hash, so a per-account wipe would leave the old key's rows
        // behind forever. Sign-out therefore always clears the whole table.
        useCase().signOut()

        assertTrue("clearObservations" in calls)
        assertTrue("clearSession" in calls)
        assertTrue("clearWebViewCookies" in calls)
        assertEquals("reschedule", calls.last())
    }

    @Test
    fun onlyACompleteCleanupAllowsAnImmediatePeriodicRequest() = runTest {
        val delays = mutableListOf<Boolean>()
        for (failAt in listOf("rows", "cookies", "session", "none")) {
            val useCase = SignOutUseCase(
                cancelScanWork = {},
                withScanLock = { it() },
                clearObservations = { runCatching { check(failAt != "rows") } },
                clearSession = { check(failAt != "session") },
                clearWebViewCookies = { check(failAt != "cookies") },
                rescheduleBackgroundScans = { delays.add(it) },
            )
            assertEquals(failAt == "none", runCatching { useCase.signOut() }.isSuccess)
        }
        assertEquals(listOf(true, true, true, false), delays)
    }
}
