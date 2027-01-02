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

    @Test fun playHostNeverReachesEitherSearchTrigger() = runTest {
        settings.setPlaySearch(true)
        val search = controller()
        search.enter(Locale.US)
        runCurrent()
        for (text in listOf("url=play.google.com/…", "xPLAY.GOOGLE.COM/foo", "🎯play.google.com",
            "https%253A%252F%252Fplay.google.com%252Fapps%252Ftesting%252Fa.b")) {
            search.edit(text)
            advanceTimeBy(1001)
            search.submit(text)
            runCurrent()
            assertTrue(text, sent.isEmpty())
        }
        search.edit("Twitter/X")
        advanceTimeBy(1001)
        assertEquals(listOf("Twitter/X/en"), sent)
    }

    @Test fun returningToEditedWordsRestartsCancelledFetch() = runTest {
        verifyRestart { search -> search.edit("mapss"); search.edit("maps") }
    }

    @Test fun returnDuringFetchStartsNewDelay() = runTest {
        verifyRestart { search -> search.leave(); search.enter(Locale.US) }
    }

    private suspend fun TestScope.verifyRestart(restore: (PlaySearch) -> Unit) {
        settings.setPlaySearch(true)
        val gate = CompletableDeferred<PlayPage>()
        val search = controller { if (sent.size == 1) gate.await() else page }
        search.enter(Locale.US)
        runCurrent()
        search.submit("maps")
        runCurrent()
        restore(search)
        advanceTimeBy(999)
        assertEquals(listOf("maps/en"), sent)
        advanceTimeBy(101)
        assertEquals(listOf("maps/en", "maps/en"), sent)
        assertEquals(page, search.state.value.page)
    }

    @Test fun leaveHalfwayRestartsWholeDelayOnReturn() = runTest {
        settings.setPlaySearch(true)
        val search = controller()
        search.enter(Locale.US)
        runCurrent()
        search.edit("maps")
        advanceTimeBy(500)
        search.leave()
        advanceTimeBy(1500)
        search.enter(Locale.US)
        advanceTimeBy(999)
        assertTrue(sent.isEmpty())
        advanceTimeBy(101)
        assertEquals(listOf("maps/en"), sent)
        assertEquals(page, search.state.value.page)
    }

    @Test fun successfulPageStaysVisibleAfterTrailingSpace() = runTest {
        settings.setPlaySearch(true)
        val search = controller()
        search.enter(Locale.US)
        runCurrent()
        search.submit("maps")
        runCurrent()
        assertSame(page, search.state.value.page)
        search.edit("maps ")
        assertSame(page, search.state.value.page)
        advanceTimeBy(1100)
        assertSame(page, search.state.value.page)
        assertEquals(listOf("maps/en"), sent)
    }

    @Test fun trailingSpaceKeepsSlowRequest() = runTest {
        settings.setPlaySearch(true)
        val gate = CompletableDeferred<PlayPage>()
        val search = controller { gate.await() }
        search.enter(Locale.US)
        runCurrent()
        search.submit("maps")
        runCurrent()
        search.edit("maps ")
        advanceTimeBy(1100)
        gate.complete(page)
        runCurrent()
        assertEquals(listOf("maps/en"), sent)
        assertEquals(page, search.state.value.page)
    }

    @Test fun cancelledOtherWordsDoNotRetryTheLastError() = runTest {
        settings.setPlaySearch(true)
        val search = controller { if (sent.size == 2) awaitCancellation() else PlayPage(trouble = Trouble.OFFLINE) }
        search.enter(Locale.US)
        runCurrent()
        search.submit("maps")
        runCurrent()
        search.edit("books")
        advanceTimeBy(1100)
        search.edit("maps")
        advanceTimeBy(1100)
        assertEquals(listOf("maps/en", "books/en"), sent)
        assertEquals(Trouble.OFFLINE, search.state.value.page?.trouble)
    }

    @Test fun onlyExplicitKeyRetriesTrouble() = runTest {
        settings.setPlaySearch(true)
        val search = controller { PlayPage(trouble = Trouble.OFFLINE) }
        search.enter(Locale.US)
        runCurrent()
        search.submit("maps")
        runCurrent()
        search.edit("maps ")
        advanceTimeBy(1100)
        assertEquals(1, sent.size)
        assertEquals(Trouble.OFFLINE, search.state.value.page?.trouble)
        search.submit("maps ")
        runCurrent()
        assertEquals(2, sent.size)
    }

    @Test fun keyCancelsTimerEvenIfReadFailsBeforeFirstSend() = runTest {
        settings.setPlaySearch(true)
        val search = controller()
        search.enter(Locale.US)
        runCurrent()
        search.edit("maps")
        advanceTimeBy(300)
        store.failingReads = 1
        search.submit("maps")
        runCurrent()
        assertTrue(search.state.value.failed)
        advanceTimeBy(1100)
        assertTrue(sent.isEmpty())
    }

    @Test fun enablingDoesNotSubmitAndKeySendsImmediately() = runTest {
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

    @Test fun expiredReplyCannotReappearOnEditingBack() = runTest {
        settings.setPlaySearch(true)
        var until = 0L
        val search = PlaySearch(backgroundScope, settings, { words, _ ->
            sent += words
            if (sent.size == 1) {
                until = testScheduler.currentTime + 3_600_000
                PlayPage(trouble = Trouble.PAUSED)
            } else page
        }, { until - testScheduler.currentTime })
        search.enter(Locale.US)
        runCurrent()
        search.submit("maps")
        runCurrent()
        assertEquals(Trouble.PAUSED, search.state.value.page?.trouble)
        search.leave()
        advanceTimeBy(3_600_000)
        search.enter(Locale.US)
        search.edit("other")
        search.edit("maps")
        assertNull(search.state.value.page)
        advanceTimeBy(999)
        assertEquals(listOf("maps"), sent)
        advanceTimeBy(2)
        assertEquals(listOf("maps", "maps"), sent)
        assertSame(page, search.state.value.page)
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
