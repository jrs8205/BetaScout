package org.jarsi.betascout.ui.account

import android.os.Build
import android.webkit.CookieManager
import android.webkit.WebView
import android.webkit.WebViewClient
import androidx.activity.compose.BackHandler
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.automirrored.filled.ArrowBack
import androidx.compose.material3.AlertDialog
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.material3.Button
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Surface
import androidx.compose.material3.Switch
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.compose.ui.viewinterop.AndroidView
import androidx.core.content.pm.PackageInfoCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import org.jarsi.betascout.R
import org.jarsi.betascout.data.betadb.CatalogChoice
import org.jarsi.betascout.data.settings.LastScanInfo
import org.jarsi.betascout.data.settings.ScanType
import org.jarsi.betascout.ui.scan.ScanStatusCard
import org.jarsi.betascout.ui.scan.ScanStatusViewModel
import org.jarsi.betascout.ui.scan.canRequestScan

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun AccountScreen(
    onBack: (() -> Unit)?,
    signInRequested: Boolean = false,
    onSignInRequestConsumed: () -> Unit = {},
    viewModel: AccountViewModel = hiltViewModel(),
    scanViewModel: ScanStatusViewModel = hiltViewModel(),
    catalogModel: CatalogSettingsModel = hiltViewModel(),
    search: org.jarsi.betascout.ui.search.SearchModel = hiltViewModel(),
    onOpenScan: (String) -> Unit = {},
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val scroll = rememberScrollState()
    val lifecycle by androidx.lifecycle.compose.LocalLifecycleOwner.current.lifecycle.currentStateFlow
        .collectAsStateWithLifecycle()
    LaunchedEffect(signInRequested, lifecycle) {
        if (signInRequested && lifecycle == androidx.lifecycle.Lifecycle.State.RESUMED) {
            viewModel.startLoginIfSignedOut()
            onSignInRequestConsumed()
        }
    }
    // The scan card can say "Google is rate limiting right now"; that may have
    // stopped being true while the phone slept.
    LifecycleResumeEffect(Unit) {
        scanViewModel.recheckCooldown()
        onPauseOrDispose { }
    }
    val scanState by scanViewModel.state.collectAsStateWithLifecycle()
    val useDynamicColor by viewModel.useDynamicColor.collectAsStateWithLifecycle()
    val choice by catalogModel.choice.collectAsStateWithLifecycle()
    val sharePromptShown by viewModel.sharePromptShown.collectAsStateWithLifecycle()

    if (state.showLogin) {
        GoogleLoginWebView(onCaptured = viewModel::onLoginCaptured, onCancel = viewModel::cancelLogin)
        return
    }

    Scaffold(
        topBar = {
            TopAppBar(
                title = { Text(stringResource(R.string.account_title)) },
                navigationIcon = {
                    if (onBack != null) {
                        IconButton(onClick = onBack) {
                            Icon(
                                Icons.AutoMirrored.Filled.ArrowBack,
                                contentDescription = stringResource(R.string.back),
                            )
                        }
                    }
                },
            )
        },
    ) { padding ->
        Column(
            modifier = Modifier
                .fillMaxSize()
                .padding(padding)
                .verticalScroll(scroll)
                .padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AccountCard(
                state = state,
                needsLogin = scanState.needsLogin,
                onSignIn = viewModel::startLogin,
                onSignOut = viewModel::signOut,
            )
            if (state.signOutFailed) {
                Text(stringResource(R.string.account_signout_failed), color = MaterialTheme.colorScheme.error)
            }

            org.jarsi.betascout.ui.search.PlaySwitch(search.play)

            if (state.signedIn) {
                ScanStatusCard(
                    state = scanState,
                    onScanNow = scanViewModel::scanNow,
                    onCancel = { scanViewModel.cancel(scanState) },
                    onOpen = onOpenScan,
                )
                val destination = choice?.takeUnless { it.pending }
                if (scanState.lastScan != null && !sharePromptShown && destination != null) {
                    SharePromptCard(
                        recipient = destination.server.base,
                        onEnable = { catalogModel.share(destination.server, true) },
                        onDecline = viewModel::dismissSharePrompt,
                    )
                }
                scanState.lastScan?.let { LastScanCard(it) }
                FullScanCard(
                    enabled = scanState.canRequestScan(),
                    onFullScan = scanViewModel::fullScan,
                )
                if (destination != null) SharingSetting(destination, catalogModel)
            }

            if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.S) {
                AppearanceCard(
                    useDynamicColor = useDynamicColor,
                    onToggle = viewModel::setUseDynamicColor,
                )
            }

            state.error?.let { error ->
                Text(
                    text = stringResource(R.string.account_error, error),
                    color = MaterialTheme.colorScheme.error,
                    style = MaterialTheme.typography.bodySmall,
                )
            }

            Text(
                text = stringResource(R.string.account_privacy_note) + " " + stringResource(R.string.tracking_info),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )

            val context = LocalContext.current
            val packageInfo = remember {
                context.packageManager.getPackageInfo(context.packageName, 0)
            }
            Text(
                text = stringResource(
                    R.string.settings_version,
                    packageInfo.versionName.orEmpty(),
                    PackageInfoCompat.getLongVersionCode(packageInfo),
                ),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.outline,
            )
            AdvancedSettings(choice, catalogModel)
            SupportSection()
        }
    }
}

