package org.jarsi.betascout

import android.app.Activity
import android.app.Instrumentation
import android.graphics.Rect
import android.os.Handler
import android.os.Looper
import android.os.SystemClock
import android.view.InputDevice
import android.view.MotionEvent
import android.view.View
import android.view.ViewGroup
import androidx.compose.foundation.OverscrollEffect
import androidx.compose.ui.ExperimentalComposeUiApi
import androidx.compose.ui.platform.ViewRootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import java.util.concurrent.CountDownLatch
import java.util.concurrent.FutureTask
import java.util.concurrent.TimeUnit
import java.util.concurrent.TimeoutException
import org.junit.Assert.assertTrue

internal fun <T> readFixture(operation: String, read: () -> T): T {
    if (Looper.myLooper() == Looper.getMainLooper()) return read()
    val task = FutureTask<T> { read() }
    Handler(Looper.getMainLooper()).post(task)
    return try {
        task.get(5, TimeUnit.SECONDS)
    } catch (_: TimeoutException) {
        task.cancel(false)
        error("UI thread stalled during $operation")
    }
}

// Wait for frames, even if a spinner means the main queue never goes idle.
internal fun Activity.awaitDraw(operation: String, frames: Int = 2) {
    val signal = CountDownLatch(1)
    val decor = window.decorView
    fun frame(left: Int) {
        if (left == 0) signal.countDown() else decor.postOnAnimation { frame(left - 1) }
    }
    frame(frames)
    assertTrue("No frames after $operation", signal.await(5, TimeUnit.SECONDS))
}

// Two equal observations separated by rendering, with no delay once stable.
// null means the postcondition (such as actual scroll movement) is still missing.
internal fun <T : Any> Activity.awaitStable(
    reason: String, details: () -> String = { "" }, sample: () -> T?,
): T {
    val until = SystemClock.uptimeMillis() + 5_000
    var previous = sample()
    do {
        awaitDraw(reason)
        val current = sample()
        if (current != null && previous == current) return current
        previous = current
    } while (SystemClock.uptimeMillis() < until)
    error("$reason did not settle, last=$previous. ${details()}")
}

@OptIn(ExperimentalComposeUiApi::class)
private fun Activity.targets(unmerged: Boolean = false): List<SemanticsNode> {
    val result = mutableListOf<SemanticsNode>()
    fun visit(node: SemanticsNode) {
        if (!node.layoutInfo.isAttached || !node.layoutInfo.isPlaced) return
        if (!node.boundsInWindow.isEmpty) result += node
        node.children.forEach(::visit)
    }
    fun visitView(view: View) {
        if (!view.isShown) return
        if (view is ViewRootForTest) {
            val owner = view.semanticsOwner
            visit(if (unmerged) owner.unmergedRootSemanticsNode else owner.rootSemanticsNode)
        } else if (view is ViewGroup) for (i in 0 until view.childCount) visitView(view.getChildAt(i))
    }
    visitView(window.decorView)
    return result
}

// Only resolve the requested label. Repeated badges elsewhere are normal.
internal class LabelBounds {
    private val candidates = mutableMapOf<String, MutableList<Rect>>()

    fun record(names: List<String>, rect: Rect) {
        for (name in names.distinct()) candidates.getOrPut(name) { mutableListOf() }.add(rect)
    }

    operator fun get(label: String): Rect? {
        val matches = candidates[label].orEmpty()
        check(matches.size <= 1) { "Ambiguous '$label', candidates=$matches" }
        return matches.singleOrNull()
    }

    operator fun contains(label: String) = get(label) != null
    fun getValue(label: String) = checkNotNull(get(label)) { "Missing '$label'" }
    override fun toString() = candidates.toString()
}

// Read merged targets, including the clickable padding around each label.
internal fun Activity.labelBounds(topHalf: Boolean = false): LabelBounds = readFixture("reading gesture targets") {
    val labels = LabelBounds()
    for (node in targets()) {
        val box = node.boundsInWindow
        val rect = Rect(box.left.toInt(), box.top.toInt(), box.right.toInt(), box.bottom.toInt())
        if (rect.isEmpty || (topHalf && rect.centerY() >= window.decorView.height / 2)) continue
        val config = node.config
        val names = config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } +
            config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
        labels.record(names, rect)
    }
    labels
}

