package org.jarsi.betascout.data.betadb

import java.io.IOException
import kotlinx.coroutines.*
import kotlinx.coroutines.test.*
import org.junit.Assert.*
import org.junit.Test

class CatalogCoordinatorTest {
    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun demandJoinsThroughTheEndOfAWriteAndOutlivesAllObservers() = runTest {
        val fetch = CompletableDeferred<Unit>()
        val write = CompletableDeferred<Unit>()
        var starts = 0
        var applied = 0
        val owner = CatalogCoordinator(backgroundScope) {
            starts++
            fetch.await()
            write.await()
            applied++
            CatalogStatus.READY
        }
        runCurrent()
        assertEquals(0, starts)
        val first = launch { owner.refresh() }
        runCurrent()
        first.cancelAndJoin()
        val second = launch { owner.refresh() }
        fetch.complete(Unit)
        runCurrent()
        val third = launch { owner.refresh() }
        runCurrent()
        second.cancelAndJoin()
        third.cancelAndJoin()
        val drain = launch { owner.awaitCurrentRefresh() }
        runCurrent()
        assertTrue(drain.isActive)
        write.complete(Unit)
        runCurrent()
        assertTrue(drain.isCompleted)
        owner.awaitCurrentRefresh()
        assertEquals(1, starts)
        assertEquals(1, applied)
    }

    @OptIn(ExperimentalCoroutinesApi::class)
    @Test fun joinedFailureIsRetriedOnlyByLaterDemand() = runTest {
        val stop = CompletableDeferred<Unit>()
        var calls = 0
        val owner = CatalogCoordinator(backgroundScope) {
            calls++
            stop.await()
            if (calls == 1) throw IOException()
            CatalogStatus.OFFLINE
        }
        val results = List(3) { async { runCatching { owner.refresh() } } }
        runCurrent()
        stop.complete(Unit)
        results.forEach { assertTrue(it.await().exceptionOrNull() is IOException) }
        assertEquals(1, calls)
        owner.refresh()
        assertEquals(2, calls)
    }
}
