package org.jarsi.betascout.data.betadb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow

/** Observers await the same attempt. Only the application owns its lifetime. */
class CatalogCoordinator(
    private val scope: CoroutineScope,
    private val load: suspend () -> CatalogStatus,
) {
    private val latest = MutableStateFlow<CatalogStatus?>(null)
    val status = latest.asStateFlow()
    private var active: Deferred<Result<Unit>>? = null

    private val admission = Mutex()

    /** Join the admitted refresh without creating demand after the last screen closes. */
    internal suspend fun awaitCurrentRefresh() {
        admission.withLock { active }?.join()
    }

    suspend fun refresh() {
        var attempt = admission.withLock { request() }
        while (true) {
            try {
                attempt.await().getOrThrow()
                return
            } catch (e: CancellationException) {
                currentCoroutineContext().ensureActive()
                // Follow the replacement even when it has already finished.
                // A failed save can leave the old attempt cancelled without
                // a successor. Release the list observer with a local error.
                attempt = admission.withLock {
                    checkNotNull(active?.takeUnless { it === attempt })
                }
            }
        }
    }

    suspend fun change(needed: suspend () -> Boolean, replace: suspend () -> Unit) {
        scope.async {
            try {
                admission.withLock {
                    if (!needed()) return@withLock
                    active?.cancelAndJoin()
                    latest.value = null
                    replace()
                    request()
                }
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Result.failure(e)
            }
        }.await().getOrThrow()
    }

    private fun request(): Deferred<Result<Unit>> {
        active?.takeUnless { it.isCompleted }?.let { return it }
        return scope.async {
            try {
                latest.value = load()
                Result.success(Unit)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                latest.value = CatalogStatus.OFFLINE
                Result.failure(e)
            }
        }.also { active = it }
    }
}
