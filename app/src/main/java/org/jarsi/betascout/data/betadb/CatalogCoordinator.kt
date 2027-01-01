package org.jarsi.betascout.data.betadb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.async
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

    suspend fun refresh() {
        request().await().getOrThrow()
    }

    @Synchronized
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
