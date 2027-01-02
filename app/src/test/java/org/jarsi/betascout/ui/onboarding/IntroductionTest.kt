package org.jarsi.betascout.ui.onboarding

import androidx.compose.ui.geometry.Offset
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.*
import org.jarsi.betascout.data.settings.*
import org.jarsi.betascout.ui.scan.reportPeriodicSlot
import org.jarsi.betascout.work.skipScanDuringIntroduction
import org.junit.Assert.*
import org.junit.Test

@OptIn(ExperimentalCoroutinesApi::class)
class IntroductionTest {
    private val store = FlakyStore()
    private val settings = SettingsRepository(store, SessionCookieCipher())
    private var saves = 0
    private val scans = mutableListOf<Long>()

    private fun TestScope.intro() = Introduction(settings, backgroundScope) { email, cookie, guarded ->
        assertTrue(guarded)
        saves++
        store.edit { SessionPrefs.signIn(it, email, cookie) }
        settings.reloginNoticeStates.first().generation
    }.also { runCurrent() }

    @Test fun onlyNearbyCrossPageTouchIsADoubleTap() {
        val taps = StepTaps(8f, 300)
        val button = Offset(160f, 450f)
        assertFalse(taps.repeated(2, 1, button))
        taps.finished(2, 10, button)
        assertTrue(taps.repeated(3, 110, button + Offset(2f, 3f)))
        assertTrue(taps.repeated(3, 110, button + Offset(12f, 0f)))
        assertFalse(taps.repeated(2, 110, button))
        assertFalse(taps.repeated(3, 110, button + Offset(0f, 60f)))
        assertFalse(taps.repeated(3, 311, button))
    }

    @Test fun eachBlockedReleaseExtendsTheGuardAcrossPages() {
        val taps = StepTaps(8f, 300)
        val button = Offset(160f, 450f)
        taps.finished(2, 10, button)
        for (down in listOf(170L, 340L, 510L)) {
            val blocked = taps.repeated(3, down, button)
            assertTrue("Unexpected Skip at $down", blocked)
            taps.finished(3, down + 10, button, blocked)
            assertFalse(taps.repeated(3, down + 20, button + Offset(0f, 60f)))
        }
        assertTrue(taps.repeated(3, 820, button))
        assertFalse(taps.repeated(3, 821, button))
    }

    @Test fun permissionOnlyAdvancesAndOnlyOnce() = runTest {
        for (grant in listOf(false, true)) {
            val flow = intro()
            var asked = 0
            var checks = 0
            flow.welcome()
            repeat(2) { flow.notifications(true) { asked++ } }
            assertEquals(1, asked)
            repeat(2) { flow.permissionResult(grant) { checks++ } }
            assertEquals(if (grant) 1 else 0, checks)
            assertEquals(3, flow.state.value.step)
            assertFalse(settings.onboardingDone.first())
            flow.back()
            assertEquals(2, flow.state.value.step)
            flow.back()
            assertEquals(1, flow.state.value.step)
            flow.welcome()
            flow.notifications(false) { fail() }
            assertEquals(3, flow.state.value.step)
        }
    }

    @Test fun cancelFailureAndSkipNeverRequestWork() = runTest {
        val flow = intro()
        flow.finish()
        flow.welcome()
        flow.later()
        flow.signInOrContinue()
        flow.cancelLogin()
        flow.captured("late", "unused")
        assertFalse(flow.state.value.loginFailed)
        assertEquals(0, saves)
        store.failingWrites = true
        flow.signInOrContinue()
        flow.captured("a", "fixture")
        runCurrent()
        assertTrue(flow.state.value.loginFailed)
        assertEquals(3, flow.state.value.step)
        flow.finish(scans::add)
        flow.finish()
        runCurrent()
        assertTrue(flow.state.value.writeFailed)
        assertFalse(settings.onboardingDone.first())
        store.failingWrites = false
        flow.finish()
        runCurrent()
        assertTrue(settings.onboardingDone.first())
        assertTrue(scans.isEmpty())
        assertEquals(SessionStanding.SIGNED_OUT, settings.readSessionStanding())
    }

    private fun TestScope.signedIn(): Introduction {
        val flow = intro()
        flow.welcome()
        flow.later()
        flow.signInOrContinue()
        repeat(2) { flow.captured("a", "fixture") }
        runCurrent()
        assertEquals(4, flow.state.value.step)
        assertEquals(1, saves)
        return flow
    }

    @Test fun backAndContinueUseSavedSessionAndSkipStaysSignedIn() = runTest {
        val flow = signedIn()
        flow.back()
        assertEquals(3, flow.state.value.step)
        flow.signInOrContinue()
        assertEquals(4, flow.state.value.step)
        assertFalse(settings.onboardingDone.first())
        flow.finish()
        runCurrent()
        assertEquals(1, saves)
        assertTrue(settings.onboardingDone.first())
        assertEquals(SessionStanding.SIGNED_IN, settings.readSessionStanding())
    }

    @Test fun writeMustWinBeforeExactlyOneRequestAcrossHosts() = runTest {
        val first = signedIn()
        val second = intro()
        second.welcome()
        second.later()
        second.signInOrContinue()
        assertEquals(4, second.state.value.step)
        store.failingWrites = true
        first.finish(scans::add)
        runCurrent()
        assertTrue(scans.isEmpty())
        assertEquals(4, first.state.value.step)
        store.failingWrites = false
        repeat(2) { first.finish(scans::add) }
        second.finish(scans::add)
        runCurrent()
        assertEquals(listOf(1L), scans)
        assertTrue(settings.onboardingDone.first())
        assertFalse(settings.finishIntroduction(1))
    }

    @Test fun changedSessionCannotInheritFirstScan() = runTest {
        val flow = signedIn()
        store.edit { SessionPrefs.signIn(it, "b", "second") }
        flow.finish(scans::add)
        runCurrent()
        assertTrue(scans.isEmpty())
        assertFalse(settings.onboardingDone.first())
        assertEquals(3, flow.state.value.step)
    }

    @Test fun completedWelcomeSurvivesReadFailure() = runTest {
        settings.finishIntroduction(null)
        store.failingReads = 1
        assertTrue(settings.onboardingDone.first())
    }

    @Test fun workerSkipsOnlyPeriodicWorkDuringIntroduction() = runTest {
        for (manual in listOf(false, true)) {
            assertEquals(!manual, settings.skipScanDuringIntroduction(manual))
        }
        store.failingReads = 1
        assertFalse(settings.skipScanDuringIntroduction(manual = false))
        settings.finishIntroduction(null)
        for (manual in listOf(false, true)) assertFalse(settings.skipScanDuringIntroduction(manual))
    }

    @Test fun periodicSlotSkipsOnlyKnownIncompleteIntroduction() = runTest {
        var starts = 0
        suspend fun slot(pending: Boolean, unreadable: Boolean = false) {
            // The worker and the work observer read independently.
            if (unreadable) store.failingReads = 1
            assertEquals(pending, settings.introductionPending())
            if (unreadable) store.failingReads = 1
            val running = settings.reportPeriodicSlot(true, false) { starts++ }
            assertEquals(!pending, running)
            assertFalse(settings.reportPeriodicSlot(false, running) { fail("ending a slot") })
        }
        slot(pending = true)
        store.edit { it[onboardingDoneKey] = false }
        slot(pending = true)
        assertEquals(0, starts)
        slot(pending = false, unreadable = true)
        assertEquals(1, starts)
        settings.finishIntroduction(null)
        slot(pending = false)
        assertTrue(settings.reportPeriodicSlot(true, true) { fail("repeated running report") })
        assertEquals(2, starts)
    }
}