@Composable
private fun SettingsCard(content: @Composable () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            content()
        }
    }
}

@Composable
internal fun AccountCard(
    state: AccountUiState,
    needsLogin: Boolean,
    onSignIn: () -> Unit,
    onSignOut: () -> Unit,
) {
    SettingsCard {
        if (state.signedIn) {
            Row(
                verticalAlignment = Alignment.CenterVertically,
                horizontalArrangement = Arrangement.spacedBy(12.dp),
            ) {
                Surface(
                    shape = CircleShape,
                    color = MaterialTheme.colorScheme.primary,
                    modifier = Modifier.size(40.dp),
                ) {
                    Box(contentAlignment = Alignment.Center) {
                        Text(
                            text = state.email.firstOrNull()?.uppercase() ?: "•",
                            style = MaterialTheme.typography.titleMedium,
                            color = MaterialTheme.colorScheme.onPrimary,
                        )
                    }
                }
                Column(modifier = Modifier.weight(1f)) {
                    Text(state.email, style = MaterialTheme.typography.titleMedium)
                    Text(
                        text = stringResource(R.string.account_connected),
                        style = MaterialTheme.typography.bodySmall,
                        color = MaterialTheme.colorScheme.onSurfaceVariant,
                    )
                }
                TextButton(onClick = onSignOut, enabled = !state.busy) {
                    Text(
                        stringResource(R.string.account_signout),
                        color = MaterialTheme.colorScheme.error,
                    )
                }
            }
            Text(stringResource(R.string.history_signout), style = MaterialTheme.typography.bodySmall)
        } else {
            if (needsLogin) {
                Text(
                    text = stringResource(R.string.account_relogin),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.error,
                )
            }
            Text(
                text = stringResource(R.string.account_hint),
                style = MaterialTheme.typography.bodyMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
            if (state.busy) {
                Box(Modifier.fillMaxWidth().padding(8.dp), contentAlignment = Alignment.Center) {
                    CircularProgressIndicator()
                }
            } else {
                Button(onClick = onSignIn, modifier = Modifier.fillMaxWidth()) {
                    Text(stringResource(R.string.account_signin))
                }
                if (needsLogin || state.signOutFailed) {
                    var confirming by rememberSaveable(state.sessionGeneration) { mutableStateOf(false) }
                    TextButton(onClick = { confirming = true }) {
                        Text(stringResource(R.string.account_clear_local_data))
                    }
                    if (confirming) {
                        // Dialog content has a separate window and density provider.
                        val density = LocalDensity.current
                        AlertDialog(
                            onDismissRequest = { confirming = false },
                            title = {
                                CompositionLocalProvider(LocalDensity provides density) {
                                    Text(stringResource(R.string.account_clear_local_data))
                                }
                            },
                            text = {
                                CompositionLocalProvider(LocalDensity provides density) {
                                    Text(
                                        stringResource(
                                            R.string.account_clear_body,
                                            stringResource(R.string.account_full_scan_button),
                                        ),
                                        modifier = Modifier.verticalScroll(rememberScrollState()),
                                    )
                                }
                            },
                            confirmButton = {
                                CompositionLocalProvider(LocalDensity provides density) {
                                    TextButton(onClick = {
                                        if (confirming) {
                                            confirming = false
                                            onSignOut()
                                        }
                                    }) { Text(stringResource(R.string.account_clear_confirm)) }
                                }
                            },
                            dismissButton = {
                                CompositionLocalProvider(LocalDensity provides density) {
                                    TextButton(onClick = { confirming = false }) {
                                        Text(stringResource(R.string.scan_notification_cancel))
                                    }
                                }
                            },
                        )
                    }
                }
            }
        }
    }
}

/** The persisted result of the latest scan plus the background-scan explainer —
 *  the background worker is invisible everywhere else, so it is introduced here. */
@Composable
private fun LastScanCard(lastScan: LastScanInfo) {
    val dateFormat = remember {
        DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT)
    }
    SettingsCard {
        Text(
            text = stringResource(R.string.account_last_scan_label),
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(
                R.string.account_last_scan,
                dateFormat.format(Date(lastScan.at)),
                stringResource(
                    when (lastScan.scanType) {
                        ScanType.MANUAL -> R.string.account_scan_type_manual
                        ScanType.BACKGROUND -> R.string.account_scan_type_background
                    },
                ),
            ),
            style = MaterialTheme.typography.titleMedium,
        )
        Text(
            text = stringResource(
                R.string.account_scan_totals,
                lastScan.joined,
                lastScan.notJoined,
                lastScan.noProgram,
            ),
            style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.primary,
        )
        Text(
            text = stringResource(R.string.account_scan_checked, lastScan.checked),
            style = MaterialTheme.typography.bodyMedium,
        )
        if (lastScan.failed > 0) {
            val reason = lastScan.failureReason
            Text(
                text = if (reason != null) {
                    stringResource(R.string.account_last_scan_failed_reason, lastScan.failed, reason)
                } else {
                    stringResource(R.string.account_last_scan_failed, lastScan.failed)
                },
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
            )
        }
        HorizontalDivider(Modifier.padding(vertical = 6.dp))
        Text(
            text = stringResource(R.string.account_background_scan_title),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.account_background_scan_body),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
    }
}

