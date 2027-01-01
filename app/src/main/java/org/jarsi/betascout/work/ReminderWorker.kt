package org.jarsi.betascout.work

import android.content.Context
import androidx.hilt.work.HiltWorker
import androidx.work.CoroutineWorker
import androidx.work.WorkerParameters
import dagger.assisted.Assisted
import dagger.assisted.AssistedInject
import org.jarsi.betascout.domain.AppRepository
import org.jarsi.betascout.domain.BetaLinkBuilder
import org.jarsi.betascout.domain.ReminderPolicy

/**
 * Periodic worker: reminds the user to re-check the beta status of watched apps.
 * Fully offline — all decisions come from local data via ReminderPolicy.
 */
@HiltWorker
class ReminderWorker @AssistedInject constructor(
    @Assisted appContext: Context,
    @Assisted params: WorkerParameters,
    private val repository: AppRepository,
) : CoroutineWorker(appContext, params) {

    override suspend fun doWork(): Result {
        val notifier = ReminderNotifier(applicationContext)
        val delivered = deliverReminders(repository, System::currentTimeMillis, notifier::canNotify) { pkg, label, url ->
            notifier.showReminder(packageName = pkg, appLabel = label, testingUrl = url)
        }
        return if (delivered) Result.success() else Result.retry()
    }
}

internal suspend fun deliverReminders(
    repository: AppRepository,
    now: () -> Long,
    canNotify: () -> Boolean,
    show: (String, String, String) -> Unit,
): Boolean {
    if (repository.refreshApps().isFailure) return false
    val rows = reminderRows(repository.getApps())
    val due = ReminderPolicy.dueForReminder(rows.mapNotNull { it.userStatus }, now())
    val byPackage = rows.associateBy { it.app.packageName }
    val notified = due.mapNotNull { status ->
        val pkg = status.packageName
        val row = byPackage[pkg] ?: return@mapNotNull null
        show(pkg, row.app.label, row.betaProgram?.testingUrl ?: BetaLinkBuilder.testingUrl(pkg))
        pkg
    }
    if (notified.isNotEmpty() && canNotify()) repository.markReminded(notified)
    return true
}

internal fun reminderRows(rows: List<org.jarsi.betascout.domain.AppBetaOverview>) =
    rows.filter { it.installation != null }
