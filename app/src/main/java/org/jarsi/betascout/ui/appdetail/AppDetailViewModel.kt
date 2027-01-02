package org.jarsi.betascout.ui.appdetail

import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import java.io.IOException
import javax.inject.Inject
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.onStart
import org.jarsi.betascout.domain.BetaEvent
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.flow.map
import org.jarsi.betascout.domain.UserBetaStatusInfo
import org.jarsi.betascout.data.settings.SessionRead
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.domain.DataError
import org.jarsi.betascout.domain.UserBetaState

/** Why a single-app status re-check did not produce a fresh status. */
enum class CheckStatusError { SCAN_IN_PROGRESS, SCAN_BLOCKED, FAILED }

/** Maps a re-check failure to what the detail screen should say, or null when
 *  another surface (the sign-in prompt) already explains the situation. */
internal fun checkStatusErrorOf(error: Throwable): CheckStatusError? = when (error) {
    is DataError.NeedsLogin -> null
    // The account changed under the re-check; the screen already shows the
    // current account's data and the stored session must stay untouched.
    is DataError.StaleSession -> null
    is DataError.ScanInProgress -> CheckStatusError.SCAN_IN_PROGRESS
    is DataError.ScanBlocked -> CheckStatusError.SCAN_BLOCKED
    else -> CheckStatusError.FAILED
}

data class AppDetailUiState(
    val isLoading: Boolean = false,
    val overview: AppBetaOverview? = null,
    val signedIn: Boolean = false,
    val history: List<BetaEvent> = emptyList(),
    val ownerGeneration: Long? = null,
    val watchFailed: Boolean = false,
    /** A single-app status re-check is in flight (automatic or user-started). */
    val checkingStatus: Boolean = false,
    /** Set when the last re-check could not refresh the status; the screen must
     *  say so instead of silently keeping the stale membership on display. */
    val checkError: CheckStatusError? = null,
) {
    val extraFeedback get() = overview?.checkFeedback?.takeIf { !checkingStatus && checkError == null }
}

@HiltViewModel
class AppDetailViewModel @Inject constructor(
    savedStateHandle: SavedStateHandle,
    private val repository: AppRepository,
    private val settings: SettingsRepository,
) : ViewModel() {

    val packageName: String = checkNotNull(savedStateHandle["packageName"])

    private data class WatchEdit(
        val enabled: Boolean, val days: Int?, val leaving: AppBetaOverview?, val committed: Boolean = false,
    )
    private val watchWrites = Mutex()
    private val editing = MutableStateFlow<WatchEdit?>(null)
    private val watchError = MutableStateFlow(false)
    val stopped = MutableStateFlow(false)
    private val checking = MutableStateFlow(false)
    private val checkError = MutableStateFlow<CheckStatusError?>(null)

    /** Set when the user opens the beta page: they may join or leave there, so the
     *  status is re-checked once the screen resumes. */
    private var recheckOnResume = false

    private data class AccountFacts(val key: String?, val generation: Long?, val events: List<BetaEvent>)

    @OptIn(kotlinx.coroutines.ExperimentalCoroutinesApi::class)
    private val account = settings.playSession.distinctUntilChanged().flatMapLatest { session ->
        val empty = AccountFacts(session?.accountKey, session?.generation, emptyList())
        if (session == null) flowOf(empty) else repository.history(session.accountKey, packageName)
            .map { empty.copy(events = it) }.onStart { emit(empty) }
    }

    // Keep the content mounted across lifecycle stops. Only account facts switch with a sign-in.
    val uiState: StateFlow<AppDetailUiState> = combine(
        repository.observeApps(), account, checking, checkError, combine(watchError, editing, ::Pair),
    ) { rows, facts, checkingNow, error, (watchFailed, edit) ->
        val row = edit?.leaving ?: rows.find { it.app.packageName == packageName }
        val stored = row?.userStatus
        // Room can invalidate before or after the write returns. Only release the
        // optimistic value once both the commit and the matching row are visible.
        if (edit != null && edit.committed && edit.leaving == null &&
            stored?.watching == edit.enabled && (edit.days == null || stored.reminderIntervalDays == edit.days)) {
            editing.compareAndSet(edit, null)
        }
        val user = if (edit == null || edit.leaving != null) stored else (stored ?: UserBetaStatusInfo(packageName)).copy(
            watching = edit.enabled,
            reminderIntervalDays = edit.days ?: stored?.reminderIntervalDays ?: 7,
        )
        AppDetailUiState(
            overview = row?.copy(userStatus = user, observation = row.observation?.takeIf { it.accountKey == facts.key }),
            signedIn = facts.key != null,
            history = facts.events,
            ownerGeneration = facts.generation,
            checkingStatus = checkingNow,
            checkError = error,
            watchFailed = watchFailed,
        )
    }.stateIn(viewModelScope, SharingStarted.Eagerly, AppDetailUiState(isLoading = true))

    fun onBetaPageOpened() {
        recheckOnResume = true
    }

    fun onResumed() {
        viewModelScope.launch { repository.refreshApps() }
        if (!recheckOnResume) return
        recheckOnResume = false
        checkStatusNow()
    }

    /** Re-checks only this app, bypassing the scan TTL — the membership shown must
     *  reflect a join made moments ago, without waiting for the next full scan. */
    fun checkStatusNow() {
        if (checking.value) return
        checking.value = true
        checkError.value = null
        viewModelScope.launch {
            try {
                val session = when (val read = settings.readPlaySession()) {
                    is SessionRead.Present -> read.session
                    SessionRead.None -> return@launch
                    SessionRead.Unreadable -> {
                        checkError.value = CheckStatusError.FAILED
                        return@launch
                    }
                }
                repository.refreshSingleBetaStatus(session, packageName).onFailure { error ->
                    // Another sign-in may have arrived after the fetch. Expire only its original session.
                    if (error is DataError.NeedsLogin) settings.expirePlaySession(session)
                    checkError.value = checkStatusErrorOf(error)
                }
            } catch (e: IOException) {
                checkError.value = CheckStatusError.FAILED
            } finally {
                checking.value = false
            }
        }
    }

    fun setUserState(state: UserBetaState) {
        viewModelScope.launch { repository.setUserState(packageName, state) }
    }

    fun setWatching(watching: Boolean, reminderIntervalDays: Int? = null) {
        val leaving = uiState.value.overview?.takeIf { !watching && it.installation == null }
        val previous = editing.value
        if (previous?.leaving != null) return
        val edit = WatchEdit(watching, reminderIntervalDays ?: previous?.days, leaving)
        if (edit == previous) return
        editing.value = edit
        watchError.value = false
        viewModelScope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Admission happens synchronously. Finish this one local action even on immediate Back.
            withContext(NonCancellable) {
                watchWrites.withLock {
                    // A more recent choice owns the UI, even if an older write failed.
                    if (editing.value !== edit) return@withLock
                    val result = repository.setWatching(packageName, watching, edit.days)
                    if (editing.value !== edit) return@withLock
                    watchError.value = result.isFailure
                    when {
                        result.isFailure -> editing.value = null
                        leaving != null -> stopped.value = true
                        else -> editing.value = edit.copy(committed = true)
                    }
                }
            }
        }
    }

    fun saveNote(note: String) {
        viewModelScope.launch { repository.setUserNote(packageName, note.ifBlank { null }) }
    }

    fun markCheckedNow() {
        viewModelScope.launch { repository.markCheckedNow(packageName) }
    }
}
