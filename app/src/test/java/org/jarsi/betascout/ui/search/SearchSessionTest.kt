package org.jarsi.betascout.ui.search

import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.test.*
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.data.betadb.*
import org.jarsi.betascout.ui.applist.FakeAppRepository
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class SearchSessionTest {
    @Test fun slashInNameFindsLocalMatches() = runTest {
        val catalog = CatalogIndex(CatalogServer(), null,
            mapOf("org.demo" to BetaProgramInfo("org.demo", "Friendly For Twitter/X")), emptyMap())
        val s = SearchSession(backgroundScope, FakeAppRepository(), flowOf(catalog), "own",
            StandardTestDispatcher(testScheduler))
        s.resume(Locale.US)
        s.edit("Twitter/X")
        runCurrent()
        assertFalse(org.jarsi.betascout.domain.localInput(s.state.value.query))
        assertEquals("org.demo", s.state.value.matches.catalog.single().pkg)
    }

    @Test fun unusedTabFocusExpiresOnEditOrPause() = runTest {
        val session = SearchSession(backgroundScope, FakeAppRepository(), flowOf(null), "own",
            StandardTestDispatcher(testScheduler))
        session.openedTab()
        session.edit("a")
        assertFalse(session.takeTabFocus())
        session.edit("")
        session.openedTab()
        session.pause()
        assertFalse(session.takeTabFocus())
    }

    @Test fun onlyOpeningAnEmptySearchTabRequestsFocus() = runTest {
        val s = SearchSession(backgroundScope, FakeAppRepository(), flowOf(null), "own",
            StandardTestDispatcher(testScheduler))
        assertFalse(s.takeTabFocus())
        s.openedTab()
        assertTrue(s.takeTabFocus())
        s.resume(Locale.US)
        s.pause()
        s.resume(Locale.US)
        assertFalse(s.takeTabFocus())
        s.openedTab()
        assertTrue(s.takeTabFocus())
        s.edit("words")
        s.openedTab()
        assertFalse(s.takeTabFocus())
        s.pause()
    }

    @Test fun noMatchesBelongsOnlyToTheRankedQuery() = runTest {
        val catalog = CatalogIndex(CatalogServer(), null,
            mapOf("org.abc" to BetaProgramInfo("org.abc", "Abc")), emptyMap())
        val s = SearchSession(backgroundScope, FakeAppRepository(), flowOf(catalog), "own",
            StandardTestDispatcher(testScheduler))
        s.resume(Locale.US)
        s.edit("")
        runCurrent()
        assertFalse(s.state.value.loading)
        val seen = mutableListOf<SearchState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { s.state.collect { seen += it } }
        for (previous in listOf("", "azzz")) {
            s.edit(previous)
            runCurrent()
            assertEquals(previous.isNotEmpty(), s.state.value.noMatches)
            seen.clear()
            s.edit("a")
            runCurrent()
            assertTrue(seen.isNotEmpty())
            assertFalse(seen.toString(), seen.any { it.noMatches })
            assertEquals("Abc", s.state.value.matches.catalog.single().name)
        }
        s.edit("")
        s.edit("a")
        assertFalse(s.state.value.noMatches)
        s.pause()
    }

    @Test fun unavailableCatalogRetainsPlaySheetWhileResuming() = runTest {
        val prefs = org.jarsi.betascout.data.settings.SettingsRepository(
            org.jarsi.betascout.data.settings.FlakyStore(), org.jarsi.betascout.data.settings.SessionCookieCipher())
        prefs.setPlaySearch(true)
        val play = PlaySearch(backgroundScope, prefs, { _, _ ->
            org.jarsi.betascout.data.remote.PlayPage(listOf(
                org.jarsi.betascout.data.remote.PlayHit("org.game", "Game", "Developer")))
        }, { 0 })
        val repo = FakeAppRepository()
        val s = SearchSession(backgroundScope, repo, flowOf(null), "own", StandardTestDispatcher(testScheduler), play)
        s.resume(Locale.US)
        runCurrent()
        s.edit("game")
        s.submit()
        runCurrent()
        val row = s.state.value.matches.play.single()
        assertTrue(s.state.value.unavailable)
        val seen = mutableListOf<SearchState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { s.state.collect { seen += it } }
        s.pause()
        repo.seedGate = CompletableDeferred()
        s.resume(Locale.US)
        runCurrent()
        assertEquals(2, repo.ensureSeededCalls)
        assertFalse(repo.seedGate!!.isCompleted)
        repo.seedGate!!.complete(Unit)
        runCurrent()
        for (frame in seen) {
            assertFalse(frame.loading)
            assertTrue(frame.unavailable)
            assertEquals(listOf(row), frame.matches.play)
            assertEquals(row, frame.matches.sheet("org.game"))
        }
        s.pause()
    }

    @Test fun readyRowsAndOfferSurviveTypingAndResume() = runTest {
        val prefs = org.jarsi.betascout.data.settings.SettingsRepository(
            org.jarsi.betascout.data.settings.FlakyStore(), org.jarsi.betascout.data.settings.SessionCookieCipher())
        val play = PlaySearch(backgroundScope, prefs, { _, _ -> error("no submission") }, { 0 })
        val catalog = CatalogIndex(CatalogServer(), null,
            mapOf("org.abc" to BetaProgramInfo("org.abc", "Abc")), emptyMap())
        val s = SearchSession(backgroundScope, FakeAppRepository(), flowOf(catalog), "own",
            StandardTestDispatcher(testScheduler), play)
        s.resume(Locale.US)
        s.edit("a")
        runCurrent()
        val seen = mutableListOf<SearchState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { s.state.collect { seen += it } }
        s.edit("ab")
        runCurrent()
        s.pause()
        runCurrent()
        s.resume(Locale.US)
        runCurrent()
        assertEquals(listOf("a", "ab"), seen.map { it.query }.distinct())
        for (frame in seen) {
            assertFalse(frame.loading)
            assertEquals(false, frame.play.enabled)
            assertEquals("Abc", frame.matches.sheet("org.abc")?.name)
        }
        s.pause()
    }

    @Test fun onlyStableWordsOrAnImmediateKeySend() = runTest {
        val prefs = org.jarsi.betascout.data.settings.SettingsRepository(
            org.jarsi.betascout.data.settings.FlakyStore(), org.jarsi.betascout.data.settings.SessionCookieCipher())
        prefs.setPlaySearch(true)
        val requests = mutableListOf<String>()
        val play = PlaySearch(backgroundScope, prefs, { words, _ ->
            requests += words
            org.jarsi.betascout.data.remote.PlayPage()
        }, { 0 })
        val session = SearchSession(backgroundScope, FakeAppRepository(), flowOf(null), "own",
            StandardTestDispatcher(testScheduler), play)
        session.resume(Locale.US)
        runCurrent()
        session.edit("te")
        session.submit()
        advanceTimeBy(2000)
        session.edit("tex")
        advanceTimeBy(999)
        session.edit("text")
        advanceTimeBy(999)
        runCurrent()
        assertTrue(requests.isEmpty())
        advanceTimeBy(1)
        runCurrent()
        assertEquals(listOf("text"), requests)
        session.submit()
        session.edit(" text ")
        advanceTimeBy(1001)
        assertEquals(listOf("text"), requests)
        session.edit("more")
        session.submit()
        runCurrent()
        assertEquals(listOf("text", "more"), requests)
        advanceTimeBy(1100)
        session.edit("cancel")
        session.pause()
        advanceTimeBy(1100)
        assertEquals(listOf("text", "more"), requests)
        session.resume(Locale.US)
        advanceTimeBy(1100)
        assertEquals(listOf("text", "more", "cancel"), requests)
        for (link in listOf("https://play.google.com/apps/testing/a.b", "https://evil.example/",
            "https://", "see play.google.com/store/apps/details?id=a.b", "\u200Bplay.google.com/apps/testing/a.b",
            "https%3A%2F%2Fplay.google.com%2Fstore")) {
            session.edit(link)
            session.submit()
            advanceTimeBy(1100)
        }
        session.edit("disabled")
        play.toggle(false)
        advanceTimeBy(1100)
        session.edit("still off")
        advanceTimeBy(1100)
        assertEquals(listOf("text", "more", "cancel"), requests)
    }

    @Test fun playHitsAreReclassifiedOnCatalogReplacementWithoutSendingAgain() = runTest {
        val prefs = org.jarsi.betascout.data.settings.SettingsRepository(
            org.jarsi.betascout.data.settings.FlakyStore(), org.jarsi.betascout.data.settings.SessionCookieCipher())
        prefs.setPlaySearch(true)
        val index = MutableStateFlow<CatalogIndex?>(null)
        val requests = mutableListOf<String>()
        val play = PlaySearch(backgroundScope, prefs, { words, _ ->
            requests += words
            org.jarsi.betascout.data.remote.PlayPage(listOf(
                org.jarsi.betascout.data.remote.PlayHit("org.game", "Game", "Developer")))
        }, { 0 })
        val repo = FakeAppRepository().apply { seedGate = CompletableDeferred() }
        var resumeGate = CompletableDeferred(Unit)
        val snapshots = flow { resumeGate.await(); emitAll(index) }
        val s = SearchSession(backgroundScope, repo, snapshots, "own",
            StandardTestDispatcher(testScheduler), play)
        s.resume(Locale.US)
        runCurrent()
        s.edit("term")
        s.submit()
        runCurrent()
        assertTrue(s.state.value.loading)
        assertTrue(s.state.value.matches.play.isEmpty())
        assertNull(s.state.value.play.page)
        assertTrue("The footer must still show the busy message", s.state.value.play.loading)
        s.submit()
        runCurrent()
        assertEquals(listOf("term"), requests)
        index.value = CatalogIndex(CatalogServer(), null,
            mapOf("org.game" to BetaProgramInfo("org.game", "Local name")), emptyMap())
        runCurrent()
        assertTrue(s.state.value.matches.play.isEmpty())
        assertEquals("Local name", s.state.value.matches.catalog.single().name)
        val seen = mutableListOf<SearchState>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { s.state.collect { seen += it } }
        s.pause()
        repo.seedGate!!.complete(Unit)
        resumeGate = CompletableDeferred()
        s.resume(Locale.US)
        runCurrent()
        resumeGate.complete(Unit)
        runCurrent()
        for (frame in seen) {
            assertFalse(frame.loading)
            assertTrue(frame.matches.play.isEmpty())
            assertEquals("Local name", frame.matches.sheet("org.game")?.name)
        }
        index.value = null
        runCurrent()
        assertTrue(s.state.value.unavailable)
        assertEquals("Developer", s.state.value.matches.play.single().developer)
        play.toggle(false)
        runCurrent()
        assertNull(s.state.value.matches.sheet("org.game"))
        assertEquals(listOf("term"), requests)
        s.pause()
    }

    @Test fun resumeRefreshesBothOnceAndTypingOnlyReads() = runTest {
        val repo = FakeAppRepository()
        repo.seedGate = CompletableDeferred()
        val app = AppBetaOverview(InstalledAppInfo("org.x", "Test", null, 0, null, false, true, 0))
        repo.rows = listOf(app)
        val index = MutableStateFlow<CatalogIndex?>(null)
        val s = SearchSession(backgroundScope, repo, index, "own", StandardTestDispatcher(testScheduler))
        s.resume(Locale.US)
        s.edit("te")
        runCurrent()
        assertTrue(s.state.value.loading)
        assertEquals("Test", s.state.value.matches.phone.single().name)
        val catalog = CatalogIndex(CatalogServer(), null,
            mapOf("org.y" to BetaProgramInfo("org.y", "Testing")), emptyMap())
        index.value = catalog
        runCurrent()
        assertFalse(s.state.value.loading)
        assertEquals("Testing", s.state.value.matches.sheet("org.y")?.name)
        repo.rows = listOf(app.copy(app = requireNotNull(app.installation).copy(packageName = "org.y")))
        s.edit("Test")
        runCurrent()
        assertNull(s.state.value.matches.sheet("org.y"))
        assertEquals(1, repo.ensureSeededCalls)
        assertEquals(1, repo.refreshAppsCalls)
        s.pause()
        assertEquals("Test", s.state.value.query)
        assertEquals("Test", s.state.value.matches.phone.single().name)
        repo.rows = emptyList()
        repo.seedGate!!.complete(Unit)
        index.value = null
        s.resume(Locale.US)
        runCurrent()
        assertTrue(s.state.value.unavailable)
        assertEquals(2, repo.refreshAppsCalls)
        assertEquals(2, repo.ensureSeededCalls)
        s.edit("")
        assertEquals("", s.state.value.query)
        s.pause()
    }
}
