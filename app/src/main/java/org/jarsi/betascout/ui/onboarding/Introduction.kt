package org.jarsi.betascout.ui.onboarding

import androidx.compose.ui.geometry.Offset
import java.io.IOException
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.takeWhile
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.ui.account.LoginOrigin
import org.jarsi.betascout.ui.account.saveCaptured

/** Nearby repeats across pages belong to the same sequence until a pause.
 * Never defer a click or suppress keyboard and accessibility actions. */
internal class StepTaps(touchSlop: Float, private val timeout: Long) {
    private val slop = touchSlop * 2f
    private var page = 0
    private var time = 0L
    private var at = Offset.Zero

    fun finished(step: Int, up: Long, position: Offset, blocked: Boolean = false) {
        // Keep the page that accepted the first tap, even as the last release moves.
        if (!blocked) page = step
        time = up
        at = position
    }

    fun repeated(step: Int, down: Long, position: Offset): Boolean =
        page != 0 && step != page && down - time in 0..timeout && (position - at).getDistance() <= slop
}

internal data class IntroductionState(
    val step: Int = 1,
    val permissionPending: Boolean = false,
    val login: Boolean = false,
    val busy: Boolean = false,
    val accountKnown: Boolean = false,
    val generation: Long? = null,
    val loginFailed: Boolean = false,
    val writeFailed: Boolean = false,
)

/** One instance per activity, including each independent share. Only completion is durable. */
internal class Introduction(
    private val settings: SettingsRepository,
    private val scope: CoroutineScope,
    private val save: suspend (String, String, Boolean) -> Long = settings::savePlaySession,
) {
    private val current = MutableStateFlow(IntroductionState())
    val state = current.asStateFlow()

    init {
        scope.launch {
            combine(settings.onboardingDone.distinctUntilChanged(), settings.reloginNoticeStates) { done, session -> done to session }
                .takeWhile { !it.first }.collect { (_, session) ->
                    val signedIn = session.standing == SessionStanding.SIGNED_IN
                    val generation = session.generation.takeIf { signedIn }
                    current.update {
                        val changed = it.step == 4 && it.generation != generation
                        it.copy(accountKnown = true, generation = generation, step = if (changed) 3 else it.step)
                    }
                }
        }
    }

    private fun move(from: Int, to: Int) {
        current.update {
            if (it.step != from || it.login || it.busy || it.permissionPending) it
            else it.copy(step = to, writeFailed = false, loginFailed = false)
        }
    }

    fun back() {
        val step = current.value.step
        if (step > 1) move(step, step - 1)
    }

    fun welcome() = move(1, 2)
    fun later() = move(2, 3)

    fun notifications(needsPermission: Boolean, launch: () -> Unit) {
        val shown = current.value
        if (shown.step != 2 || shown.permissionPending) return
        if (!needsPermission) return later()
        current.value = shown.copy(permissionPending = true)
        launch()
    }

    fun permissionResult(granted: Boolean, recheck: () -> Unit) {
        if (!current.value.permissionPending) return
        current.update { it.copy(step = 3, permissionPending = false) }
        if (granted) recheck()
    }

    fun signInOrContinue() {
        val shown = current.value
        if (shown.step != 3 || !shown.accountKnown || shown.busy || shown.login) return
        if (shown.generation != null) move(3, 4)
        else current.value = shown.copy(login = true, loginFailed = false, writeFailed = false)
    }

    fun cancelLogin() = current.update { it.copy(login = false) }

    fun captured(email: String, cookie: String) {
        if (!current.value.login) return
        current.update { it.copy(login = false, busy = true) }
        scope.launch {
            try {
                val generation = LoginOrigin.INTRODUCTION.saveCaptured(email, cookie, save) {
                    error("Only an explicit first scan can start work")
                }
                current.update { it.copy(step = 4, generation = generation, busy = false) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                current.update { it.copy(busy = false, loginFailed = true) }
            }
        }
    }

    fun finish(scan: ((Long) -> Unit)? = null) {
        val shown = current.value
        if (shown.step < 3 || shown.login || shown.busy) return
        val owner = if (scan == null) null else shown.generation?.takeIf { shown.step == 4 } ?: return
        current.value = shown.copy(busy = true, writeFailed = false)
        scope.launch {
            withContext(NonCancellable) {
                val won = try {
                    settings.finishIntroduction(owner)
                } catch (_: IOException) {
                    current.update { it.copy(busy = false, writeFailed = true) }
                    return@withContext
                }
                if (!won) current.update { it.copy(step = 3, busy = false) }
                else if (owner != null) scan?.invoke(owner)
            }
        }
    }
}