@Composable
internal fun FullScanCard(enabled: Boolean, onFullScan: () -> Unit) {
    SettingsCard {
        Text(
            text = stringResource(R.string.account_full_scan),
            style = MaterialTheme.typography.titleSmall,
        )
        Text(
            text = stringResource(R.string.account_full_scan_hint),
            style = MaterialTheme.typography.bodySmall,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
        )
        OutlinedButton(
            onClick = onFullScan,
            enabled = enabled,
            modifier = Modifier.fillMaxWidth(),
        ) {
            Text(stringResource(R.string.account_full_scan_button))
        }
    }
}

@Composable
private fun sharingRecipient(address: String) =
    if (address == org.jarsi.betascout.data.remote.DEFAULT_CATALOG) stringResource(R.string.catalog_recipient_default)
    else stringResource(R.string.catalog_recipient_custom, address)

/** One-time opt-in ask after the first scan; either answer dismisses it for good. */
@Composable
internal fun SharePromptCard(recipient: String, onEnable: () -> Unit, onDecline: () -> Unit) {
    Card(
        modifier = Modifier.fillMaxWidth(),
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.primaryContainer,
        ),
    ) {
        Column(
            modifier = Modifier.padding(16.dp),
            verticalArrangement = Arrangement.spacedBy(6.dp),
        ) {
            Text(
                text = stringResource(R.string.share_prompt_title),
                style = MaterialTheme.typography.titleSmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            Text(
                text = stringResource(R.string.share_prompt_body, sharingRecipient(recipient)),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.onPrimaryContainer,
            )
            androidx.compose.foundation.layout.FlowRow(horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                Button(onClick = onEnable) {
                    Text(stringResource(R.string.share_prompt_enable))
                }
                TextButton(onClick = onDecline) {
                    Text(
                        stringResource(R.string.share_prompt_no),
                        color = MaterialTheme.colorScheme.onPrimaryContainer,
                    )
                }
            }
        }
    }
}

