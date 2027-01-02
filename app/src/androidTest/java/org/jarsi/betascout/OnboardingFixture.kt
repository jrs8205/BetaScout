package org.jarsi.betascout

import androidx.datastore.preferences.core.edit
import androidx.lifecycle.ViewModelProvider
import androidx.lifecycle.viewModelScope
import androidx.test.platform.app.InstrumentationRegistry
import androidx.test.runner.lifecycle.ActivityLifecycleCallback
import androidx.test.runner.lifecycle.ActivityLifecycleMonitorRegistry
import androidx.test.runner.lifecycle.Stage
import androidx.work.WorkManager
import java.util.concurrent.TimeUnit
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.job
import kotlinx.coroutines.joinAll
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.jarsi.betascout.data.settings.onboardingDoneKey
import org.jarsi.betascout.data.settings.settingsStore
import org.jarsi.betascout.ui.search.ConfirmActivity
import org.jarsi.betascout.work.BetaScanScheduler

/** Run outside the activity fixture so its windows close before draining work. */
internal fun withFreshIntroduction(body: () -> Unit) {
    assumeDisposableInstall()
    val driver = InstrumentationRegistry.getInstrumentation()
    val app = driver.targetContext.applicationContext as BetaScoutApp
    val store = app.settingsStore()
    val old = runBlocking { store.data.first()[onboardingDoneKey] }
    val work = WorkManager.getInstance(app)
    // Periodic jobs belong to application startup. Only a manual request
    // can be scheduled by an introduction, and only Scan now can do that.
    fun manual() = work.getWorkInfosForUniqueWork(BetaScanScheduler.MANUAL_WORK_NAME)
        .get(5, TimeUnit.SECONDS)
    val existing = manual().map { it.id }.toSet()
    val owners = mutableSetOf<Job>()
    val monitor = ActivityLifecycleMonitorRegistry.getInstance()
    val observer = ActivityLifecycleCallback { activity, stage ->
        if (stage == Stage.RESUMED && (activity is MainActivity || activity is ConfirmActivity)) {
            val host = activity as androidx.activity.ComponentActivity
            owners += ViewModelProvider(host)[MainViewModel::class.java].viewModelScope.coroutineContext.job
        }
    }
    driver.runOnMainSync { monitor.addLifecycleCallback(observer) }
    withFixture({
        driver.runOnMainSync { monitor.removeLifecycleCallback(observer) }
        try {
            // Completion can finish a non-cancellable write even after close.
            runBlocking { withTimeout(15_000) { owners.joinAll() } }
        } finally {
            try {
                for (job in manual()) {
                    if (job.id !in existing && !job.state.isFinished) {
                        work.cancelWorkById(job.id).result.get(5, TimeUnit.SECONDS)
                    }
                }
            } finally {
                runBlocking {
                    try {
                        // App-scoped seeding outlives the list that requested it.
                        withTimeout(30_000) { app.catalog.awaitCurrentRefresh() }
                    } finally {
                        store.edit {
                            if (old == null) it.remove(onboardingDoneKey) else it[onboardingDoneKey] = old
                        }
                    }
                }
            }
        }
    }) {
        runBlocking { store.edit { it[onboardingDoneKey] = false } }
        body()
    }
}
