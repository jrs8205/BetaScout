package org.jarsi.betascout

import org.junit.Assert.*
import org.junit.Test

class IdleTest {
    @Test fun labelLookupRejectsAmbiguousTargetsEvenAtIdenticalBounds() {
        val rect = android.graphics.Rect(1, 2, 30, 40)
        val labels = LabelBounds()
        labels.record(listOf("Show", "Show"), rect)
        assertSame(rect, labels["Show"])
        labels.record(listOf("Show"), rect)
        labels.record(listOf("Cancel"), rect)
        assertSame(rect, labels["Cancel"])
        assertNull(labels["Missing"])
        val error = runCatching { labels["Show"] }.exceptionOrNull()
        assertTrue(error is IllegalStateException && error.message.orEmpty().contains("Show"))
    }

    @Test fun cleanupFailureIsSuppressedOnlyWhenTheTestFailed() {
        val assertion = AssertionError("test")
        val cleanup = IllegalStateException("cleanup")
        val failed = runCatching {
            withFixture({ throw cleanup }) { throw assertion }
        }.exceptionOrNull()
        assertSame(assertion, failed)
        assertSame(cleanup, assertion.suppressed.single())
        assertSame(cleanup, runCatching { withFixture({ throw cleanup }) { Unit } }.exceptionOrNull())
    }
}
