package org.jarsi.betascout.work

import android.app.NotificationChannel
import android.app.NotificationManager
import android.app.PendingIntent
import android.content.Context
import android.content.Intent
import android.content.pm.ServiceInfo
import android.net.Uri
import android.os.Build
import androidx.core.app.NotificationCompat
import androidx.work.ForegroundInfo
import androidx.work.WorkManager
import java.util.UUID
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.MutableStateFlow
import org.jarsi.betascout.R
import org.jarsi.betascout.ScanRequestActivity
import org.jarsi.betascout.localFailureText
import org.jarsi.betascout.ui.scan.estimate
import org.jarsi.betascout.ui.scan.label
import org.jarsi.betascout.domain.ScanView
import org.jarsi.betascout.domain.ScanResult

internal data class ScanPost(
    val total: Int? = null,
    val done: Int = 0,
    val ordinal: Int = 0,
    val label: String? = null,
    val counts: Map<ScanResult, Int> = emptyMap(),
    val seconds: Long? = null,
    val cancel: Boolean = true,
    val tap: Boolean = false,
    val onlyOnce: Boolean = true,
)

internal fun scanPost(manual: Boolean, view: ScanView?): ScanPost? {
    if (!manual) return null
    if (view == null) return ScanPost()
    val frame = view.frame
    return ScanPost(
        total = frame.targets?.size,
        done = frame.done,
        ordinal = frame.ordinal,
        label = frame.current?.label?.take(120),
        counts = if (frame.targets != null) view.counts else emptyMap(),
        seconds = frame.secondsLeft(frame.lastMs),
        cancel = frame.canCancel,
        tap = frame.end == null,
    )
}

internal suspend fun tryForeground(post: suspend () -> Unit): Boolean = try {
    post()
    true
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    android.util.Log.w("BetaScout", "manual scan: foreground update failed: " + localFailureText(e))
    false
}

internal class ScanTaps {
    val pending = MutableStateFlow<String?>(null)

    fun offer(token: String, store: ScanRunStore) {
        val run = store.lastManual.value ?: return
        if (store.active(token, run.generation) == run) pending.value = token
    }

    fun take(store: ScanRunStore, generation: Long): String? {
        val token = pending.value ?: return null
        if (!pending.compareAndSet(token, null)) return null
        return store.active(token, generation)?.token
    }
}

private const val CHANNEL_ID = "beta_scan"
internal const val SCAN_NOTIFICATION_ID = 42

internal fun Context.scanForeground(id: UUID, post: ScanPost, token: String? = null): ForegroundInfo {
    val channel = NotificationChannel(
        CHANNEL_ID, getString(R.string.scan_channel_name), NotificationManager.IMPORTANCE_LOW,
    ).apply { description = getString(R.string.scan_channel_description) }
    getSystemService(NotificationManager::class.java).createNotificationChannel(channel)

    fun base() = NotificationCompat.Builder(this, CHANNEL_ID)
        .setSmallIcon(R.drawable.ic_stat_reminder)
        .setOngoing(true)
        .setOnlyAlertOnce(post.onlyOnce)
        .setContentTitle(getString(R.string.scan_notification_title))

    val notification = base()
        .setPublicVersion(base().build())
        .setVisibility(NotificationCompat.VISIBILITY_PRIVATE)
        .setProgress(post.total ?: 0, post.done, post.total == null)
        .apply {
            if (post.label != null) {
                setContentTitle(getString(R.string.account_scan_progress, post.ordinal, post.total, post.label))
            } else if (post.total != null) {
                setContentTitle(getString(R.string.scan_finishing))
            }
            if (post.counts.isNotEmpty()) {
                val counts = post.counts.entries.joinToString(" · ") { (result, count) ->
                    getString(R.string.scan_count, getString(result.label(true)), count)
                }
                val expanded = listOfNotNull(counts, post.seconds?.let { estimate(it) }).joinToString("\n")
                setStyle(NotificationCompat.BigTextStyle().bigText(expanded))
            }
            if (post.cancel) {
                addAction(
                    R.drawable.ic_stat_reminder,
                    getString(R.string.scan_notification_cancel),
                    WorkManager.getInstance(this@scanForeground).createCancelPendingIntent(id),
                )
            }
            if (post.tap && token != null) {
                val intent = Intent(this@scanForeground, ScanRequestActivity::class.java)
                    .setData(Uri.Builder().scheme("betascout").authority("scan").appendPath(token).build())
                setContentIntent(PendingIntent.getActivity(this@scanForeground, 0, intent, PendingIntent.FLAG_IMMUTABLE))
            }
        }.build()
    return if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.Q) {
        ForegroundInfo(SCAN_NOTIFICATION_ID, notification, ServiceInfo.FOREGROUND_SERVICE_TYPE_DATA_SYNC)
    } else ForegroundInfo(SCAN_NOTIFICATION_ID, notification)
}
