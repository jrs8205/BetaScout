package org.jarsi.betascout.work

import javax.inject.Inject
import javax.inject.Singleton
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.retryWhen
import org.jarsi.betascout.localFailureText
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import org.jarsi.betascout.data.db.BetaProgramDao
import org.jarsi.betascout.data.db.UserBetaStatusDao
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.domain.ScanView
import org.jarsi.betascout.domain.project

/** Keep catalog and manual changes live even on a finished screen. Build indexes
 * on table emissions, never by querying the database on each page. */
@Singleton
class ScanViews @Inject constructor(
    settings: SettingsRepository,
    users: UserBetaStatusDao,
    programs: BetaProgramDao,
) {
    private val owner = settings.playSession.map { it?.generation }.distinctUntilChanged()
    private val marks = users.observeAll().map { rows -> rows.associate { it.packageName to it.state } }
    private val catalog = programs.observeAll().map { rows -> rows.associate { it.packageName to it.knownStatus } }

    fun observe(run: ScanAttempt): Flow<ScanView?> =
        combine(run.frame, owner, marks, catalog) { frame, generation, manual, known ->
            if (run.generation == generation) frame.project(manual, known) else null
        }.retryWhen { cause, _ ->
            if (cause !is Exception || cause is kotlinx.coroutines.CancellationException) return@retryWhen false
            android.util.Log.w("BetaScout", "scan projection unavailable: " + localFailureText(cause))
            emit(null)
            delay(1_000)
            true
        }.distinctUntilChanged().flowOn(Dispatchers.Default)
}
