package org.jarsi.betascout.ui.account

import org.jarsi.betascout.finishFixture
import org.jarsi.betascout.withFixture
import android.content.Intent
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.key
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.lifecycle.viewModelScope
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import androidx.work.WorkManager
import java.io.IOException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import org.jarsi.betascout.MainActivity
import org.jarsi.betascout.R
import org.jarsi.betascout.assumeDisposableInstall
import org.jarsi.betascout.data.settings.SessionCookieCipher
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.domain.SignOutUseCase
import org.jarsi.betascout.windowNodes
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@RunWith(AndroidJUnit4::class)
class AccountCleanupTest {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext

    private fun findButton(node: AccessibilityNodeInfo, text: String): AccessibilityNodeInfo? {
        if (!node.refresh()) return null
        if (node.text?.toString() == text || node.contentDescription?.toString() == text) {
            return generateSequence(node) { it.parent }.firstOrNull { it.refresh() && it.isClickable && it.isEnabled }
        }
        for (i in 0 until node.childCount) {
            val child = node.getChild(i) ?: continue
            findButton(child, text)?.let { return it }
        }
        return null
    }

    private suspend fun awaitStep(name: String, block: suspend () -> Unit) {
        val finished = withTimeoutOrNull(15_000) {
            block()
            true
        }
        assertTrue("Timed out waiting for $name", finished == true)
    }

    private suspend fun showAccount(activity: MainActivity, model: AccountViewModel, step: String) {
        val placed = CompletableDeferred<Unit>()
        withContext(Dispatchers.Main) {
            activity.setContent {
                key(model) {
                    Box(Modifier.onGloballyPositioned { placed.complete(Unit) }) {
                        AccountScreen(onBack = null, viewModel = model)
                    }
                }
            }
        }
        // The old button has the same label until the new content is laid out.
        awaitStep(step) { placed.await() }
    }

