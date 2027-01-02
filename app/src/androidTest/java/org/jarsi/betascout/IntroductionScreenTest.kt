package org.jarsi.betascout

import android.Manifest
import android.app.Activity
import android.content.Intent
import android.content.pm.ActivityInfo
import android.content.pm.PackageManager
import android.content.res.Configuration
import android.graphics.Bitmap
import android.graphics.Color
import android.graphics.Rect
import android.os.Build
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.PixelCopy
import android.view.View
import android.view.ViewConfiguration
import android.view.ViewGroup
import android.webkit.WebView
import androidx.activity.compose.LocalActivityResultRegistryOwner
import androidx.activity.compose.setContent
import androidx.activity.result.ActivityResultRegistry
import androidx.activity.result.ActivityResultRegistryOwner
import androidx.activity.result.contract.ActivityResultContract
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.app.ActivityOptionsCompat
import androidx.core.view.ViewCompat
import androidx.core.view.WindowInsetsCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.test.core.app.ActivityScenario
import androidx.test.filters.SdkSuppress
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.work.ExistingWorkPolicy
import androidx.work.OneTimeWorkRequestBuilder
import androidx.work.WorkInfo
import androidx.work.WorkManager
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.data.settings.onboardingDoneKey
import org.jarsi.betascout.data.settings.settingsStore
import org.jarsi.betascout.domain.ScanEnd
import org.jarsi.betascout.domain.ScanEvent
import org.jarsi.betascout.domain.ScanTarget
import org.jarsi.betascout.ui.BetaScoutNavHost
import org.jarsi.betascout.ui.Routes
import org.jarsi.betascout.ui.onboarding.IntroductionState
import org.jarsi.betascout.ui.onboarding.OnboardingScreen
import org.jarsi.betascout.ui.scan.ScanStatusViewModel
import org.jarsi.betascout.ui.search.ConfirmActivity
import org.jarsi.betascout.ui.theme.BetaScoutTheme
import org.jarsi.betascout.work.*
import org.junit.Assert.*
import org.junit.Assume.assumeTrue
import org.junit.Test
import java.util.concurrent.CountDownLatch
import java.util.concurrent.TimeUnit
import java.util.concurrent.atomic.AtomicInteger
import java.util.concurrent.atomic.AtomicReference
import kotlin.math.abs
import kotlin.math.roundToInt

@OptIn(androidx.compose.ui.ExperimentalComposeUiApi::class)
private fun Activity.nodeMatching(matches: (SemanticsNode) -> Boolean): SemanticsNode? {
    fun find(node: SemanticsNode): SemanticsNode? {
        if (matches(node)) return node
        return node.children.firstNotNullOfOrNull(::find)
    }
    fun visit(view: View): SemanticsNode? {
        if (view is ViewRootForTest) return find(view.semanticsOwner.unmergedRootSemanticsNode)
        if (view is ViewGroup) for (index in 0 until view.childCount) visit(view.getChildAt(index))?.let { return it }
        return null
    }
    return visit(window.decorView)
}

private fun Activity.tagged(tag: String) = nodeMatching {
    it.config.getOrNull(SemanticsProperties.TestTag) == tag
}

@OptIn(ExperimentalComposeUiApi::class)
private fun Activity.waitTag(tag: String) = awaitValue(tag) {
    readFixture(tag) {
        tagged(tag)?.takeIf { it.layoutInfo.isPlaced && SemanticsProperties.Disabled !in it.config }
    }
}

internal fun Activity.introClick(tag: String) {
    waitTag(tag)
    readFixture(tag) { assertTrue(tag, tagged(tag)!!.config[SemanticsActions.OnClick].action!!.invoke()) }
}

class IntroductionScreenTest {
    private val driver = InstrumentationRegistry.getInstrumentation()
    private val app = driver.targetContext.applicationContext as BetaScoutApp
    private val settings = app.settings

    private fun fresh(body: () -> Unit) {
        assumeDisposableInstall()
        assumeTrue(runBlocking { settings.readSessionStanding() } == SessionStanding.SIGNED_OUT)
        withFreshIntroduction(body)
    }

