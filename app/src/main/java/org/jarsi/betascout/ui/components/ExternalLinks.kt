package org.jarsi.betascout.ui.components

import android.content.ActivityNotFoundException
import android.content.Context
import android.content.ClipData
import android.content.ClipboardManager
import android.content.ComponentName
import android.content.pm.PackageManager
import org.jarsi.betascout.domain.PLAY_STORE_PACKAGE
import org.jarsi.betascout.domain.isPackageName
import android.content.Intent
import androidx.browser.customtabs.CustomTabsIntent
import androidx.core.net.toUri
import org.jarsi.betascout.domain.BetaLinkBuilder

fun openUrl(context: Context, url: String) {
    try {
        context.startActivity(Intent(Intent.ACTION_VIEW, url.toUri()))
    } catch (e: ActivityNotFoundException) {
        // No browser available — don't crash; the action is a no-op.
    }
}

/**
 * Opens the URL in a Chrome Custom Tab so the user's existing browser Google session
 * is available (joining a testing program happens as a web opt-in). Falls back to a
 * plain browser intent when no Custom Tab provider exists.
 */
fun openInCustomTab(context: Context, url: String) {
    try {
        CustomTabsIntent.Builder().build().launchUrl(context, url.toUri())
    } catch (e: ActivityNotFoundException) {
        openUrl(context, url)
    }
}

enum class PlayResult { OPENED, COPIED, INVALID, FAILED }

internal fun handoff(
    packageName: String?,
    play: (String, String) -> Unit,
    browser: (String) -> Unit,
    copy: (String) -> Unit,
    words: String? = null,
    language: String = "en",
): PlayResult {
    val (market, web) = when {
        words != null && words.isNotBlank() && packageName == null ->
            BetaLinkBuilder.playSearch(words, language, true) to BetaLinkBuilder.playSearch(words, language)
        words == null && packageName != null && isPackageName(packageName.trim(' ')) ->
            BetaLinkBuilder.playStoreUri(packageName) to BetaLinkBuilder.playStoreWebUrl(packageName)
        else -> return PlayResult.INVALID
    }
    if (launchListing { play(PLAY_STORE_PACKAGE, market) }) return PlayResult.OPENED
    if (launchListing { browser(web) }) return PlayResult.OPENED
    return try {
        copy(web)
        PlayResult.COPIED
    } catch (_: RuntimeException) {
        PlayResult.FAILED
    }
}

internal enum class SupportLink(val url: String) {
    INSTAGRAM("https://www.instagram.com/jrs8205_developer/"),
    GITHUB("https://github.com/sponsors/jrs8205"),
    COFFEE("https://buymeacoffee.com/jrs8205"),
    PAYPAL("https://paypal.me/JarsiS"),
}

internal fun SupportLink.open(direct: (String, String) -> Unit, browser: (String) -> Unit): Boolean {
    if (this == SupportLink.PAYPAL && launchListing { direct("com.paypal.android.p2pmobile", url) }) return true
    return launchListing { browser(url) }
}

internal fun SupportLink.open(context: Context) = open(
    direct = { target, link ->
        context.startActivity(Intent(Intent.ACTION_VIEW, link.toUri()).setPackage(target))
    },
    browser = context::openInBrowser,
)

internal fun openCatalogGuide(browser: (String) -> Unit): Boolean = launchListing {
    browser("https://github.com/jrs8205/BetaScout/blob/main/docs/self-hosting.md")
}

private fun launchListing(launch: () -> Unit): Boolean = try {
    launch()
    true
} catch (_: ActivityNotFoundException) {
    false
} catch (_: SecurityException) {
    false
}

fun openPlayPage(context: Context, packageName: String) = launchPlay(context, packageName)

internal fun openPlaySearch(context: Context, words: String, language: String) =
    launchPlay(context, null, words, language)

private fun launchPlay(context: Context, pkg: String?, words: String? = null, language: String = "en") = handoff(
    pkg, words = words, language = language,
    play = { target, uri ->
        context.startActivity(Intent(Intent.ACTION_VIEW, uri.toUri()).setPackage(target))
    },
    browser = { context.openInBrowser(it) },
    copy = { link ->
        checkNotNull(context.getSystemService(ClipboardManager::class.java))
            .setPrimaryClip(ClipData.newPlainText("Google Play", link))
    },
)

internal data class BrowserCandidate(
    val packageName: String,
    val activity: String,
    val authorities: Int?,
    val paths: Int?,
    val handlesListing: Boolean,
)

/** Only generic HTTPS handlers that also accept the actual listing qualify.
 * A single result opens directly. Multiple results form a restricted chooser. */
internal fun chooseBrowsers(candidates: List<BrowserCandidate>, preferred: String?): List<BrowserCandidate> {
    val browsers = candidates.filter { it.authorities == 0 && it.paths == 0 && it.handlesListing }
        .distinctBy { it.packageName to it.activity }
    return browsers.firstOrNull { it.packageName == preferred }?.let { listOf(it) } ?: browsers
}

@Suppress("DEPRECATION")
internal fun Context.openInBrowser(web: String) {
    val generic = Intent(Intent.ACTION_VIEW, "https://example.invalid/".toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    val actual = Intent(Intent.ACTION_VIEW, web.toUri()).addCategory(Intent.CATEGORY_BROWSABLE)
    val flags = PackageManager.MATCH_DEFAULT_ONLY
    val preferred = packageManager.resolveActivity(generic, flags)?.activityInfo?.packageName
    val candidates = packageManager.queryIntentActivities(generic, flags or PackageManager.GET_RESOLVED_FILTER)
        .map { match ->
            val activity = match.activityInfo
            val listing = Intent(actual).setPackage(activity.packageName)
            BrowserCandidate(
                activity.packageName, activity.name,
                match.filter?.countDataAuthorities(), match.filter?.countDataPaths(),
                packageManager.queryIntentActivities(listing, flags).any {
                    it.activityInfo.name == activity.name && it.activityInfo.packageName == activity.packageName
                },
            )
        }
    val browsers = chooseBrowsers(candidates, preferred).map {
        Intent(actual).setComponent(ComponentName(it.packageName, it.activity))
    }
    if (browsers.isEmpty()) throw ActivityNotFoundException()
    startActivity(browsers.singleOrNull() ?: Intent.createChooser(browsers.first(), null)
        .putExtra(Intent.EXTRA_INITIAL_INTENTS, browsers.drop(1).toTypedArray()))
}
