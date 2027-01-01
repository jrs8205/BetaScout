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

    @Test fun readyRowsSurviveTypingAndResume() = runTest {
        val catalog = CatalogIndex(CatalogServer(), null,
            mapOf("org.abc" to BetaProgramInfo("org.abc", "Abc")), emptyMap())
        val s = SearchSession(backgroundScope, FakeAppRepository(), flowOf(catalog), "own",
            StandardTestDispatcher(testScheduler))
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
            assertEquals("Abc", frame.matches.sheet("org.abc")?.name)
        }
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
        repo.rows = listOf(app.copy(app = app.app.copy(packageName = "org.y")))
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