@Composable
internal fun SharingSetting(choice: CatalogChoice, model: CatalogSettingsModel) {
    SharingCard(
        recipient = choice.server.base,
        enabled = choice.sharing,
        failed = model.sharingFailed,
        onToggle = { model.share(choice.server, it) },
    )
}

@Composable
internal fun SharingCard(recipient: String, enabled: Boolean, onToggle: (Boolean) -> Unit, failed: Boolean = false) {
    SettingsCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.share_toggle_title),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.share_toggle_hint, sharingRecipient(recipient)),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = enabled, onCheckedChange = onToggle)
        }
        if (failed) Text(stringResource(R.string.catalog_failed), color = MaterialTheme.colorScheme.error,
            style = MaterialTheme.typography.bodySmall)
    }
}

@Composable
private fun AppearanceCard(useDynamicColor: Boolean, onToggle: (Boolean) -> Unit) {
    SettingsCard {
        Row(
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            Column(modifier = Modifier.weight(1f)) {
                Text(
                    text = stringResource(R.string.account_dynamic_color),
                    style = MaterialTheme.typography.titleSmall,
                )
                Text(
                    text = stringResource(R.string.account_dynamic_color_hint),
                    style = MaterialTheme.typography.bodySmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            Switch(checked = useDynamicColor, onCheckedChange = onToggle)
        }
    }
}

/**
 * Signs the user into their Google web session and, once play.google.com carries the
 * session cookies, captures them (plus the account email) so BetaScout can fetch the
 * user's own testing pages. No token exchange and no Play API — just the web session,
 * the same mechanism the reference app uses.
 */
@Composable
internal fun GoogleLoginWebView(onCaptured: (String, String) -> Unit, onCancel: () -> Unit) {
    var webView by remember { mutableStateOf<WebView?>(null) }
    // Without this the system back button pops the whole Account screen and the
    // half-finished login is discarded; inside Google's multi-page flow it should
    // step back one page instead.
    BackHandler {
        val view = webView
        onLoginBack(
            canGoBack = view?.canGoBack() == true,
            goBack = { view?.goBack() },
            cancel = onCancel,
        )
    }
    AndroidView(
        modifier = Modifier.fillMaxSize(),
        factory = { context ->
            WebView(context).apply {
                settings.javaScriptEnabled = true
                settings.domStorageEnabled = true
                settings.userAgentString =
                    "Mozilla/5.0 (Linux; Android 13; Pixel 7a) AppleWebKit/537.36 " +
                    "(KHTML, like Gecko) Chrome/120.0.0.0 Mobile Safari/537.36"
                CookieManager.getInstance().setAcceptCookie(true)
                CookieManager.getInstance().setAcceptThirdPartyCookies(this, true)
                webViewClient = object : WebViewClient() {
                    private var handled = false

                    override fun onPageFinished(view: WebView, url: String?) {
                        if (handled || !isPlayPageUrl(url)) return
                        val cookies = CookieManager.getInstance()
                            .getCookie("https://play.google.com") ?: return
                        // A signed-in Google web session carries these auth cookies.
                        val signedIn = cookies.contains("SAPISID=") || cookies.contains("SID=")
                        if (!signedIn) return
                        handled = true
                        // The account chip's accessible label ("Google Account: Name
                        // (email)") is the one place the signed-in address reliably
                        // appears; the page source is full of other addresses.
                        view.evaluateJavascript(ACCOUNT_LABEL_SCRIPT) { raw ->
                            if (webView === view) onCaptured(capturedEmailOf(raw).orEmpty(), cookies)
                        }
                    }
                }
                loadUrl("https://accounts.google.com/ServiceLogin?continue=https://play.google.com/")
                webView = this
            }
        },
        // A WebView holds a renderer process, the cookie jar and a JS context; left
        // to the garbage collector it stays alive until process death.
        onRelease = { view ->
            webView = null
            view.stopLoading()
            view.destroy()
        },
    )
}

private const val ACCOUNT_LABEL_SCRIPT = """
    (function () {
      var selectors = [
        'a[aria-label*="Google Account"]',
        'a[href*="accounts.google.com"][aria-label*="@"]',
        '[aria-label*="@"]'
      ];
      for (var i = 0; i < selectors.length; i++) {
        var node = document.querySelector(selectors[i]);
        if (node) return node.getAttribute('aria-label') || '';
      }
      return '';
    })()
"""
