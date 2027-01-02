package org.jarsi.betascout.ui.account

import kotlinx.coroutines.ensureActive
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.work.ExistingWorkPolicy
import androidx.work.WorkManager
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jarsi.betascout.data.settings.ReloginNoticeState
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.domain.SignOutUseCase
import org.jarsi.betascout.localFailureText
import org.jarsi.betascout.work.BetaScanScheduler

internal enum class LoginOrigin { SETTINGS, INTRODUCTION }

internal suspend fun LoginOrigin.saveCaptured(
    email: String,
    cookie: String,
    save: suspend (String, String, Boolean) -> Long,
    incrementalScan: (Long) -> Unit,
): Long {
    val generation = save(email, cookie, this == LoginOrigin.INTRODUCTION)
    if (this == LoginOrigin.SETTINGS) incrementalScan(generation)
    return generation
}

/** Session-only state: scanning lives in [org.jarsi.betascout.ui.scan.ScanStatusViewModel]. */
data class AccountUiState(
    val signedIn: Boolean = false,
    val email: String = "",
    val showLogin: Boolean = false,
    /** A sign-in or sign-out is being persisted. */
    val busy: Boolean = false,
    val sessionGeneration: Long? = null,
    val signOutFailed: Boolean = false,
    val error: String? = null,
)

/**
 * Whether a tap on the "sign in again" notification opens the sign-in page.
 * [standing] is where the stored session stands, null if that could not be
 * read. Only for a user the store says is signed out, expired or not: a read
 * that failed is not that. The session may be perfectly good, and a sign-in
 * page opened over it could store the WebView's cookies as a new sign-in and
 * start a scan. And never while a sign-out is still clearing those cookies
 * ([busy]): a page opened then could capture the old ones.
 */
internal fun opensSignInPage(standing: SessionStanding?, busy: Boolean): Boolean =
    standing != null && standing != SessionStanding.SIGNED_IN && !busy

@HiltViewModel
class AccountViewModel @Inject constructor(
    private val settings: SettingsRepository,
    private val workManager: WorkManager,
    private val signOutUseCase: SignOutUseCase,
) : ViewModel() {

    private val _state = MutableStateFlow(AccountUiState())
    val state = _state.asStateFlow()

    val useDynamicColor: StateFlow<Boolean> = settings.useDynamicColor
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)

    /** Starts true so the one-time prompt only appears once DataStore confirms
     *  it has never been answered — no flash on screen entry. */
    val sharePromptShown: StateFlow<Boolean> = settings.sharePromptShown
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), true)

    fun dismissSharePrompt() {
        viewModelScope.launch { settings.setSharePromptShown() }
    }

    private var confirmed: ReloginNoticeState? = null

    init {
        viewModelScope.launch {
            // playSession can briefly emit null on failed reads. Only a
            // confirmed change of sign-in invalidates the cleanup failure.
            settings.reloginNoticeStates.collect { now ->
                _state.update { it.sessionChanged(confirmed, now) }
                confirmed = now
            }
        }
        // The plaintext-session migration runs at app startup (BetaScoutApp); this
        // only reflects the stored session into the UI.
        viewModelScope.launch {
            settings.playSession.collect { session ->
                _state.update {
                    it.copy(
                        signedIn = session != null,
                        email = session?.accountEmail ?: it.email,
                    )
                }
            }
        }
    }

    fun startLogin() = _state.update { it.startingLogin() }

    /** Entry point for the "sign in again" notification. The notification can
     *  outlive the problem it reports — the user may have signed in from the app
     *  since — so where the stored session stands is read first;
     *  [AccountUiState.signedIn] is not usable for this because it starts false
     *  until DataStore answers. Read without decrypting anything, and so that
     *  "could not be read" is not taken for "signed out" (see
     *  [opensSignInPage]). */
    suspend fun startLoginIfSignedOut() {
        if (_state.value.showLogin) return
        val standing = settings.readSessionStanding()
        kotlinx.coroutines.currentCoroutineContext().ensureActive()
        if (opensSignInPage(standing, busy = _state.value.busy)) startLogin()
    }

    fun cancelLogin() = _state.update { it.copy(showLogin = false) }

    /** Called by the login WebView once it captures the account email and session cookies. */
    fun onLoginCaptured(email: String, cookieHeader: String) {
        if (!_state.value.showLogin) return
        _state.update { it.copy(showLogin = false, busy = true, error = null, signOutFailed = false) }
        viewModelScope.launch {
            val saved = runCatching {
                LoginOrigin.SETTINGS.saveCaptured(email, cookieHeader, settings::savePlaySession) { generation ->
                    BetaScanScheduler.scanNow(workManager, ExistingWorkPolicy.REPLACE, sessionGeneration = generation)
                }
            }
            if (saved.isFailure) {
                _state.update {
                    it.copy(
                        busy = false,
                        error = saved.exceptionOrNull()?.message ?: "session_save_failed",
                    )
                }
                return@launch
            }
            _state.update { it.copy(busy = false, signOutFailed = false) }
        }
    }

    fun setUseDynamicColor(enabled: Boolean) {
        viewModelScope.launch { settings.setUseDynamicColor(enabled) }
    }

    fun signOut() {
        if (_state.value.busy) return
        val owner = confirmed
        _state.update { it.copy(busy = true, signOutFailed = false, error = null) }
        viewModelScope.launch {
            try {
                signOutUseCase.signOut()
                _state.value = AccountUiState()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("BetaScout", "Sign-out failed: " + localFailureText(e))
                _state.update {
                    val failed = it.copy(busy = false, signOutFailed = true)
                    confirmed?.let { now -> failed.sessionChanged(owner, now) } ?: failed
                }
            }
        }
    }
}

internal fun AccountUiState.startingLogin() = copy(showLogin = true, error = null, signOutFailed = false)

internal fun AccountUiState.sessionChanged(old: ReloginNoticeState?, new: ReloginNoticeState) = copy(
    sessionGeneration = new.generation,
    signOutFailed = signOutFailed && (old == null ||
        (old.standing == new.standing && old.generation == new.generation)),
)
