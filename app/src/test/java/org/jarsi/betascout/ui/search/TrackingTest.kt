package org.jarsi.betascout.ui.search

import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.jarsi.betascout.data.settings.SessionRead
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.applist.FakeAppRepository
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class TrackingTest {
    @Test fun onlyPasteOpensBeforeKeyboard() {
        val url = "https://play.google.com/apps/testing/org.app"
        assertTrue(wholeLinkEdit("", url))
        assertTrue(wholeLinkEdit("ordinary search query", url))
        for (index in url.indices) assertFalse(wholeLinkEdit(url.take(index), url.take(index + 1)))
    }

    @Test fun acceptedAddAndCheckOutliveConfirmation() = runTest {
        val gate = CompletableDeferred<Unit>()
        var saved = false
        var checked = false
        val owner = PlaySession("a", "fixture", 8)
        val repo = object : AppRepository by FakeAppRepository() {
            override suspend fun track(pkg: String, hint: String?): AddResult {
                gate.await()
                saved = true
                return AddResult.ADDED
            }
            override suspend fun refreshSingleBetaStatus(session: PlaySession, packageName: String): Result<Unit> {
                checked = true
                return Result.success(Unit)
            }
        }
        val screen = CoroutineScope(StandardTestDispatcher(testScheduler) + SupervisorJob())
        val model = Tracking(screen, repo, flowOf(null), { SessionRead.Present(owner) }, {}, flowOf(owner))
        model.select(SearchRow("org.demo", "Name"))
        runCurrent()
        model.confirm()
        screen.cancel()
        gate.complete(Unit)
        runCurrent()
        assertTrue(saved && checked)
    }

    @Test fun storedCatalogIsEnoughOnColdStart() = runTest {
        val repo = object : AppRepository by FakeAppRepository() {
            override suspend fun inspect(pkg: String) = BetaProgramInfo(pkg, "Stored name")
        }
        val model = Tracking(backgroundScope, repo, flowOf(null), { SessionRead.None }, {}, flowOf(null))
        model.select(SearchRow("org.demo", "org.demo"))
        runCurrent()
        assertEquals("Stored name", model.selection.value?.row?.name)
        assertEquals(org.jarsi.betascout.ui.applist.StatusBadge.BETA, model.selection.value?.row?.badge)
    }

    @Test fun expiryKeepsExplanationVisible() = runTest {
        val owner = PlaySession("a", "fixture", 1)
        val sessions = MutableStateFlow<PlaySession?>(owner)
        val repo = object : AppRepository by FakeAppRepository() {
            override suspend fun track(pkg: String, hint: String?) = AddResult.ADDED
            override suspend fun refreshSingleBetaStatus(session: PlaySession, packageName: String) =
                Result.failure<Unit>(DataError.NeedsLogin())
        }
        val model = Tracking(backgroundScope, repo, flowOf(null), { SessionRead.Present(owner) },
            { sessions.value = null }, sessions)
        model.select(SearchRow("org.demo", "Name"))
        runCurrent()
        model.confirm()
        runCurrent()
        assertEquals(org.jarsi.betascout.R.string.account_relogin, model.selection.value?.message)
    }

    @Test fun onlyConfirmedNewSignedInAddChecksOnce() = runTest {
        val session = PlaySession("a", "fixture", 8)
        for (result in AddResult.entries) for (signedIn in listOf(true, false)) {
            var checks = 0
            var adds = 0
            val base = FakeAppRepository()
            val repo = object : AppRepository by base {
                override suspend fun track(pkg: String, hint: String?): AddResult {
                    adds++
                    delay(1)
                    return result
                }
                override suspend fun refreshSingleBetaStatus(session: PlaySession, packageName: String): Result<Unit> {
                    assertEquals(8L, session.generation)
                    assertEquals("org.demo", packageName)
                    checks++
                    return Result.success(Unit)
                }
            }
            val model = Tracking(backgroundScope, repo, flowOf(null),
                { if (signedIn) SessionRead.Present(session) else SessionRead.None }, {},
                flowOf(session.takeIf { signedIn }))
            model.select(SearchRow("org.demo", "Name"))
            runCurrent()
            assertEquals(0, base.ensureSeededCalls)
            assertEquals(0, adds)
            assertEquals(0, checks)
            model.confirm()
            model.confirm()
            advanceTimeBy(10)
            assertEquals(1, adds)
            assertEquals(if (result == AddResult.ADDED && signedIn) 1 else 0, checks)
            assertFalse(model.selection.value!!.busy)
            model.dismiss()
            assertNull(model.selection.value)
        }
    }
}