    private fun mainScreen(check: MainActivity.() -> Unit) {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: MainActivity
            scenario.onActivity { host = it }
            host.check()
        }
    }

    // Read the submitted window buffer. Drawing the view into a canvas would
    // regenerate the very content whose stale pixels we need to detect.
    private fun Activity.titlePixels(area: Rect): IntArray? {
        val bitmap = Bitmap.createBitmap(area.width(), area.height(), Bitmap.Config.ARGB_8888)
        val ready = CountDownLatch(1)
        var result = -1
        PixelCopy.request(window, Rect(area), bitmap, {
            result = it
            ready.countDown()
        }, Handler(Looper.getMainLooper()))
        assertTrue("No window buffer", ready.await(5, TimeUnit.SECONDS))
        if (result == PixelCopy.ERROR_SOURCE_NO_DATA) {
            bitmap.recycle()
            return null
        }
        assertEquals(PixelCopy.SUCCESS, result)
        return IntArray(bitmap.width * bitmap.height).also {
            bitmap.getPixels(it, 0, bitmap.width, 0, 0, bitmap.width, bitmap.height)
            bitmap.recycle()
        }
    }

    private fun contrast(a: Int, b: Int) = maxOf(
        abs(Color.red(a) - Color.red(b)), abs(Color.green(a) - Color.green(b)), abs(Color.blue(a) - Color.blue(b)),
    ) >= 48

    @Test fun windowPaintsEachTitleIncludingBack() = fresh {
        mainScreen {
            waitTag("intro_primary_1")
            // Fix a single rectangle within the first title line for the whole run.
            val area = readFixture("first title line") {
                val bounds = checkNotNull(nodeMatching { SemanticsProperties.Heading in it.config }).boundsInWindow
                val density = resources.displayMetrics.density
                val x = bounds.left.roundToInt()
                val y = bounds.top.roundToInt()
                Rect(x, y, x + minOf(bounds.width, 150 * density).toInt(),
                    y + minOf(bounds.height, 30 * density).toInt())
            }
            fun distance(a: IntArray, b: IntArray) = a.indices.count { contrast(a[it], b[it]) }
            fun painted(step: Int, before: IntArray? = null): IntArray {
                waitTag("intro_primary_$step")
                return awaitValue("Step $step title did not repaint in $area") {
                    val pixels = titlePixels(area) ?: return@awaitValue null
                    val ink = pixels.count { contrast(it, pixels.first()) }
                    pixels.takeIf { ink * 100 >= pixels.size * 2 &&
                        (before == null || distance(before, pixels) * 100 >= pixels.size * 3) }
                }
            }
            val one = painted(1)
            introClick("intro_primary_1")
            val two = painted(2, one)
            introClick("intro_secondary_2")
            val three = painted(3, two)
            driver.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            val again = painted(2, three)
            assertTrue("Back did not restore the second heading", distance(two, again) * 100 <= two.size)
        }
    }

    private fun Activity.button(tag: String): androidx.compose.ui.geometry.Rect {
        waitTag(tag)
        return readFixture("Bounds of $tag") {
            val node = checkNotNull(tagged(tag))
            node.boundsInWindow.also { check(!it.isEmpty) { "$tag is outside the viewport" } }
        }
    }

    private fun MainActivity.tap(
        tool: Int,
        time: Long,
        point: Offset,
        release: Offset = point,
        verify: (IntroductionState) -> Unit,
    ) = readFixture("Pointer $tool at $point") {
        val flow = ViewModelProvider(this)[MainViewModel::class.java].introduction
        val source = when (tool) {
            MotionEvent.TOOL_TYPE_MOUSE -> InputDevice.SOURCE_MOUSE
            MotionEvent.TOOL_TYPE_STYLUS -> InputDevice.SOURCE_STYLUS
            else -> InputDevice.SOURCE_TOUCHSCREEN
        }
        val pointer = MotionEvent.PointerProperties().apply {
            id = 0
            toolType = tool
        }
        for (action in listOf(MotionEvent.ACTION_DOWN, MotionEvent.ACTION_UP)) {
            val down = action == MotionEvent.ACTION_DOWN
            val position = if (down) point else release
            val coords = MotionEvent.PointerCoords().apply {
                x = position.x
                y = position.y
                pressure = if (down) 1f else 0f
                size = 1f
            }
            val buttons = if (down && tool == MotionEvent.TOOL_TYPE_MOUSE) MotionEvent.BUTTON_PRIMARY else 0
            val event = MotionEvent.obtain(time, if (down) time else time + 10, action, 1,
                arrayOf(pointer), arrayOf(coords), 0, buttons, 1f, 1f, 0, 0, source, 0)
            try {
                assertEquals(tool, event.getToolType(0))
                dispatchTouchEvent(event)
            } finally {
                event.recycle()
            }
        }
        // Check before returning control to the main loop. A deferred click fails.
        verify(flow.state.value)
    }

    private fun quickPresses(tool: Int, drift: Boolean = false, repeats: List<Long> = listOf(100L)) = fresh {
        mainScreen {
            introClick("intro_primary_1")
            val first = button("intro_secondary_2")
            val point = first.center
            val slop = ViewConfiguration.get(this).scaledTouchSlop
            val start = if (drift) point - Offset(slop * 1.5f, 0f) else point
            assertTrue(first.contains(start))
            val down = SystemClock.uptimeMillis() - repeats.last() - 20
            tap(tool, down, start, point) { assertEquals(3, it.step) }
            val skip = button("intro_secondary_3")
            assertTrue("Press at $point misses Skip $skip", skip.contains(point))
            for (elapsed in repeats) {
                tap(tool, down + elapsed, point) {
                    assertEquals(3, it.step)
                    assertFalse("Skip started completion at $elapsed ms", it.busy)
                }
            }
            awaitDraw("last press")
            assertFalse(runBlocking { settings.onboardingDone.first() })
            waitTag("intro_primary_3")
        }
    }

    @Test fun notNowDoubleTouchCannotSkipSignIn() = quickPresses(MotionEvent.TOOL_TYPE_FINGER)

    @Test fun threeQuickFingerTouchesCannotSkipSignIn() {
        // The third down is outside the first release's window but inside the second's.
        val interval = ViewConfiguration.getDoubleTapTimeout() / 2L + 20
        quickPresses(MotionEvent.TOOL_TYPE_FINGER, repeats = listOf(interval, 2 * interval))
    }

    @Test fun aClickThatDriftedInsideTheButtonStillCounts() =
        quickPresses(MotionEvent.TOOL_TYPE_FINGER, drift = true)

    @Test fun mouseStylusAndUnknownPointersAlsoAdvanceOnlyOnce() {
        for (tool in listOf(MotionEvent.TOOL_TYPE_MOUSE, MotionEvent.TOOL_TYPE_STYLUS,
            MotionEvent.TOOL_TYPE_UNKNOWN)) quickPresses(tool)
    }

    @Test fun adjacentButtonActsImmediatelyInsideDoubleTapTime() = fresh {
        mainScreen {
            introClick("intro_primary_1")
            val later = button("intro_secondary_2").center
            val down = SystemClock.uptimeMillis() - 120
            tap(MotionEvent.TOOL_TYPE_FINGER, down, later) { assertEquals(3, it.step) }
            val login = button("intro_primary_3").center
            val configuration = ViewConfiguration.get(this)
            val distance = (login - later).getDistance()
            assertTrue(distance > configuration.scaledTouchSlop * 2)
            assertTrue(distance < configuration.scaledDoubleTapSlop)
            tap(MotionEvent.TOOL_TYPE_FINGER, down + 100, login) { assertTrue(it.login) }
        }
    }

    @SdkSuppress(minSdkVersion = 33)
    @Test fun alreadyGrantedContinuesWithoutPermissionWindow() = fresh {
        val permission = Manifest.permission.POST_NOTIFICATIONS
        val context = driver.targetContext
        if (context.checkSelfPermission(permission) != PackageManager.PERMISSION_GRANTED) {
            driver.uiAutomation.grantRuntimePermission(context.packageName, permission)
        }
        awaitValue("Notification grant") {
            Unit.takeIf { context.checkSelfPermission(permission) == PackageManager.PERMISSION_GRANTED }
        }
        // Count launches before RequestPermission can return a synchronous grant.
        val launches = AtomicInteger()
        val registry = object : ActivityResultRegistry() {
            override fun <I, O> onLaunch(
                requestCode: Int, contract: ActivityResultContract<I, O>, input: I, options: ActivityOptionsCompat?,
            ) {
                launches.incrementAndGet()
                dispatchResult(requestCode, true)
            }
        }
        val owner = object : ActivityResultRegistryOwner {
            override val activityResultRegistry = registry
        }
        CatalogSurface().show({
            CompositionLocalProvider(LocalActivityResultRegistryOwner provides owner) {
                BetaScoutTheme { OnboardingScreen(hiltViewModel<MainViewModel>().introduction) }
            }
        }) {
            host.introClick("intro_primary_1")
            host.waitTag("intro_primary_2")
            readFixture("Continue instead of request") {
                val label = context.getString(R.string.onboarding_continue)
                assertNotNull(host.nodeMatching { node ->
                    node.config.getOrNull(SemanticsProperties.Text)?.any { it.text == label } == true
                })
            }
            host.introClick("intro_primary_2")
            host.waitTag("intro_primary_3")
            assertEquals(0, launches.get())
        }
    }

    @Test fun scrollPositionSurvivesBackAndRotation() = fresh {
        // Keep both orientations short enough for the same nonzero offset.
        val current = AtomicReference<MainActivity?>()
        val monitor = ActivityLifecycleMonitorRegistry.getInstance()
        val listener = ActivityLifecycleCallback { activity, stage ->
            if (activity is MainActivity) when (stage) {
                Stage.CREATED -> activity.setContent {
                    BetaScoutTheme {
                        Box(Modifier.fillMaxSize()) {
                            Box(Modifier.size(300.dp, 240.dp)) {
                                OnboardingScreen(hiltViewModel<MainViewModel>().introduction)
                            }
                        }
                    }
                }
                Stage.RESUMED -> current.set(activity)
                Stage.PAUSED -> current.compareAndSet(activity, null)
                else -> Unit
            }
        }
        fun Activity.axis() = checkNotNull(nodeMatching {
            SemanticsProperties.VerticalScrollAxisRange in it.config
        })
        fun Activity.at(step: Int, expected: Float) {
            waitTag("intro_primary_$step")
            awaitStable("Step $step scroll at $expected") {
                readFixture("Scroll offset") {
                    val node = axis()
                    val range = node.config[SemanticsProperties.VerticalScrollAxisRange]
                    node.scrollMotion().atRest(range.value())?.takeIf { it == expected }
                }
            }
        }
        driver.runOnMainSync { monitor.addLifecycleCallback(listener) }
        try {
            mainScreen {
                introClick("intro_primary_1")
                at(2, 0f)
                val target = readFixture("Scroll step 2") {
                    val node = axis()
                    val range = node.config[SemanticsProperties.VerticalScrollAxisRange]
                    val offset = minOf(64f, range.maxValue())
                    assertTrue(offset > 0f)
                    assertTrue(node.config[SemanticsActions.ScrollBy].action!!.invoke(0f, offset))
                    offset
                }
                at(2, target)
                introClick("intro_secondary_2")
                at(3, 0f)
                driver.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                at(2, target)
                try {
                    val orientation = readFixture("Rotate step 2") {
                        val before = resources.configuration.orientation
                        requestedOrientation = if (before == Configuration.ORIENTATION_PORTRAIT)
                            ActivityInfo.SCREEN_ORIENTATION_LANDSCAPE else ActivityInfo.SCREEN_ORIENTATION_PORTRAIT
                        before
                    }
                    val rotated = awaitValue("Resumed replacement in the other orientation") {
                        readFixture("New orientation") {
                            current.get()?.takeIf { it !== this && it.resources.configuration.orientation != orientation }
                        }
                    }
                    rotated.at(2, target)
                } finally {
                    // The original activity is normally destroyed by the first turn.
                    awaitValue("Resumed host to restore portrait") {
                        readFixture("Request portrait") {
                            current.get()?.also { it.requestedOrientation = ActivityInfo.SCREEN_ORIENTATION_PORTRAIT }
                        }
                    }
                    val portrait = awaitValue("Resumed portrait layout") {
                        readFixture("Portrait window") {
                            current.get()?.takeIf {
                                val decor = it.window.decorView
                                it.resources.configuration.orientation == Configuration.ORIENTATION_PORTRAIT &&
                                    decor.isAttachedToWindow && decor.width > 0 && decor.height > decor.width
                            }
                        }
                    }
                    portrait.awaitDraw("return to portrait")
                }
            }
        } finally {
            driver.runOnMainSync { monitor.removeLifecycleCallback(listener) }
        }
    }

    @Test fun signInClearsSystemBarsInBothHosts() = fresh {
        fun find(view: View): WebView? {
            if (view is WebView) return view
            if (view is ViewGroup) for (j in 0 until view.childCount) find(view.getChildAt(j))?.let { return it }
            return null
        }
        fun Activity.openAndCheck() {
            introClick("intro_primary_1")
            introClick("intro_secondary_2")
            introClick("intro_primary_3")
            awaitValue("Placed sign-in view and system insets in $localClassName") {
                readFixture("WebView bounds") {
                    val root = window.decorView
                    val web = find(root)?.takeIf { it.isShown && it.width > 0 && it.height > 0 } ?: return@readFixture null
                    val bars = ViewCompat.getRootWindowInsets(root)?.getInsets(
                        WindowInsetsCompat.Type.systemBars() or WindowInsetsCompat.Type.displayCutout(),
                    ) ?: return@readFixture null
                    val xy = IntArray(2)
                    web.getLocationInWindow(xy)
                    val actual = Rect(xy[0], xy[1], xy[0] + web.width, xy[1] + web.height)
                    val safe = Rect(bars.left, bars.top, root.width - bars.right, root.height - bars.bottom)
                    Unit.takeIf { safe.contains(actual) }
                }
            }
        }
        mainScreen { openAndCheck() }
        val share = driver.startActivitySync(Intent(driver.targetContext, ConfirmActivity::class.java)
            .putExtra("packageName", "org.fixture.insets")
            .addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK)) as ConfirmActivity
        try { share.openAndCheck() } finally { driver.finishFixture(share) }
    }

    @Test fun failedExitRestoresPreferenceAndCancelsOnlyNewWork() {
        assumeDisposableInstall()
        assumeTrue(runBlocking { settings.readSessionStanding() } == SessionStanding.SIGNED_OUT)
        val work = WorkManager.getInstance(app)
        val name = BetaScanScheduler.MANUAL_WORK_NAME
        assumeTrue(work.getWorkInfosForUniqueWork(name).get(5, TimeUnit.SECONDS).all { it.state.isFinished })
        fun stored() = runBlocking { app.settingsStore().data.first()[onboardingDoneKey] }
        val old = stored()
        // Keep this request queued for the cleanup path. It must never run.
        val request = OneTimeWorkRequestBuilder<BetaScanWorker>().setInitialDelay(1, TimeUnit.DAYS).build()
        val failure = AssertionError("after completion")
        try {
            val result = runCatching {
                fresh {
                    mainScreen {
                        introClick("intro_primary_1")
                        introClick("intro_secondary_2")
                        introClick("intro_secondary_3")
                        waitTag("destinations:" + Routes.APPS)
                        assertEquals(true, stored())
                        work.enqueueUniqueWork(name, ExistingWorkPolicy.KEEP, request).result.get(5, TimeUnit.SECONDS)
                        throw failure
                    }
                }
            }
            assertSame(failure, result.exceptionOrNull())
            assertTrue(failure.suppressed.isEmpty())
            assertEquals(old, stored())
            assertEquals(WorkInfo.State.CANCELLED, work.getWorkInfoById(request.id).get(5, TimeUnit.SECONDS)?.state)
        } finally {
            work.cancelWorkById(request.id).result.get(5, TimeUnit.SECONDS)
        }
    }

    @Test fun recreationBackSkipAndCompletedUpgrade() = fresh {
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: MainActivity
            scenario.onActivity { host = it }
            host.introClick("intro_primary_1")
            host.waitTag("intro_secondary_2")
            scenario.recreate()
            scenario.onActivity { host = it }
            host.introClick("intro_secondary_2")
            host.waitTag("intro_primary_3")
            driver.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
            host.introClick("intro_secondary_2")
            assertFalse(runBlocking { settings.onboardingDone.first() })
            host.introClick("intro_secondary_3")
            host.waitTag("destinations:" + Routes.APPS)
            assertTrue(runBlocking { settings.onboardingDone.first() })
        }
        ActivityScenario.launch(MainActivity::class.java).use { scenario ->
            lateinit var host: MainActivity
            scenario.onActivity { host = it }
            host.waitTag("destinations:" + Routes.APPS)
            assertNull(readFixture("no repeat") { host.tagged("intro_sample") })
        }
    }

    @Test fun firstScanOpensOnlyAfterMatchingAdmission() = fresh {
        val surface = CatalogSurface()
        val before = runBlocking { settings.readScanBlockedUntil() }
        val requests = java.util.concurrent.LinkedBlockingQueue<androidx.work.OneTimeWorkRequest>()
        var attempt: ScanAttempt? = null
        try {
            val owner = runBlocking {
                settings.setScanBlockedUntil(System.currentTimeMillis() + 3_600_000)
                settings.savePlaySession("fixture@example.test", "SID=fixture")
            }
            surface.show({
                BetaScoutTheme {
                    val main: MainViewModel = hiltViewModel()
                    val ready by main.onboardingDone.collectAsStateWithLifecycle()
                    if (ready == true) BetaScoutNavHost()
                    if (ready == false) {
                        val scan: ScanStatusViewModel = hiltViewModel()
                        OnboardingScreen(main.introduction, scan) { generation ->
                            scan.reserveFullScan(generation) { requests.add(it) }
                        }
                    }
                }
            }) {
                host.introClick("intro_primary_1")
                host.introClick("intro_secondary_2")
                host.introClick("intro_primary_3")
                host.waitTag("intro_primary_4")
                assertTrue(requests.isEmpty())
                host.introClick("intro_primary_4")
                host.waitTag("destinations:" + Routes.APPS)
                val work = awaitValue("first scan request") { requests.peek() }
                assertEquals(owner, BetaScanWorker.sessionOfTags(work.tags))
                assertTrue(work.workSpec.input.getBoolean(BetaScanWorker.KEY_FORCE, false))
                val run = ScanAttempt(work.id, owner, manual = true, full = true)
                attempt = run
                app.scanRuns.publish(run, ScanEvent.Admitted, 0)
                app.scanRuns.publish(run, ScanEvent.Plan(listOf(ScanTarget("org.demo", "Demo"))), 1)
                host.waitTag("destinations:" + Routes.SCAN)
                assertEquals(1, requests.size)
                runBlocking {
                    val late = runCatching { settings.savePlaySession("late@example.test", "SID=late", true) }
                    assertTrue(late.exceptionOrNull() is IllegalStateException)
                    assertEquals(owner, settings.reloginNoticeStates.first().generation)
                }
                driver.sendKeyDownUpSync(android.view.KeyEvent.KEYCODE_BACK)
                host.waitTag("destinations:" + Routes.APPS)
                assertNull(run.frame.value.end)
            }
        } finally {
            attempt?.finish(ScanEnd.CANCELLED)
            runBlocking {
                try { settings.clearPlaySession() } finally { settings.setScanBlockedUntil(before) }
            }
        }
    }
}
