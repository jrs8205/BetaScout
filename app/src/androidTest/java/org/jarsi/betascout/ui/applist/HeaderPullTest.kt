package org.jarsi.betascout.ui.applist

import org.jarsi.betascout.awaitValue
import org.jarsi.betascout.awaitScrollRest
import org.jarsi.betascout.awaitStable
import org.jarsi.betascout.readFixture
import androidx.compose.material3.pulltorefresh.PullToRefreshState
import org.jarsi.betascout.finishFixture
import org.jarsi.betascout.withFixture
import org.jarsi.betascout.hideKeyboard
import org.jarsi.betascout.labelBounds
import org.jarsi.betascout.gestureOn
import android.content.Intent
import android.graphics.Rect
import androidx.activity.compose.setContent
import androidx.compose.foundation.LocalOverscrollFactory
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.OverscrollFactory
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.safeDrawingPadding
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Modifier
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import java.util.concurrent.atomic.AtomicInteger
import org.jarsi.betascout.MainActivity
import org.jarsi.betascout.R
import org.jarsi.betascout.assumeDisposableInstall
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.domain.InstalledAppInfo
import org.jarsi.betascout.ui.scan.ScanUiState
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Test
import org.junit.runner.RunWith

@OptIn(androidx.compose.material3.ExperimentalMaterial3Api::class)
@RunWith(AndroidJUnit4::class)
class HeaderPullTest {
    private lateinit var host: MainActivity
    private val instrumentation = InstrumentationRegistry.getInstrumentation()
    private val context = instrumentation.targetContext
    private val density = context.resources.displayMetrics.density
    private val width = context.resources.displayMetrics.widthPixels
    private val pullState = PullToRefreshState()
    private val edges = mutableListOf<OverscrollEffect>()
    private var lastTouch = "none"
    private val pulls = AtomicInteger()
    private val refreshes = AtomicInteger()

    private fun bounds(label: String, topHalf: Boolean = false) = host.labelBounds(topHalf)[label]

    private fun locate(label: String, topHalf: Boolean = false): Rect =
        host.awaitStable("Locate '$label'", ::diagnostics) { bounds(label, topHalf) }

    private fun diagnostics() = "touch=$lastTouch, pulls=${pulls.get()}, refreshes=${refreshes.get()}, " +
        "indicator=${readFixture("indicator") { pullState.distanceFraction to pullState.isAnimating }}, " +
        "candidates=${host.labelBounds()}"

    private fun gesture(x: Int, y: Int, dx: Int = 0, dy: Int = 0) {
        lastTouch = "($x,$y) delta=($dx,$dy)"
        instrumentation.gestureOn(host, x, y, dx, dy, edges)
        if (dx != 0 || dy < 0) host.awaitScrollRest("scroll $lastTouch", edges)
    }

    private fun tap(label: String) {
        val target = locate(label)
        gesture(target.centerX(), target.centerY())
        lastTouch = "$label $target at $lastTouch"
    }

    private fun pull(label: String, gap: Boolean = false) {
        val target = locate(label)
        val before = pulls.get()
        val y = if (gap) target.bottom + (4 * density).toInt() else target.centerY()
        gesture(target.centerX(), y, dy = (222 * density).toInt())
        // The callback can finish before retraction. Require both the idle
        // indicator and the same target bounds across rendered frames.
        host.awaitStable("Refresh after pull from $label $target, gap=$gap", ::diagnostics) {
            if (refreshes.get() == before) null else readFixture("checking pull indicator") {
                if (pullState.isAnimating || pullState.distanceFraction != 0f) null else bounds(label)
            }
        }
        host.awaitScrollRest("pull $lastTouch", edges)
        assertEquals("Pull from $label, gap=$gap", before + 1, pulls.get())
        assertEquals("Refresh state after pulling $label", before + 1, refreshes.get())
    }

    private fun sideways(label: String, neighbour: String, reference: String = neighbour) {
        val target = locate(label)
        val left = locate(reference).left
        val before = pulls.get()
        gesture(width * 3 / 4, target.centerY(), dx = -width / 2)
        awaitValue("$neighbour did not move left of $reference", 5_000) {
            bounds(neighbour)?.takeIf { it.left < left }
        }
        assertTrue("No horizontal movement on $label", (bounds(label)?.right ?: 0) < target.right)
        assertTrue("$neighbour did not move left of $reference's old position", locate(neighbour).left < left)
        assertEquals(before, pulls.get())
    }

    private data class ObservedFactory(
        val delegate: OverscrollFactory,
        val record: (OverscrollEffect) -> Unit,
    ) : OverscrollFactory {
        override fun createOverscrollEffect() = delegate.createOverscrollEffect().also(record)
    }

