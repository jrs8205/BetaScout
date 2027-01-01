package org.jarsi.betascout

import android.accessibilityservice.AccessibilityServiceInfo
import androidx.datastore.core.DataStore
import androidx.datastore.preferences.core.Preferences
import androidx.datastore.preferences.core.emptyPreferences
import androidx.lifecycle.viewModelScope
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.flowOf
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.data.settings.SessionCookieCipher
import org.jarsi.betascout.ui.account.AdvancedSettings
import org.jarsi.betascout.ui.account.CatalogSettingsModel
import org.jarsi.betascout.ui.account.SharingSetting
import android.content.Intent
import android.graphics.Rect
import android.view.View
import android.view.accessibility.AccessibilityWindowInfo
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalDensity
import org.jarsi.betascout.ui.theme.BetaScoutTheme
import androidx.compose.ui.platform.LocalView
import androidx.compose.ui.unit.Density
import org.jarsi.betascout.data.betadb.CatalogServer
import org.jarsi.betascout.ui.account.CatalogEditor
import org.jarsi.betascout.ui.account.SharePromptCard
import org.jarsi.betascout.ui.account.SharingCard
import org.jarsi.betascout.data.remote.DEFAULT_CATALOG
import android.os.Bundle
import android.os.SystemClock
import android.view.accessibility.AccessibilityNodeInfo
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Box
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.runBlocking
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.ui.account.AccountScreen
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test

internal class CatalogSurface {
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    val context = instrumentation.targetContext
    val settings = (context.applicationContext as BetaScoutApp).settings

    lateinit var host: MainActivity
        private set
    val decor: View get() = host.window.decorView
    fun hideKeyboard() = instrumentation.hideKeyboard(host)

    fun show(content: @Composable () -> Unit, check: CatalogSurface.() -> Unit) {
        assumeDisposableInstall()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        withFixture({ instrumentation.finishFixture(activity) }) {
            host = activity
            val placed = CountDownLatch(1)
            instrumentation.runOnMainSync {
                activity.setContent {
                    Box(Modifier.onGloballyPositioned { placed.countDown() }) { content() }
                }
            }
            assertTrue(placed.await(8, TimeUnit.SECONDS))
            check()
        }
    }

    private fun find(node: AccessibilityNodeInfo, match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo? {
        if (!node.refresh()) return null
        if (node.isVisibleToUser && match(node)) return node
        for (index in 0 until node.childCount) {
            val child = node.getChild(index) ?: continue
            find(child, match)?.let { return it }
        }
        return null
    }

    fun visible(id: Int): AccessibilityNodeInfo? {
        val root = instrumentation.uiAutomation.rootInActiveWindow ?: return null
        return find(root) { context.getString(id) in it.text?.toString().orEmpty().lines() }
    }

    fun await(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        return awaitValue("Content did not appear") {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root?.packageName == context.packageName) find(root, match) else null
        }
    }

    fun label(id: Int) = await { context.getString(id) in it.text?.toString().orEmpty().lines() }

    fun scrollTo(id: Int) {
        val label = context.getString(id)
        awaitValue("Could not scroll to $label") {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root?.packageName != context.packageName) return@awaitValue null
            find(root) { label in it.text?.toString().orEmpty().lines() }?.let { return@awaitValue it }
            val list = find(root) { node ->
                node.isScrollable && node.actionList.any { it.id == AccessibilityNodeInfo.ACTION_SCROLL_FORWARD }
            }
            if (list?.performAction(AccessibilityNodeInfo.ACTION_SCROLL_FORWARD) == true) SystemClock.sleep(400)
            null
        }
    }

    fun expandAdvanced() {
        scrollTo(R.string.catalog_advanced)
        fun state(id: Int) {
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                val expected = context.getString(id)
                await { it.stateDescription?.toString() == expected }
            }
        }
        state(R.string.catalog_collapsed)
        assertFalse(instrumentation.windowNodes(context.packageName).any { it.label == context.getString(R.string.catalog_server) })
        click(R.string.catalog_advanced)
        state(R.string.catalog_expanded)
        scrollTo(R.string.catalog_server)
    }

    fun click(id: Int) {
        val button = generateSequence(label(id)) { it.parent }.first { it.refresh() && it.isClickable && it.isEnabled }
        assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
}

