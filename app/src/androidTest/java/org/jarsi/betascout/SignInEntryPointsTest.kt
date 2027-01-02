package org.jarsi.betascout

import android.content.Context
import androidx.compose.runtime.*
import androidx.lifecycle.Lifecycle
import androidx.lifecycle.LifecycleOwner
import androidx.lifecycle.LifecycleRegistry
import androidx.lifecycle.compose.LocalLifecycleOwner
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.ui.BetaScoutNavHost
import org.junit.Assume.assumeTrue
import android.content.Intent
import android.os.SystemClock
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import org.jarsi.betascout.data.settings.SessionCookieCipher
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.work.NotificationGate
import org.junit.After
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

/** How long the main list may take to come up. */
private const val OPEN_TIMEOUT_MS = 15_000L

/** How long the main list is then watched. An accepted request would move to
 *  the account screen within a few frames. */
private const val WATCH_MS = 3_000L

/**
 * Who can make the sign-in page open. Opening it is not harmless: a WebView that
 * still holds valid Google cookies completes the sign-in — session saved, scan
 * started — without the user choosing anything. So only this app may ask: the
 * notification's entry point must not be reachable from other apps, and nothing
 * sent to the (necessarily exported) launcher activity may have that effect.
 */
@RunWith(AndroidJUnit4::class)
class SignInEntryPointsTest {

    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context: Context = instrumentation.targetContext

    @After
    fun reset() {
        SignInRequests.consume()
    }

    @Test
    fun theNotificationsEntryPointIsThisAppsOwnAndNotExported() {
        val intent = NotificationGate(context).signInIntent()

        val component = checkNotNull(intent.component)
        assertEquals(SignInRequestActivity::class.java.name, component.className)
        assertEquals(context.packageName, component.packageName)
        assertFalse(context.packageManager.getActivityInfo(component, 0).exported)
    }

    @Test fun leavingSettingsBeforeResumeDropsOnlyThatRequest() {
        assumeDisposableInstall()
        val fixture = CatalogSurface()
        assumeTrue(runBlocking { fixture.settings.readSessionStanding() } == SessionStanding.SIGNED_OUT)
        val requested = mutableStateOf(false)
        val resumed = mutableStateOf(false)
        try {
            fixture.show({
                // Hold the real navigation graph below RESUMED, independent
                // of animation duration and device speed.
                val owner = remember {
                    object : LifecycleOwner {
                        override val lifecycle = LifecycleRegistry(this)
                    }
                }
                DisposableEffect(owner) {
                    onDispose { owner.lifecycle.currentState = Lifecycle.State.DESTROYED }
                }
                val stage = if (resumed.value) Lifecycle.State.RESUMED else Lifecycle.State.STARTED
                SideEffect { owner.lifecycle.currentState = stage }
                CompositionLocalProvider(LocalLifecycleOwner provides owner) {
                    BetaScoutNavHost(signInRequested = requested.value,
                        onSignInRequestConsumed = { requested.value = false })
                }
            }) {
                fun selected(id: Int) = awaitValue("Tab not selected: " + context.getString(id)) {
                    instrumentation.windowNodes(context.packageName).firstOrNull {
                        it.selected && it.label == context.getString(id)
                    }
                }
                selected(R.string.tab_apps)
                requested.value = true
                selected(R.string.account_title)
                label(R.string.account_signin)
                assertTrue(requested.value)
                click(R.string.tab_apps)
                selected(R.string.tab_apps)
                awaitValue("Request still pending after leaving Settings") { Unit.takeUnless { requested.value } }
                resumed.value = true
                awaitValue("Departing Settings still visible") {
                    val nodes = instrumentation.windowNodes(context.packageName)
                    Unit.takeIf { nodes.count { it.label == context.getString(R.string.account_title) } == 1 }
                }
                click(R.string.account_title)
                selected(R.string.account_title)
                label(R.string.account_signin)
                assertFalse(instrumentation.windowNodes(context.packageName).showSignInPage())
                requested.value = true
                awaitValue("Second request did not open sign-in") {
                    Unit.takeIf { instrumentation.windowNodes(context.packageName).showSignInPage() }
                }
                assertFalse(requested.value)
            }
        } finally {
            runBlocking { fixture.settings.clearPlaySession() }
        }
    }

    @Test
    fun aSignInActionSentToTheLauncherActivityLeavesTheMainListOpen() {
        // The check is on what the user sees, and the main list is only on
        // screen once onboarding is done — which this cannot undo afterwards.
        assumeDisposableInstall()
        runBlocking { SettingsRepository(context, SessionCookieCipher()).finishIntroduction(null) }

        // Unconfined: resumed inside the very call that raises a request, so a
        // request raised and consumed straight away would still be seen.
        var requestSeen = false
        val watcher = CoroutineScope(Dispatchers.Unconfined)
        watcher.launch {
            SignInRequests.pending.first { it }
            requestSeen = true
        }
        // The action an earlier revision of the launcher activity listened to.
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java)
                .setAction("org.jarsi.betascout.action.SIGN_IN")
                .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        )
        withFixture({
            try { watcher.cancel() } finally { instrumentation.finishFixture(activity) }
        }) {
            val wordmark = context.getString(R.string.app_name)
            val apps = context.getString(R.string.tab_apps)
            val settings = context.getString(R.string.account_title)
            val catalog = context.getString(R.string.catalog_server)
            fun List<WindowNode>.showsApps() = any { it.label == wordmark } &&
                any { it.selected && it.label == apps }

            fun look(): List<WindowNode> = instrumentation.windowNodes(context.packageName).also { nodes ->
                // On every look, from the first: an accepted request can put
                // these on screen before the main list was ever seen.
                assertFalse("the sign-in page opened", nodes.showSignInPage())
                assertFalse("the account screen opened", nodes.any { it.label == catalog || (it.label == settings && it.selected) })
            }

            // First the main list has to come up…
            val openBy = SystemClock.elapsedRealtime() + OPEN_TIMEOUT_MS
            var listUp = false
            while (!listUp && SystemClock.elapsedRealtime() < openBy) {
                listUp = look().showsApps()
                if (!listUp) SystemClock.sleep(100)
            }
            assertTrue("the main list did not open", listUp)

            // …and then stay for the whole watch period, which starts only now
            // and is never cut short by the time the list took to appear.
            val watchUntil = SystemClock.elapsedRealtime() + WATCH_MS
            var looks = 0
            while (SystemClock.elapsedRealtime() < watchUntil) {
                val nodes = look()
                // An empty read is a moment the window could not be read, not a
                // screen; it is neither counted nor taken for the list.
                if (nodes.isNotEmpty()) {
                    assertTrue(
                        "the main list was replaced by another screen",
                        nodes.showsApps(),
                    )
                    looks++
                }
                SystemClock.sleep(100)
            }
            assertTrue("the main list could not be watched ($looks looks)", looks >= 10)
            assertFalse("an intent to the launcher activity raised a sign-in request", requestSeen)
        }
    }
}
