package org.jarsi.betascout.domain

import java.security.MessageDigest
import java.util.Locale

/** Known status of a beta program in the knowledge base (seed/user). */
enum class KnownBetaStatus { UNKNOWN, OFTEN_OPEN, OFTEN_FULL, NO_PROGRAM }

/** Freshly observed state of a testing program. NO_PROGRAM means the app has no
 *  open-testing page at all. */
enum class LiveBetaStatus { UNKNOWN, OPEN, FULL, CLOSED, NO_PROGRAM }

/** Membership as observed from the authenticated testing page (not user-declared). */
enum class ObservedMembership { UNKNOWN, JOINED, NOT_JOINED }

/** Origin of a beta program row: the catalog download (or its cached copy), or
 *  the seed bundled in the APK. */
enum class BetaSource { BUNDLED, REMOTE }

/** The user's Google Play web session, as a cookie header for authenticated requests. */
data class PlaySession(
    val accountEmail: String,
    val cookieHeader: String,
    /** Which sign-in on this device the session came from: a count kept with
     *  the stored session and raised by every sign-in. It tells one session
     *  from the next without reading the cookie — a new sign-in of the same
     *  account, even with the same cookie, is another session. 0 for a session
     *  that was not read from the store, or was stored before the count was
     *  kept. */
    val generation: Long = 0,
) {
    val accountKey: String =
        accountEmail.trim().lowercase(Locale.ROOT).ifBlank { "cookie:${cookieHeader.sha256Hex()}" }
}

/** One app's observed live status changing between two scan runs. */
data class StatusTransition(
    val packageName: String,
    val from: LiveBetaStatus,
    val to: LiveBetaStatus,
    val trackId: String? = null,
)

/** Summary of one status-scan run. [checked] counts pages fetched this run and
 *  [failures] maps each due page whose fetch failed to a short reason (those are
 *  retried on the next run); [joined]/[notJoined]/[noProgram] are the signed-in
 *  account's totals after the run. */
data class ScanSummary(
    val checked: Int,
    val joined: Int,
    val notJoined: Int,
    val needsLogin: Boolean,
    val noProgram: Int = 0,
    val failures: Map<String, String> = emptyMap(),
    val transitions: List<StatusTransition> = emptyList(),
    /** When the run let go of the scan lock, as a scan ticket; 0 if the
     *  repository hands none out. */
    val ticket: Long = 0,
) {
    val failed: Int get() = failures.size

    /** The most common failure reason of the run — the one worth showing when a
     *  scan degrades into mass failures (rate limiting, captive portal, outage). */
    val topFailureReason: String?
        get() = failures.values
            .groupingBy { it }
            .eachCount()
            .maxByOrNull { it.value }
            ?.key
}

/** The user's self-reported beta status. */
enum class UserBetaState { UNKNOWN, JOINED, NOT_JOINED, FULL, NO_PROGRAM }

sealed interface AppIdentity {
    val packageName: String
    val label: String
}

data class UninstalledApp(
    override val packageName: String,
    override val label: String,
) : AppIdentity

data class InstalledAppInfo(
    override val packageName: String,
    override val label: String,
    val versionName: String?,
    val versionCode: Long,
    val installerPackage: String?,
    val isSystem: Boolean,
    /** True if the package has a launcher activity. Preinstalled apps (Chrome, Gmail…)
     *  carry the system flag yet have beta programs; this flag separates them from
     *  framework packages that have no Play page at all. */
    val hasLauncher: Boolean,
    val lastScanned: Long,
) : AppIdentity

data class BetaProgramInfo(
    val packageName: String,
    val appName: String,
    /** null = derived from the package name via BetaLinkBuilder. */
    val testingUrl: String? = null,
    val knownStatus: KnownBetaStatus = KnownBetaStatus.UNKNOWN,
    /** Latest observed live state of the testing program (open/full/closed). */
    val liveStatus: LiveBetaStatus = LiveBetaStatus.UNKNOWN,
    /** Epoch millis when liveStatus was last verified; null if never. */
    val statusCheckedAt: Long? = null,
    /** Current production version code, used to guess if an installed build is a beta. */
    val productionVersionCode: Long? = null,
    val notes: String? = null,
    val source: BetaSource = BetaSource.BUNDLED,
)

/**
 * The exact English notes texts the harvest pipeline stamps on catalog entries.
 * The shared catalog is served in English, so the UI swaps these exact values
 * for localized strings; any other notes text is shown as-is.
 */
const val CROWD_CATALOG_NOTES = "Reported by users, confirmed via Google Play"
const val GPLAY_CATALOG_NOTES = "Confirmed via Google Play"
const val APKMIRROR_CATALOG_NOTES = "Beta build seen on APKMirror"

/** Which harvest source stamped a catalog entry's notes, or null for curated text. */
enum class CatalogNotesKind { CROWD, GPLAY_VERIFIED, APKMIRROR_SIGHTING }

fun catalogNotesKind(notes: String?): CatalogNotesKind? = when (notes) {
    CROWD_CATALOG_NOTES -> CatalogNotesKind.CROWD
    GPLAY_CATALOG_NOTES -> CatalogNotesKind.GPLAY_VERIFIED
    APKMIRROR_CATALOG_NOTES -> CatalogNotesKind.APKMIRROR_SIGHTING
    else -> null
}

/** What the authenticated testing page reported for one app, per user/device. */
data class BetaObservation(
    val accountKey: String,
    val packageName: String,
    val liveStatus: LiveBetaStatus = LiveBetaStatus.UNKNOWN,
    val observedMembership: ObservedMembership = ObservedMembership.UNKNOWN,
    val checkedAt: Long,
    val lastError: String? = null,
)

data class UserBetaStatusInfo(
    val packageName: String,
    val state: UserBetaState = UserBetaState.UNKNOWN,
    val watching: Boolean = false,
    val reminderIntervalDays: Int = 7,
    val lastCheckedByUser: Long? = null,
    val userNote: String? = null,
    /** When a reminder notification was last shown; throttles repeated reminders. */
    val lastRemindedAt: Long? = null,
)

/** The Play Store's own package name, as reported in installerPackage. */
const val PLAY_STORE_PACKAGE = "com.android.vending"

/** True for the packages BetaScout treats as apps: everything the user installed,
 *  plus preinstalled packages that either have a launcher entry or are updated by
 *  the Play Store itself (WebView and Play services have beta programs but no
 *  launcher icon). Requiring the Play Store as the installer — not just any
 *  installer — keeps OEM/updater-managed system components out of the scan, where
 *  they would only produce pointless testing-page fetches. */
val AppIdentity.isRelevantApp: Boolean
    get() = this !is InstalledAppInfo || !isSystem || hasLauncher || installerPackage == PLAY_STORE_PACKAGE

enum class CheckFeedback { CHECKING, BUSY, BLOCKED, FAILED }

/** Combined row for the UI: package + optional beta info + user marking + scrape. */
data class AppBetaOverview(
    val app: AppIdentity,
    val betaProgram: BetaProgramInfo? = null,
    val userStatus: UserBetaStatusInfo? = null,
    val observation: BetaObservation? = null,
    val trackId: String? = null,
    val checkFeedback: CheckFeedback? = null,
) {
    val installation get() = app as? InstalledAppInfo
    val eligible get() = app.isRelevantApp
}

private fun String.sha256Hex(): String {
    val bytes = MessageDigest.getInstance("SHA-256").digest(toByteArray())
    return bytes.joinToString(separator = "") { byte ->
        (byte.toInt() and 0xff).toString(16).padStart(2, '0')
    }
}