class CatalogScreenTest {
    @Test fun stalledUiWaitFailsWithReason() {
        val failure = runCatching { awaitValue<Unit>("missing idle indicator", 10) { null } }.exceptionOrNull()
        assertTrue(failure is IllegalStateException && failure.message.orEmpty().contains("idle")
            && failure.message.orEmpty().contains("missing idle indicator"))
    }

    @Test fun editorErrorsStayWithButtonsAtDoubleSize() {
        for (invalid in listOf(true, false)) {
            val failed = androidx.compose.runtime.mutableStateOf(false)
            CatalogSurface().show({
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, 2f)) {
                    BetaScoutTheme {
                        CatalogEditor(if (invalid) CatalogServer("http://invalid.example") else CatalogServer(),
                            if (failed.value) R.string.catalog_failed else null, false, {}, { failed.value = true })
                    }
                }
            }) {
                val field = await { it.isEditable }
                assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                click(R.string.catalog_save)
                val error = label(if (invalid) R.string.catalog_https else R.string.catalog_failed)
                val rect = Rect().also { error.getBoundsInScreen(it) }
                assertTrue(!rect.isEmpty && rect.bottom <= Rect().also {
                    label(R.string.catalog_save).getBoundsInScreen(it)
                }.top)
                click(R.string.catalog_cancel)
            }
        }
    }

    @Test fun failedCheckLeavesNoHostWindow() {
        assumeDisposableInstall()
        val surface = CatalogSurface()
        lateinit var root: View
        val failure = AssertionError("fixture")
        val thrown = runCatching {
            surface.show({
                root = LocalView.current.rootView
                Text("Fixture")
            }) {
                await { it.text?.toString() == "Fixture" }
                throw failure
            }
        }.exceptionOrNull()
        assertSame(failure, thrown)
        InstrumentationRegistry.getInstrumentation().runOnMainSync {
            assertFalse(root.isAttachedToWindow)
        }
    }

    @Test fun editorActionsStayAboveKeyboard() = checkKeyboard(1f)

    @Test fun editorActionsStayAboveKeyboardAtDoubleSize() = checkKeyboard(2f)

    private fun checkKeyboard(scale: Float) {
        val automation = InstrumentationRegistry.getInstrumentation().uiAutomation
        val previous = automation.serviceInfo.flags
        fun flags(value: Int) {
            automation.serviceInfo = automation.serviceInfo.apply { this.flags = value }
        }
        try {
            flags(previous or AccessibilityServiceInfo.FLAG_RETRIEVE_INTERACTIVE_WINDOWS)
            CatalogSurface().show({
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, scale)) {
                    BetaScoutTheme {
                        CatalogEditor(CatalogServer(), null, false, {}, {})
                    }
                }
            }) {
                val field = await { it.isEditable }
                assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                fun keyboard(): Rect? {
                    val window = automation.windows.firstOrNull {
                        it.type == AccessibilityWindowInfo.TYPE_INPUT_METHOD
                    } ?: return null
                    return Rect().also { window.getBoundsInScreen(it) }.takeUnless { it.isEmpty }
                }
                val limit = SystemClock.uptimeMillis() + 5000
                fun actionBounds(id: Int): Rect? {
                    val node = generateSequence(visible(id)) { it.parent }
                        .firstOrNull { it.refresh() && it.isClickable } ?: return null
                    if (!node.isVisibleToUser || !node.isEnabled) return null
                    return Rect().also { node.getBoundsInScreen(it) }.takeUnless { it.isEmpty }
                }
                var last: List<Rect?>? = null
                var stable = false
                while (SystemClock.uptimeMillis() < limit) {
                    val frame = CountDownLatch(1)
                    decor.postOnAnimation { frame.countDown() }
                    if (!frame.await(1, TimeUnit.SECONDS)) break
                    val sample = listOf(keyboard(), actionBounds(R.string.catalog_save),
                        actionBounds(R.string.catalog_cancel))
                    if (null !in sample && sample == last) {
                        stable = true
                        break
                    }
                    last = sample
                }
                assertTrue("IME and actions did not settle. Last bounds $last", stable)
                val (ime, save, cancel) = requireNotNull(last).requireNoNulls()
                for (bounds in listOf(save, cancel)) {
                    assertTrue("Action $bounds above keyboard $ime", bounds.top >= 0 && bounds.bottom <= ime.top)
                }
                click(R.string.catalog_cancel)
            }
        } finally {
            flags(previous)
        }
    }

    @Test fun sharingFailureIsVisibleWhileAdvancedIsClosed() {
        assumeDisposableInstall()
        val surface = CatalogSurface()
        val store = object : DataStore<Preferences> {
            override val data = flowOf(emptyPreferences())
            override suspend fun updateData(transform: suspend (Preferences) -> Preferences): Preferences {
                throw java.io.IOException("fixture")
            }
        }
        val prefs = SettingsRepository(store, SessionCookieCipher())
        val choice = runBlocking { prefs.readCatalog() }
        val model = CatalogSettingsModel(prefs, (surface.context.applicationContext as BetaScoutApp).catalog)
        withFixture({ model.viewModelScope.cancel() }) {
            surface.show({
                androidx.compose.foundation.layout.Column {
                    SharingSetting(choice, model)
                    AdvancedSettings(choice, model)
                }
            }) {
                label(R.string.share_toggle_title)
                val toggle = await { it.isCheckable && it.isClickable && !it.isChecked }
                assertTrue(toggle.performAction(AccessibilityNodeInfo.ACTION_CLICK))
                label(R.string.catalog_failed)
                label(R.string.catalog_advanced)
                assertFalse(instrumentationNodesShowServer())
                assertFalse(runBlocking { prefs.readShareDiscoveries() })
            }
        }
    }

    private fun CatalogSurface.instrumentationNodesShowServer() =
        InstrumentationRegistry.getInstrumentation().windowNodes(context.packageName)
            .any { it.label == context.getString(R.string.catalog_server) }

    @Test fun bothSharingSurfacesNameOnlyTheChosenRecipient() {
        for (address in listOf(DEFAULT_CATALOG, "https://mirror.example/catalog")) {
            for (prompt in listOf(true, false)) {
                CatalogSurface().show({
                    if (prompt) SharePromptCard(address, {}, {}) else SharingCard(address, false, {})
                }) {
                    val recipient = if (address == DEFAULT_CATALOG) context.getString(R.string.catalog_recipient_default)
                        else context.getString(R.string.catalog_recipient_custom, address)
                    val key = if (prompt) R.string.share_prompt_body else R.string.share_toggle_hint
                    val text = await { context.getString(key, recipient) in it.text?.toString().orEmpty() }.text.toString()
                    assertFalse(DEFAULT_CATALOG in text)
                    if (address != DEFAULT_CATALOG) assertTrue(address in text)
                }
            }
        }
    }

    @Test fun signedOutRowRefusesHttpAndRestoreOnlyEditsTheDraft() {
        assumeDisposableInstall()
        val surface = CatalogSurface()
        val prefs = surface.settings
        assumeTrue(runBlocking { prefs.readSessionStanding() } == SessionStanding.SIGNED_OUT)
        val before = runBlocking { prefs.readCatalog() }
        surface.show({ AccountScreen(onBack = null) }) {
            expandAdvanced()
            if (before.server.base == DEFAULT_CATALOG) {
                label(R.string.catalog_default)
                assertFalse(InstrumentationRegistry.getInstrumentation().windowNodes(context.packageName)
                    .any { DEFAULT_CATALOG in it.label })
            } else {
                await { before.server.base in it.text?.toString().orEmpty().lines() }
            }
            click(R.string.catalog_server)
            await { it.isEditable && before.server.base in it.text?.toString().orEmpty() }
            label(R.string.catalog_guide)
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "http://example.org")
            }
            assertTrue(await { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            await { it.isEditable && "http://example.org" in it.text?.toString().orEmpty() }
            click(R.string.catalog_save)
            label(R.string.catalog_https)
            assertEquals(before, runBlocking { prefs.readCatalog() })
            click(R.string.catalog_restore)
            await { it.isEditable && org.jarsi.betascout.data.remote.DEFAULT_CATALOG in it.text?.toString().orEmpty() }
            click(R.string.catalog_cancel)
            label(R.string.catalog_server)
            assertEquals(before, runBlocking { prefs.readCatalog() })
        }
    }
}
