package org.jarsi.betascout.ui.search

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import javax.inject.Inject
import kotlinx.coroutines.*
import kotlinx.coroutines.flow.*
import org.jarsi.betascout.R
import org.jarsi.betascout.data.betadb.CatalogIndex
import org.jarsi.betascout.data.settings.SessionRead
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.applist.StatusBadge
import org.jarsi.betascout.ui.applist.statusBadge
import org.jarsi.betascout.ui.applist.statusLineRes

internal data class Selection(
    val row: SearchRow,
    val installed: Boolean = false,
    val tracked: Boolean = false,
    val busy: Boolean = true,
    val message: Int? = null,
    val retry: Boolean = false,
    val status: Int? = null,
)

internal class Tracking(
    private val scope: CoroutineScope,
    private val repository: AppRepository,
    private val snapshots: Flow<CatalogIndex?>,
    private val read: suspend () -> SessionRead,
    private val expire: suspend (PlaySession) -> Unit,
    private val sessions: Flow<PlaySession?>,
) {
    val selection = MutableStateFlow<Selection?>(null)
    val invalid = MutableStateFlow(false)
    private var observer: Job? = null
    private var revision = 0
    private var selectedSession: PlaySession? = null

    fun dismiss() {
        selectedSession = null
        revision++
        observer?.cancel()
        selection.value = null
        invalid.value = false
    }

    fun select(item: SearchRow) {
        dismiss()
        val token = revision
        selection.value = Selection(item)
        observer = scope.launch {
            var initial = true
            var owner: PlaySession? = null
            try {
                val stored = repository.inspect(item.pkg)
                combine(repository.observeApps(), snapshots, sessions) { rows, catalog, session ->
                    val match = rows.firstOrNull { it.app.packageName == item.pkg }
                    val existing = match?.copy(observation = match.observation?.takeIf {
                        it.accountKey == session?.accountKey
                    })
                    val known = catalog?.programs?.get(item.pkg) ?: stored?.takeIf { catalog == null }
                    val details = catalog?.details?.get(item.pkg)
                    val row = item.copy(
                        name = existing?.app?.label ?: known?.appName ?: item.name,
                        developer = details?.developer ?: item.developer,
                        badge = if (existing != null) existing.statusBadge()
                            else if (known != null && known.knownStatus != KnownBetaStatus.NO_PROGRAM)
                                StatusBadge.BETA else item.badge,
                        day = details?.verifiedDay ?: item.day,
                    )
                    Triple(row, existing, session)
                }.collect { (row, existing, session) ->
                    if (token != revision) return@collect
                    if (!initial && owner != session && session != null) {
                        dismiss()
                        return@collect
                    }
                    if (!initial && owner != null && session == null) {
                        selection.update { it?.copy(message = R.string.account_relogin, retry = false) }
                    }
                    owner = session
                    selectedSession = session
                    selection.update { it?.copy(row = row, installed = existing?.installation != null,
                        tracked = existing?.trackId != null, status = existing?.statusLineRes(), busy = !initial && it.busy) }
                    initial = false
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                if (token == revision) selection.update { it?.copy(busy = false, message = R.string.tracking_failed) }
            }
        }
    }

    fun confirm() {
        val choice = selection.value ?: return
        if (choice.busy || choice.installed || choice.tracked && !choice.retry) return
        val pkg = choice.row.pkg
        val expectedSession = selectedSession
        val token = revision
        fun publish(change: (Selection) -> Selection) {
            if (token == revision) selection.update { it?.let(change) }
        }
        publish { it.copy(busy = true, message = null) }
        scope.launch(start = CoroutineStart.UNDISPATCHED) {
            // Keep the accepted operation alive across dismissal without keeping the observer alive.
            withContext(NonCancellable) { complete(choice, pkg, expectedSession, ::publish) }
        }
    }

    private suspend fun complete(
        choice: Selection,
        pkg: String,
        expectedSession: PlaySession?,
        publish: ((Selection) -> Selection) -> Unit,
    ) {
        if (!choice.retry) {
            when (repository.track(pkg, choice.row.name)) {
                AddResult.LIMIT -> return publish { it.copy(busy = false, message = R.string.track_limit) }
                AddResult.FAILED -> return publish { it.copy(busy = false, message = R.string.tracking_failed) }
                AddResult.INSTALLED -> return publish { it.copy(busy = false, installed = true) }
                AddResult.EXISTS -> return publish { it.copy(busy = false, tracked = true) }
                AddResult.ADDED -> publish { it.copy(tracked = true, message = R.string.detail_checking_status) }
            }
        }
        val message = try {
            when (val session = read()) {
                SessionRead.None -> null
                SessionRead.Unreadable -> R.string.detail_check_failed
                is SessionRead.Present -> {
                    if (session.session != expectedSession) {
                        publish { it.copy(busy = false, message = R.string.detail_check_failed, retry = true) }
                        return
                    }
                    val error = repository.refreshSingleBetaStatus(session.session, pkg).exceptionOrNull()
                    when (error) {
                        null -> null
                        is DataError.ScanInProgress -> R.string.account_scan_in_progress
                        is DataError.ScanBlocked -> R.string.account_scan_blocked
                        is DataError.NeedsLogin -> {
                            expire(session.session)
                            R.string.account_relogin
                        }
                        else -> R.string.detail_check_failed
                    }
                }
            }
        } catch (e: java.io.IOException) {
            R.string.detail_check_failed
        }
        publish { it.copy(busy = false, tracked = true, message = message,
            retry = message != null && message != R.string.account_relogin) }
    }
}

@HiltViewModel
internal class TrackingModel @Inject constructor(
    repository: AppRepository,
    service: org.jarsi.betascout.data.betadb.CatalogService,
    settings: SettingsRepository,
    @ApplicationContext context: Context,
) : ViewModel() {
    val own = context.packageName
    val tracking = Tracking(viewModelScope, repository, service.snapshots, settings::readPlaySession,
        { settings.expirePlaySession(it) }, settings.playSession)
}
