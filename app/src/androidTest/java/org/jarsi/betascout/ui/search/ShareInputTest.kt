package org.jarsi.betascout.ui.search

import android.content.Intent
import android.view.KeyEvent
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import java.net.ProxySelector
import java.net.URI
import java.net.Proxy
import java.util.concurrent.CopyOnWriteArrayList
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jarsi.betascout.*
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.*
import org.junit.Test

class ShareInputTest {
    @Test fun coldAndWarmShareStayLocalAndAreConsumedOnce() {
        assumeDisposableInstall()
        val driver = InstrumentationRegistry.getInstrumentation()
        val surface = CatalogSurface()
        val context = surface.context
        val before = runBlocking { surface.settings.onboardingDone.first() }
        val main = driver.addMonitor(MainActivity::class.java.name, null, false)
        val requests = AtomicInteger()
        val previous = ProxySelector.getDefault()
        val activities = CopyOnWriteArrayList<ConfirmActivity>()
        val resumed = AtomicReference<ConfirmActivity?>()
        val destroyed = CopyOnWriteArrayList<ConfirmActivity>()
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val callback = ActivityLifecycleCallback { activity, stage ->
            if (activity is ConfirmActivity) when (stage) {
                Stage.CREATED -> activities.add(activity)
                Stage.RESUMED -> resumed.set(activity)
                Stage.PAUSED -> resumed.compareAndSet(activity, null)
                Stage.DESTROYED -> destroyed.add(activity)
                else -> Unit
            }
        }
        driver.runOnMainSync { monitor.addLifecycleCallback(callback) }
        try {
            // All three HTTP clients use URL.openConnection. Intercept before DNS or a socket.
            ProxySelector.setDefault(object : ProxySelector() {
                override fun select(uri: URI): List<Proxy> {
                    requests.incrementAndGet()
                    throw IllegalStateException("unexpected connection before confirmation")
                }
                override fun connectFailed(uri: URI, address: java.net.SocketAddress, error: java.io.IOException) = Unit
            })
            runBlocking { surface.settings.setOnboardingDone(false) }
            fun share(pkg: String): ConfirmActivity {
                context.startActivity(Intent(context, ShareActivity::class.java)
                    .setAction(Intent.ACTION_SEND).setType("text/plain")
                    .putExtra(Intent.EXTRA_TEXT, "Twitter/X (https://play.google.com/apps/testing/$pkg).")
                    .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK))
                return awaitValue("Confirmation for $pkg did not resume") {
                    resumed.get()?.takeIf { it.intent.getStringExtra("packageName") == pkg }
                }
            }
            fun ready(pkg: String) {
                surface.await { it.text?.toString() == pkg }
                surface.label(R.string.track_app)
                assertEquals(0, requests.get())
            }
            fun back(activity: ConfirmActivity) {
                driver.sendKeyDownUpSync(KeyEvent.KEYCODE_BACK)
                awaitValue("Back did not close the confirmation") { Unit.takeIf { activity in destroyed } }
            }
            val cold = share("org.fixture.cold")
            surface.label(R.string.onboarding_title)
            assertNull(surface.visible(R.string.track_app))
            assertEquals(0, requests.get())
            runBlocking { surface.settings.setOnboardingDone() }
            ready("org.fixture.cold")
            val warm = share("org.fixture.warm")
            assertNotSame(cold, warm)
            ready("org.fixture.warm")
            back(warm)
            awaitValue("Cold confirmation did not resume") { resumed.get()?.takeIf { it === cold } }
            ready("org.fixture.cold")
            back(cold)
            driver.waitForIdleSync()
            assertEquals(listOf(cold, warm), activities.toList())
            assertEquals(0, main.hits)
            assertEquals(0, requests.get())
        } finally {
            ProxySelector.setDefault(previous)
            driver.runOnMainSync { monitor.removeLifecycleCallback(callback) }
            driver.removeMonitor(main)
            driver.runOnMainSync { activities.forEach { if (!it.isDestroyed) it.finish() } }
            runBlocking { surface.settings.setOnboardingDone(before) }
        }
    }

    @Test fun onlyPlainSingleLinkIsAccepted() {
        val link = "https://play.google.com/apps/testing/org.fixture"
        val input = Intent(Intent.ACTION_SEND).setType("text/plain")
            .putExtra("packageName", "org.other")
        fun accept(s: String) = sharedPackage(input.putExtra(Intent.EXTRA_TEXT, s), "own")
        assertEquals("org.fixture", accept("Try this\n$link"))
        assertNull(accept("$link $link"))
        assertNull(accept("x".repeat(4096) + link))
        assertNull(accept(link.replace(".com", ".com.example")))
        assertNull(sharedPackage(input.putExtra(Intent.EXTRA_TEXT, 1), "own"))
        input.type = "text/html"
        assertNull(accept(link))
        input.type = "text/plain"
        input.action = Intent.ACTION_VIEW
        assertNull(accept(link))
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val pm = context.packageManager
        assertFalse(pm.getActivityInfo(android.content.ComponentName(context, ConfirmActivity::class.java), 0).exported)
        assertTrue(pm.getActivityInfo(android.content.ComponentName(context, ShareActivity::class.java), 0).exported)
    }
}