internal fun SemanticsNode.scrollMotion() =
    ScrollMotion(layoutInfo.getModifierInfo().map { it.modifier })

// Include the fixed header's vertical drag source (ScrollBy without an axis).
private fun Activity.scrollTargets() = targets(unmerged = true).filter { SemanticsActions.ScrollBy in it.config }

// horizontalScroll can create its effect from the local factory inside the
// modifier node. The pull fixture also observes those effects directly.
private fun List<OverscrollEffect>.hasActiveEdge() = any { it.node.node.isAttached && it.isInProgress }

internal fun Activity.awaitScrollRest(reason: String, edges: List<OverscrollEffect> = emptyList()) {
    awaitStable(reason, { labelBounds().toString() }) {
        readFixture(reason) {
            if (edges.hasActiveEdge()) return@readFixture null
            scrollTargets().map { node ->
                val position = listOfNotNull(
                    node.config.getOrNull(SemanticsProperties.VerticalScrollAxisRange)?.value?.invoke(),
                    node.config.getOrNull(SemanticsProperties.HorizontalScrollAxisRange)?.value?.invoke(),
                )
                node.id to (node.scrollMotion().atRest(position) ?: return@readFixture null)
            }
        }
    }
}

internal fun Activity.scrollPage(forward: Boolean, horizontal: Boolean = false) {
    val position: () -> Float? = readFixture("scrolling a page") {
        for (node in scrollTargets()) {
            val key = if (horizontal) SemanticsProperties.HorizontalScrollAxisRange
                else SemanticsProperties.VerticalScrollAxisRange
            val axis = node.config.getOrNull(key) ?: continue
            val scroll = node.config.getOrNull(SemanticsActions.ScrollBy)?.action ?: continue
            val start = axis.value()
            if (if (forward) start >= axis.maxValue() else start <= 0f) continue
            val step = if (horizontal) node.boundsInWindow.width / 2 else node.boundsInWindow.height
            val distance = if (forward) step else -step
            val motion = node.scrollMotion()
            if (if (horizontal) scroll(distance, 0f) else scroll(0f, distance)) {
                return@readFixture { motion.atRest(axis.value())?.takeIf { it != start } }
            }
        }
        error("No scroll action (horizontal=$horizontal, forward=$forward)")
    }
    awaitStable("Page movement forward=$forward", { labelBounds().toString() }) {
        readFixture("checking page position", position)
    }
}

internal fun Instrumentation.gestureOn(
    activity: Activity, x: Int, y: Int, dx: Int = 0, dy: Int = 0,
    edges: List<OverscrollEffect> = emptyList(),
) {
    val automation = uiAutomation
    // Independent of the waits. Do not send DOWN to stop an unfinished scroll.
    readFixture("checking DOWN at $x,$y") {
        check(!edges.hasActiveEdge()) { "DOWN at $x,$y during edge retraction" }
        for (node in activity.scrollTargets()) {
            node.scrollMotion().assertAtRest("DOWN at $x,$y, node ${node.id} ${node.boundsInWindow}")
        }
    }
    val start = SystemClock.uptimeMillis()
    fun send(action: Int, fraction: Float) {
        val event = MotionEvent.obtain(
            start, SystemClock.uptimeMillis(), action, x + dx * fraction, y + dy * fraction, 0,
        )
        event.source = InputDevice.SOURCE_TOUCHSCREEN
        try {
            // Keep the gesture cadence independent of per-move dispatch latency.
            // UP waits for delivery of the ordered input stream.
            assertTrue("Touch injection failed at $x,$y delta=$dx,$dy", automation.injectInputEvent(event, action != MotionEvent.ACTION_MOVE))
        } finally {
            event.recycle()
        }
    }
    send(MotionEvent.ACTION_DOWN, 0f)
    if (dx != 0 || dy != 0) {
        for (i in 1..20) {
            activity.awaitDraw("drag at $x, $y", frames = 1)
            send(MotionEvent.ACTION_MOVE, i / 20f)
        }
        activity.awaitDraw("drag release")
    } else {
        // Give a tap a real press interval, even when DOWN is delivered immediately.
        SystemClock.sleep(60)
    }
    send(MotionEvent.ACTION_UP, 1f)
    activity.awaitDraw("gesture at $x, $y")
}
