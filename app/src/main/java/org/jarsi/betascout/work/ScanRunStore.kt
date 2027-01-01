package org.jarsi.betascout.work

import java.util.UUID
import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.jarsi.betascout.domain.*

class ScanAttempt(
    val workId: UUID,
    val generation: Long,
    val manual: Boolean,
    val full: Boolean,
    var visibleAtAdmission: Boolean = true,
) {
    val token = UUID.randomUUID().toString()
    private val state = MutableStateFlow(ScanFrame())
    val frame = state.asStateFlow()
    private var cancelAction: (() -> Unit)? = null
    private val transitions = mutableListOf<StatusTransition>()

    @Synchronized
    fun installCancel(action: () -> Unit) {
        cancelAction = action
    }

    @Synchronized
    internal fun accept(event: ScanEvent, nowMs: Long) {
        if (state.value.end != null) return
        if (event is ScanEvent.Page) event.transition?.let { transitions += it }
        state.value = state.value.next(event, nowMs)
    }

    @Synchronized
    fun finish(end: ScanEnd, nowMs: Long = android.os.SystemClock.elapsedRealtime()) {
        cancelAction = null
        val last = state.value
        if (last.end != null) return
        val reason = if (last.cancelling && end == ScanEnd.INTERRUPTED) ScanEnd.CANCELLED else end
        state.value = last.copy(end = reason, cancelling = false, endedMs = nowMs)
    }

    @Synchronized
    internal fun redact() {
        cancelAction = null
        state.value = ScanFrame(end = ScanEnd.EXPIRED)
    }

    /** The shade cancels by work ID directly. Its durable report can precede
     * or follow unwinding. Never relabel an already completed scan. */
    @Synchronized
    fun confirmCancellation(id: UUID) {
        if (!manual || workId != id) return
        val last = state.value
        state.value = when (last.end) {
            null -> last.copy(cancelling = true)
            ScanEnd.INTERRUPTED -> last.copy(end = ScanEnd.CANCELLED)
            else -> last
        }
    }

    fun cancel(): Boolean {
        val action = synchronized(this) {
            val callback = cancelAction ?: return false
            if (!state.value.canCancel) return false
            state.value = state.value.copy(cancelling = true)
            callback
        }
        action()
        return true
    }

    /** Cancel only the page loop. The enclosing work still owns the recurring slot. */
    suspend fun <T> periodicPages(
        onStopped: suspend (List<StatusTransition>) -> Unit,
        pages: suspend () -> T,
    ): T? = coroutineScope {
        val loop = async(start = CoroutineStart.LAZY) { pages() }
        installCancel { loop.cancel() }
        try {
            val result = loop.await()
            if (!state.value.cancelling) return@coroutineScope result
        } catch (e: CancellationException) {
            currentCoroutineContext().ensureActive()
            if (!state.value.cancelling) throw e
        }
        finish(ScanEnd.CANCELLED)
        onStopped(transitions.toList())
        null
    }
}

/** Only an admitted run replaces the pointer. A destination keeps its own
 * reference so another admission never mutates its rows. */
@Singleton
class ScanRunStore @Inject constructor() {
    internal val taps = ScanTaps()
    private val current = MutableStateFlow<ScanAttempt?>(null)
    val latest = current.asStateFlow()
    private val requested = MutableStateFlow<ScanAttempt?>(null)
    val lastManual = requested.asStateFlow()

    fun discardOtherSessions(generation: Long?) {
        listOfNotNull(current.value, requested.value).distinct().forEach { run ->
            if (run.generation != generation) {
                taps.pending.compareAndSet(run.token, null)
                run.redact()
                current.compareAndSet(run, null)
                requested.compareAndSet(run, null)
            }
        }
    }

    fun active(token: String, generation: Long?): ScanAttempt? = latest.value?.takeIf {
        it.token == token && it.generation == generation && it.frame.value.end == null
    }

    fun publish(run: ScanAttempt, event: ScanEvent, nowMs: Long) {
        run.accept(event, nowMs)
        if (event == ScanEvent.Admitted) {
            current.value = run
            if (run.manual) requested.value = run
        }
    }
}