    private suspend fun click(label: Int, step: String) {
        val text = context.getString(label)
        var button: AccessibilityNodeInfo? = null
        awaitStep("$step: actionable '$text'") {
            while (button == null) {
                val root = instrumentation.uiAutomation.rootInActiveWindow
                if (root?.packageName == context.packageName) button = findButton(root, text)
                if (button == null) delay(50)
            }
        }
        assertTrue(step, checkNotNull(button).performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }

    private suspend fun withAccountFixture(settings: SettingsRepository, block: suspend () -> Unit) {
        val previous = settings.readScanBlockedUntil()
        try {
            settings.setScanBlockedUntil(System.currentTimeMillis() + 3_600_000)
            try {
                settings.savePlaySession("fixture@example.test", "SID=fixture")
                block()
            } finally {
                settings.clearPlaySession()
            }
        } finally {
            settings.setScanBlockedUntil(previous)
        }
    }

    @Test
    fun failureBeforeOpeningTheActivityRestoresTheFixture() = runBlocking {
        assumeDisposableInstall()
        val settings = SettingsRepository(context, SessionCookieCipher())
        val previous = settings.readScanBlockedUntil()
        val known = System.currentTimeMillis() - 60_000L
        try {
            settings.setScanBlockedUntil(known)
            val failure = runCatching {
                withAccountFixture(settings) {
                    assertEquals(SessionStanding.SIGNED_IN, settings.readSessionStanding())
                    error("before activity")
                }
            }
            assertEquals("before activity", failure.exceptionOrNull()?.message)
            assertEquals(SessionStanding.SIGNED_OUT, settings.readSessionStanding())
            assertEquals(known, settings.readScanBlockedUntil())
        } finally {
            try {
                settings.clearPlaySession()
            } finally {
                settings.setScanBlockedUntil(previous)
            }
        }
    }

    @Test
    fun cleanupCanBeRetriedFromSettingsAfterExpiryAndReopening() = runBlocking {
        assumeDisposableInstall()
        val settings = SettingsRepository(context, SessionCookieCipher())
        withAccountFixture(settings) {
            val activity = instrumentation.startActivitySync(
                Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
            ) as MainActivity
            withFixture({ instrumentation.finishFixture(activity) }) {
                exerciseCleanup(settings, activity)
            }
        }
    }

    private suspend fun exerciseCleanup(settings: SettingsRepository, activity: MainActivity) {
        val signedIn = checkNotNull(settings.playSession.first())
        var failDeletion = true
        var observationsRemain = true
        var cleanups = 0
        var cookiesRemain = true
        val action = SignOutUseCase(
            cancelScanWork = {},
            withScanLock = { it() },
            clearObservations = {
                cleanups++
                if (failDeletion) Result.failure(IOException("disk")) else {
                    observationsRemain = false
                    Result.success(Unit)
                }
            },
            clearSession = settings::clearPlaySession,
            clearWebViewCookies = { cookiesRemain = false },
            rescheduleBackgroundScans = {},
        )
        fun viewModel() = AccountViewModel(settings, WorkManager.getInstance(context), action)
        var vm = viewModel()
        try {
            showAccount(activity, vm, "initial account layout")
            click(R.string.account_signout, "attempt sign-out")
            awaitStep("failed sign-out to finish") { vm.state.first { it.signOutFailed && !it.busy } }
            assertTrue(observationsRemain && cookiesRemain)
            val error = context.getString(R.string.account_signout_failed)
            awaitStep("deletion error to appear") {
                while (instrumentation.windowNodes(context.packageName).none { it.label == error }) delay(50)
            }
            assertTrue(settings.expirePlaySession(signedIn))
            awaitStep("expiry to clear the error and offer cleanup") {
                while (true) {
                    val labels = instrumentation.windowNodes(context.packageName).map { it.label }
                    if (context.getString(R.string.account_clear_local_data) in labels && error !in labels) break
                    delay(50)
                }
            }

            // Reopen with an account view model that never saw the transient failure.
            vm.viewModelScope.cancel()
            vm = viewModel()
            awaitStep("reopened account to load its generation") {
                vm.state.first { it.sessionGeneration == signedIn.generation }
            }
            showAccount(activity, vm, "reopened account layout")
            failDeletion = false
            val body = context.getString(R.string.account_clear_body, context.getString(R.string.account_full_scan_button))
            suspend fun dialog(visible: Boolean, step: String) = awaitStep(step) {
                while (true) {
                    val labels = instrumentation.windowNodes(context.packageName).map { it.label }
                    if (labels.isNotEmpty() && (body in labels) == visible) break
                    delay(50)
                }
            }
            click(R.string.account_clear_local_data, "open before cancel")
            dialog(true, "first confirmation dialog")
            assertTrue(observationsRemain && cookiesRemain && cleanups == 1)
            click(R.string.scan_notification_cancel, "cancel cleanup")
            dialog(false, "dismissal by Cancel")
            click(R.string.account_clear_local_data, "open before Back")
            dialog(true, "confirmation before Back")
            instrumentation.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            dialog(false, "dismissal by Back")
            click(R.string.account_clear_local_data, "open before changing account")
            dialog(true, "confirmation before account change")
            val second = settings.savePlaySession("other@example.test", "SID=second")
            awaitStep("second account and dialog key") { vm.state.first { it.cleanupReady(second, true) } }
            dialog(false, "dismissal on account change")
            assertTrue(observationsRemain && cookiesRemain && cleanups == 1)
            assertTrue(settings.expirePlaySession(checkNotNull(settings.playSession.first())))
            awaitStep("second account expiry") { vm.state.first { it.cleanupReady(second, false) } }
            click(R.string.account_clear_local_data, "open for the second account")
            dialog(true, "confirmation for the second account")
            click(R.string.account_clear_confirm, "confirm cleanup")
            // A collector started during sign-out can miss that write. Read afresh on each poll.
            awaitStep("cleanup to sign out the second account") {
                while (settings.readSessionStanding() != SessionStanding.SIGNED_OUT) delay(50)
            }
            assertTrue(cleanups == 2)
            assertFalse(observationsRemain)
            assertFalse(cookiesRemain)
            val signIn = context.getString(R.string.account_signin)
            val clear = context.getString(R.string.account_clear_local_data)
            awaitStep("signed-out screen after confirmation") {
                while (true) {
                    val labels = instrumentation.windowNodes(context.packageName).map { it.label }
                    if (signIn in labels && clear !in labels) break
                    delay(100)
                }
            }
        } finally {
            vm.viewModelScope.cancel()
        }
    }
}
