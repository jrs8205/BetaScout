package org.jarsi.betascout

import android.accessibilityservice.AccessibilityServiceInfo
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

    fun show(content: @Composable () -> Unit, check: CatalogSurface.() -> Unit) {
        assumeDisposableInstall()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        try {
            val placed = CountDownLatch(1)
            instrumentation.runOnMainSync {
                activity.setContent {
                    Box(Modifier.onGloballyPositioned { placed.countDown() }) { content() }
                }
            }
            assertTrue(placed.await(8, TimeUnit.SECONDS))
            check()
        } finally {
            val detached = CountDownLatch(1)
            instrumentation.runOnMainSync {
                val decor = activity.window.decorView
                if (decor.isAttachedToWindow) {
                    decor.addOnAttachStateChangeListener(object : View.OnAttachStateChangeListener {
                        override fun onViewAttachedToWindow(v: View) = Unit
                        override fun onViewDetachedFromWindow(v: View) {
                            v.removeOnAttachStateChangeListener(this)
                            detached.countDown()
                        }
                    })
                } else detached.countDown()
                activity.finish()
            }
            assertTrue("Fixture window remained attached", detached.await(8, TimeUnit.SECONDS))
            instrumentation.waitForIdleSync()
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

    fun await(match: (AccessibilityNodeInfo) -> Boolean): AccessibilityNodeInfo {
        repeat(150) {
            val root = instrumentation.uiAutomation.rootInActiveWindow
            if (root?.packageName == context.packageName) find(root, match)?.let { return it }
            SystemClock.sleep(50)
        }
        error("Content did not appear")
    }

    fun label(id: Int) = await { context.getString(id) in it.text?.toString().orEmpty().lines() }

    fun click(id: Int) {
        val button = generateSequence(label(id)) { it.parent }.first { it.refresh() && it.isClickable && it.isEnabled }
        assertTrue(button.performAction(AccessibilityNodeInfo.ACTION_CLICK))
    }
}

class CatalogScreenTest {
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
                while (keyboard() == null && SystemClock.uptimeMillis() < limit) SystemClock.sleep(50)
                // Wait for the keyboard and dialog animations to settle.
                SystemClock.sleep(500)
                val ime = requireNotNull(keyboard()) { "Enable the software keyboard for this run" }
                for (id in listOf(R.string.catalog_save, R.string.catalog_cancel)) {
                    val action = generateSequence(label(id)) { it.parent }.first { it.refresh() && it.isClickable }
                    val bounds = Rect().also { action.getBoundsInScreen(it) }
                    assertTrue(action.isEnabled && action.isVisibleToUser)
                    assertTrue("Action $bounds above keyboard $ime",
                        !bounds.isEmpty && bounds.top >= 0 && bounds.bottom <= ime.top)
                }
                click(R.string.catalog_cancel)
            }
        } finally {
            flags(previous)
        }
    }

    @Test fun signedOutRowRefusesHttpAndRestoreOnlyEditsTheDraft() {
        assumeDisposableInstall()
        val surface = CatalogSurface()
        val prefs = surface.settings
        assumeTrue(runBlocking { prefs.readSessionStanding() } == SessionStanding.SIGNED_OUT)
        val before = runBlocking { prefs.readCatalog() }
        surface.show({ AccountScreen(onBack = null) }) {
            await { before.server.base in it.text?.toString().orEmpty().lines() }
            click(R.string.catalog_server)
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
