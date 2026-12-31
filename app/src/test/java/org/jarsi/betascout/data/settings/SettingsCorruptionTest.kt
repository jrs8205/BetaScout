package org.jarsi.betascout.data.settings

import androidx.datastore.core.CorruptionException
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.edit
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.test.runTest
import org.jarsi.betascout.ui.scan.FailedRequest
import org.jarsi.betascout.ui.scan.unrecordedFailure
import org.jarsi.betascout.work.BetaScanWorker
import org.jarsi.betascout.work.requestIsFor
import org.junit.Assert.*
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder

class SettingsCorruptionTest {
    @get:Rule val folder = TemporaryFolder()

    @Test
    fun corruptionDoesNotEnterTheOrdinaryReadRetryLoop() = runTest {
        var attempts = 0
        flow<Preferences> {
            attempts++
            if (attempts <= 2) throw CorruptionException("bad data")
        }.outlivingReadFailures(pause = {}).collect()
        assertEquals(1, attempts)
    }

    @Test
    fun resetThenLoginRejectsEveryPreviousGeneration() = runTest {
        val owners = mutableSetOf<Long>()
        repeat(3) { cycle ->
            val store = FlakyStore()
            if (cycle > 0) {
                val handler = settingsRecovery { folder.root }
                val reset = handler.handleCorruption(CorruptionException("bad data"))
                store.updateData { reset }
            }
            val settings = SettingsRepository(store, SessionCookieCipher())
            assertEquals(SessionStanding.SIGNED_OUT, settings.readSessionStanding())
            assertFalse(settings.readShareDiscoveries())
            assertFalse(settings.onboardingDone.first())
            assertFalse(SessionPrefs.generationOf(store.data.first()) in owners)
            repeat(2) {
                store.edit { SessionPrefs.signIn(it, "user@example.test", "SID=plain") }
                val current = checkNotNull(settings.playSession.first())
                for (old in owners) {
                    val failed = FailedRequest(old, BetaScanWorker.OUTCOME_UNRECORDED, "old", 17)
                    assertNull(unrecordedFailure(listOf(failed), current, null))
                    assertFalse(requestIsFor(old, current.generation))
                }
                assertTrue(owners.add(current.generation))
            }
        }
    }

    @Test
    fun residualCorruptionAnswersOneShotSessionReadsWithoutRetrying() = runTest {
        var reads = 0
        val corrupt = object : androidx.datastore.core.DataStore<Preferences> by FlakyStore() {
            override val data = flow<Preferences> {
                reads++
                throw CorruptionException("bad data")
            }
        }
        val settings = SettingsRepository(corrupt, SessionCookieCipher())
        assertNull(settings.playSession.first())
        assertEquals(1, reads)
    }
}
