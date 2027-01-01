package org.jarsi.betascout

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.overscroll
import androidx.compose.foundation.gestures.Orientation
import androidx.compose.foundation.gestures.scrollable
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.input.nestedscroll.NestedScrollSource
import androidx.compose.ui.unit.Velocity
import kotlinx.coroutines.test.runTest
import org.junit.Assert.*
import org.junit.Test

class ScrollMotionTest {
    private fun Modifier.motion() = ScrollMotion(foldIn(listOf<Modifier>()) { list, item -> list + item })

    @Test
    fun twoEqualPositionsDuringAScrollCannotReleaseTheNextPress() = runTest {
        val state = ScrollState(0)
        val motion = Modifier.verticalScroll(state).motion()
        state.scroll {
            scrollBy(30f)
            assertEquals(30, state.value)
            val first = motion.atRest(state.value)
            val second = motion.atRest(state.value)
            if (first != null && first == second) motion.assertAtRest("DOWN at $second")
            assertNull(first)
            assertNull(second)
        }
        assertEquals(30, motion.atRest(state.value))
        motion.assertAtRest("DOWN after release")
    }

    @Test
    fun edgeRetractionCanOutlastScrolling() {
        val edge = object : OverscrollEffect {
            override var isInProgress = true
            override val node = object : Modifier.Node() {}
            override fun applyToScroll(
                delta: Offset, source: NestedScrollSource, performScroll: (Offset) -> Offset,
            ) = performScroll(delta)
            override suspend fun applyToFling(velocity: Velocity, performFling: suspend (Velocity) -> Velocity) {
                performFling(velocity)
            }
        }
        val motion = Modifier.verticalScroll(ScrollState(0)).overscroll(edge).motion()
        assertNull(motion.atRest(0))
        assertThrows(IllegalStateException::class.java) { motion.assertAtRest("DOWN during stretch") }
        edge.isInProgress = false
        assertEquals(0, motion.atRest(0))
        motion.assertAtRest("DOWN after retraction")
    }

    @Test
    fun pressGuardRejectsAnActiveDragEvenWithoutMovement() = runTest {
        val state = ScrollState(0)
        val motion = Modifier.scrollable(state, Orientation.Vertical).motion()
        state.scroll {
            assertThrows(IllegalStateException::class.java) { motion.assertAtRest("DOWN") }
            assertNull(motion.atRest(state.value))
        }
        motion.assertAtRest("DOWN after drag")
    }
}
