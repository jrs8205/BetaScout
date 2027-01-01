package org.jarsi.betascout.ui.search

import java.util.Locale
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.jarsi.betascout.data.remote.*
import org.jarsi.betascout.data.settings.*
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class PlaySearchTest {
    private val store = FlakyStore()
    private val settings = SettingsRepository(store, SessionCookieCipher())
    private val page = PlayPage(listOf(PlayHit("org.a", "App", null)))
    private val sent = mutableListOf<String>()
    private fun TestScope.controller(fetch: suspend () -> PlayPage = { page }) =
        PlaySearch(backgroundScope, settings, { words, lang -> sent += "$words/$lang"; fetch() }, { 0 })

    @Test fun offerOnlySavesAndOnlyTheKeyboardSends() = runTest {
        val search = controller()
        runCurrent()
        assertEquals(false, search.state.value.enabled)
        search.enter(Locale.US)
        search.submit("text")
        search.toggle(true)
        search.submit("text")
        runCurrent()
        assertTrue(settings.readPlaySearch())
        search.edit()
        search.leave()
        search.enter(Locale.forLanguageTag("pt-BR"))
        search.submit(" ")
        runCurrent()
        assertTrue(sent.isEmpty())
        search.submit("  Azul ")
        runCurrent()
        assertEquals(listOf("Azul/pt-BR"), sent)
        assertEquals(page, search.state.value.page)
        search.toggle(false)
        runCurrent()
        assertNull(search.state.value.page)
        assertFalse(settings.readPlaySearch())
        assertEquals("en", playLanguage(Locale.JAPAN))
    }

    @Test fun failedReadOrWriteCannotAuthorizeARequest() = runTest {
        val search = controller()
        search.enter(Locale.US)
        runCurrent()
        store.failingWrites = true
        search.toggle(true)
        runCurrent()
        assertTrue(search.state.value.failed)
        assertFalse(settings.readPlaySearch())
        store.failingWrites = false
        search.toggle(true)
        runCurrent()
        store.failingReads = 1
        search.submit("test")
        runCurrent()
        assertTrue(search.state.value.failed)
        assertTrue(sent.isEmpty())
    }

    @Test fun pauseExpiresWithoutAnotherRequest() = runTest {
        settings.setPlaySearch(true)
        val until = testScheduler.currentTime + 3_600_000L
        val search = PlaySearch(backgroundScope, settings, { _, _ -> error("no submit") },
            { (until - testScheduler.currentTime).coerceAtLeast(0L) })
        search.enter(Locale.US)
        runCurrent()
        search.edit()
        search.leave()
        search.enter(Locale.US)
        advanceTimeBy(3_599_999)
        assertEquals(Trouble.PAUSED, search.state.value.page?.trouble)
        advanceTimeBy(1)
        runCurrent()
        assertNull(search.state.value.page)
        assertFalse(search.state.value.failed)
    }

    @Test fun cancellationDiscardsEvenALateReplyAndNeverReplays() = runTest {
        settings.setPlaySearch(true)
        val delayed = CompletableDeferred<PlayPage>()
        val search = controller { withContext(NonCancellable) { delayed.await() } }
        search.enter(Locale.US)
        runCurrent()
        search.submit("same")
        search.submit("same")
        runCurrent()
        assertEquals(1, sent.size)
        search.edit()
        search.submit("other")
        runCurrent()
        search.leave()
        search.enter(Locale.GERMAN)
        runCurrent()
        assertFalse(search.state.value.loading)
        search.submit("same")
        runCurrent()
        search.toggle(false)
        delayed.complete(page)
        runCurrent()
        assertNull(search.state.value.page)
        assertEquals(listOf("same/en", "other/en", "same/de"), sent)
    }
}
