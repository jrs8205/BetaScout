package org.jarsi.betascout

import androidx.compose.foundation.OverscrollEffect
import androidx.compose.foundation.gestures.ScrollableState
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.InspectableValue

// Read the actual states exposed by the scroll modifiers. A stationary
// viewport can still intercept DOWN until the scroll mutation finishes.
internal class ScrollMotion(modifiers: List<Modifier>) {
    private val states: List<ScrollableState>
    private val effects: List<OverscrollEffect>

    init {
        val values = modifiers.filterIsInstance<InspectableValue>()
            .flatMap { it.inspectableElements }.map { it.value }
        states = values.filterIsInstance<ScrollableState>()
        effects = values.filterIsInstance<OverscrollEffect>()
        check(states.isNotEmpty()) { "No ScrollableState on scroll target: $modifiers" }
    }

    private val scrolling get() = states.any { it.isScrollInProgress }
    private val overscrolling get() = effects.any { it.isInProgress }

    fun <T : Any> atRest(value: T): T? = value.takeUnless { scrolling || overscrolling }

    fun assertAtRest(operation: String) {
        check(!scrolling && !overscrolling) {
            "$operation while scrolling=$scrolling, overscrolling=$overscrolling, states=$states"
        }
    }
}
