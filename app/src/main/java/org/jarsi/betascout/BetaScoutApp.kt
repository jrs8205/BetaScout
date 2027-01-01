package org.jarsi.betascout

import android.app.Activity
import android.app.Application
import android.os.Bundle
import androidx.hilt.work.HiltWorkerFactory
import androidx.work.Configuration
import dagger.hilt.android.HiltAndroidApp
import javax.inject.Inject
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.data.betadb.CatalogService
import org.jarsi.betascout.data.settings.pauseBeforeStoreRetry
import org.jarsi.betascout.work.BetaScanScheduler
import org.jarsi.betascout.work.ReloginNotice
import org.jarsi.betascout.work.ReminderScheduler

// Lifecycle callbacks run on the main thread. A scan samples the count from a worker thread.
internal class StartedActivities(private val now: () -> Long = android.os.SystemClock::elapsedRealtime) {
    @Volatile private var count = 0
    @Volatile private var replacingUntil = 0L
    val visible: Boolean get() = count > 0 || now() < replacingUntil

    fun start() {
        // A worker that already read zero may still need the deadline.
        count++
    }

    fun stop(changingConfigurations: Boolean = false) {
        // Only bridge recreation of the last screen. Never delay a normal
        // background transition or assume the replacement will always start.
        replacingUntil = if (changingConfigurations && count == 1) now() + 700L else 0L
        count--
    }
}

@HiltAndroidApp
class BetaScoutApp : Application(), Configuration.Provider {

    @Inject
    lateinit var workerFactory: HiltWorkerFactory

    @Inject
    lateinit var settings: SettingsRepository

    @Inject
    lateinit var catalog: CatalogService

    @Inject
    lateinit var reloginNotice: ReloginNotice

    override val workManagerConfiguration: Configuration
        get() = Configuration.Builder()
            .setWorkerFactory(workerFactory)
            .build()

    @Inject
    lateinit var scanRuns: org.jarsi.betascout.work.ScanRunStore

    internal val activities = StartedActivities()
    private val noticeChecks = MutableStateFlow(0L)

    internal fun recheckReloginNotice() {
        noticeChecks.update { it + 1 }
    }

    override fun onCreate() {
        super.onCreate()
        registerActivityLifecycleCallbacks(object : ActivityLifecycleCallbacks {
            override fun onActivityResumed(activity: Activity) = recheckReloginNotice()
            override fun onActivityStarted(activity: Activity) = activities.start()
            override fun onActivityStopped(activity: Activity) = activities.stop(activity.isChangingConfigurations)
            override fun onActivityCreated(activity: Activity, savedInstanceState: Bundle?) = Unit
            override fun onActivityPaused(activity: Activity) = Unit
            override fun onActivitySaveInstanceState(activity: Activity, outState: Bundle) = Unit
            override fun onActivityDestroyed(activity: Activity) = Unit
        })
        ReminderScheduler.schedule(this)
        BetaScanScheduler.schedule(this)
        // Re-encrypt any legacy plaintext session at rest, app-wide rather than only
        // when the account screen is opened. Best-effort: playSession works regardless.
        val appScope = CoroutineScope(SupervisorJob() + Dispatchers.IO)
        appScope.launch {
            try {
                catalog.recover()
            } catch (e: kotlinx.coroutines.CancellationException) {
                throw e
            } catch (e: Exception) {
                android.util.Log.w("BetaScout", "catalog recovery failed: " + localFailureText(e))
            }
        }
        appScope.launch {
            runCatching { settings.migratePlaintextPlaySessionIfNeeded() }
        }
        appScope.launch {
            settings.reloginNoticeStates.collect { owner ->
                scanRuns.discardOtherSessions(owner.generation.takeIf {
                    owner.standing == org.jarsi.betascout.data.settings.SessionStanding.SIGNED_IN
                })
            }
        }
        // The "sign in again" notice follows the stored session state, here, for
        // the life of the process, and not from the account screen: the session
        // is stored a moment after the sign-in page closes, and the user may
        // have left that screen, or the app, by then. The first value arrives
        // when the process starts: a notice that a background run left owed,
        // and did not get posted itself, is posted then. (Why it goes through
        // ReloginNotice: see there.)
        appScope.launch {
            settings.reloginNoticeStates.combine(noticeChecks) { _, _ -> Unit }.syncNotices(reloginNotice::sync)
        }
    }
}

internal suspend fun Flow<Unit>.syncNotices(sync: suspend () -> Boolean) {
    collectLatest {
        var attempt = 0L
        while (!sync()) pauseBeforeStoreRetry(attempt++)
    }
}