    // Retain the platform effects, including the horizontal chip strip's
    // stretch, so the next touch waits for their actual release.
    @Composable
    private fun ObservedHeader(content: @Composable () -> Unit) {
        val factory = LocalOverscrollFactory.current
        val observed = remember(factory) {
            factory?.let { ObservedFactory(it, edges::add) }
        }
        CompositionLocalProvider(LocalOverscrollFactory provides observed) {
            Box(Modifier.safeDrawingPadding()) { content() }
        }
    }

    @Test
    fun gesturesBelowTheTopBar() {
        assumeDisposableInstall()
        fun rows(prefix: String) = List(30) {
            AppBetaOverview(InstalledAppInfo("example.app$it", "$prefix $it", "1", 1L, null, false, true, 0L))
        }
        // Force horizontal overflow even on a wide test phone.
        val count = 123456789
        fun tab(label: Int) = context.getString(R.string.tab_with_count, context.getString(label), count)
        val firstTab = tab(R.string.tab_all)
        val state = mutableStateOf(
            AppListUiState(
                apps = rows("List"), openBetas = rows("Rail"),
                counts = AppListTab.entries.associateWith { count },
            ),
        )
        val clicks = AtomicInteger()
        val activity = instrumentation.startActivitySync(
            Intent(context, MainActivity::class.java).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK),
        ) as MainActivity
        withFixture({ instrumentation.finishFixture(activity) }) {
            host = activity
            instrumentation.runOnMainSync {
                activity.setContent {
                    val refreshing = state.value.isUserRefreshing
                    LaunchedEffect(refreshing) {
                        if (refreshing) {
                            // Let the indicator receive the active state for a frame.
                            withFrameNanos { }
                            state.value = state.value.copy(isUserRefreshing = false)
                            refreshes.incrementAndGet()
                        }
                    }
                    ObservedHeader {
                        AppListContent(
                            uiState = state.value, scanState = ScanUiState(),
                            onAppClick = { clicks.incrementAndGet() }, onFiltersChange = {
                                state.value = state.value.copy(filters = it)
                                clicks.incrementAndGet()
                            },
                            onSelectTab = { clicks.incrementAndGet() },
                            onSignInClick = {}, onRetry = {},
                            pullState = pullState,
                            onPullRefresh = {
                                pulls.incrementAndGet()
                                state.value = state.value.copy(isUserRefreshing = true)
                            },
                            onCancelScan = {},
                        )
                    }
                }
            }
            instrumentation.hideKeyboard(activity)
            pull("Rail 0")
            pull(firstTab)
            pull("Rail 0", gap = true)
            pull("List 0")
            assertEquals(0, clicks.get())
            tap("Rail 0")
            tap(firstTab)
            assertEquals(2, clicks.get())
            // Rail 3 may start outside the window. It must pass Rail 2's old position.
            sideways("Rail 0", "Rail 3", reference = "Rail 2")
            sideways(firstTab, tab(R.string.tab_not_joined))

            val row = locate("List 2")
            val top = locate("List 5").top
            gesture(width / 2, row.centerY(), dy = (-150 * density).toInt())
            awaitValue("List did not scroll past its first row", 5_000) {
                val visible = host.labelBounds()
                Unit.takeIf { "List 0" !in visible && (visible["List 5"]?.top ?: top) < top }
            }
            assertTrue(bounds("List 0") == null)
            assertTrue("List 5 did not move up", locate("List 5").top < top)
            assertEquals(4, pulls.get())

            instrumentation.runOnMainSync { state.value = AppListUiState() }
            pull(context.getString(emptyStateRes(AppListTab.AVAILABLE, AppFilters())))
            instrumentation.runOnMainSync { state.value = AppListUiState(isLoading = true, hasError = true) }
            locate(context.getString(R.string.error_scan))
            instrumentation.runOnMainSync { state.value = state.value.copy(isLoading = false) }
            locate(context.getString(emptyStateRes(AppListTab.AVAILABLE, AppFilters())))
            locate(context.getString(R.string.error_scan))
            val system = context.getString(R.string.filter_only_system)
            val chip = listOf(R.string.tab_all, R.string.tab_not_joined, R.string.tab_joined,
                R.string.tab_no_beta).firstNotNullOfOrNull {
                bounds(context.getString(R.string.tab_with_count, context.getString(it), 0))
            } ?: locate(system)
            repeat(4) { gesture(width * 3 / 4, chip.centerY(), dx = -width / 2) }
            pull(system)
            fun toggle(expected: Boolean) {
                val before = clicks.get()
                tap(system)
                host.awaitStable("System filter expected=$expected after $lastTouch", {
                    "onlySystem=${state.value.filters.onlySystem}, clicks=${clicks.get()} (was $before), " +
                        diagnostics()
                }) {
                    bounds(system)?.takeIf {
                        clicks.get() == before + 1 && state.value.filters.onlySystem == expected
                    }
                }
                assertEquals(lastTouch, before + 1, clicks.get())
                assertEquals(lastTouch, expected, state.value.filters.onlySystem)
            }
            toggle(true)
            toggle(false)
            assertEquals(4, clicks.get())
        }
    }
}
