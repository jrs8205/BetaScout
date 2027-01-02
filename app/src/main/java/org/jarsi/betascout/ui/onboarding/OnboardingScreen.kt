package org.jarsi.betascout.ui.onboarding

import android.Manifest
import android.content.pm.PackageManager
import android.os.Build
import android.view.ViewConfiguration
import androidx.activity.compose.BackHandler
import androidx.activity.compose.rememberLauncherForActivityResult
import androidx.activity.result.contract.ActivityResultContracts
import androidx.compose.foundation.ScrollState
import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.gestures.awaitEachGesture
import androidx.compose.foundation.gestures.awaitFirstDown
import androidx.compose.foundation.gestures.waitForUpOrCancellation
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.input.pointer.PointerEventPass
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.*
import androidx.compose.ui.unit.dp
import androidx.core.content.ContextCompat
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jarsi.betascout.BetaScoutApp
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.ScanResult
import org.jarsi.betascout.domain.ScanTarget
import org.jarsi.betascout.ui.account.GoogleLoginWebView
import org.jarsi.betascout.ui.applist.StatusBadge
import org.jarsi.betascout.ui.components.*
import org.jarsi.betascout.ui.scan.ScanRow
import org.jarsi.betascout.ui.scan.ScanStatusViewModel

@Composable
internal fun OnboardingScreen(
    flow: Introduction,
    scan: ScanStatusViewModel = hiltViewModel(),
    request: (Long) -> Unit = scan::requestFullScan,
) {
    val context = LocalContext.current
    val state by flow.state.collectAsStateWithLifecycle()
    val permission = rememberLauncherForActivityResult(ActivityResultContracts.RequestPermission()) { granted ->
        flow.permissionResult(granted) { (context.applicationContext as BetaScoutApp).recheckReloginNotice() }
    }
    // Retain offsets independently of the page's layout and drawing nodes.
    val scrolls = List(4) { rememberScrollState() }
    val taps = remember { StepTaps(ViewConfiguration.get(context).scaledTouchSlop.toFloat(),
        ViewConfiguration.getDoubleTapTimeout().toLong()) }
    if (state.login) {
        Box(Modifier.fillMaxSize().safeDrawingPadding()) {
            GoogleLoginWebView(flow::captured, flow::cancelLogin)
        }
        return
    }
    BackHandler(enabled = state.step > 1, onBack = flow::back)
    val missingPermission = if (Build.VERSION.SDK_INT >= Build.VERSION_CODES.TIRAMISU) {
        Manifest.permission.POST_NOTIFICATIONS.takeIf {
            ContextCompat.checkSelfPermission(context, it) != PackageManager.PERMISSION_GRANTED
        }
    } else null
    val step = state.step
    key(step) {
        val touch = Modifier.pointerInput(step) {
            awaitEachGesture {
                val down = awaitFirstDown(requireUnconsumed = false, pass = PointerEventPass.Initial)
                val blocked = taps.repeated(step, down.uptimeMillis, down.position)
                if (blocked) down.consume()
                // Count even a blocked release. A scroll cancels the gesture.
                val up = waitForUpOrCancellation(PointerEventPass.Initial)
                if (up != null) taps.finished(step, up.uptimeMillis, up.position, blocked)
            }
        }
        IntroductionPage(state, missingPermission != null, modifier = touch, scroll = scrolls[step - 1], primary = {
            when (state.step) {
                1 -> flow.welcome()
                2 -> flow.notifications(missingPermission != null) {
                    permission.launch(checkNotNull(missingPermission))
                }
                3 -> flow.signInOrContinue()
                4 -> flow.finish(request)
            }
        }, secondary = {
            if (state.step == 2) flow.later() else flow.finish()
        })
    }
}

@Composable
internal fun IntroductionPage(
    state: IntroductionState,
    ask: Boolean,
    primary: () -> Unit,
    secondary: () -> Unit,
    modifier: Modifier = Modifier,
    scroll: ScrollState = rememberScrollState(),
) {
    val step = state.step
    val signed = state.generation != null
    val title = when (step) {
        1 -> R.string.onboarding_title
        2 -> R.string.intro_alert
        3 -> if (signed) R.string.intro_signed else R.string.account_signin
        else -> R.string.intro_scan
    }
    val body = when (step) {
        1 -> R.string.onboarding_what
        2 -> R.string.onboarding_notifications
        3 -> R.string.intro_pages
        else -> R.string.intro_all
    }
    val note = when (step) {
        1 -> R.string.onboarding_honesty
        2 -> R.string.intro_without
        3 -> R.string.onboarding_risk
        else -> R.string.intro_background
    }
    val action = when {
        step == 2 && ask -> R.string.intro_allow
        step == 3 && !signed -> R.string.intro_login
        step == 4 -> R.string.account_sync
        else -> R.string.onboarding_continue
    }
    val enabled = !state.busy && !state.permissionPending
    Column(
        modifier.fillMaxSize().safeDrawingPadding().verticalScroll(scroll).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(14.dp),
    ) {
        Text(stringResource(title), Modifier.semantics { heading() }, style = MaterialTheme.typography.headlineSmall)
        Text(stringResource(body), style = MaterialTheme.typography.bodyLarge)
        Example(step, signed)
        Text(stringResource(note), style = MaterialTheme.typography.bodyMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (state.writeFailed || state.loginFailed) {
            Text(stringResource(if (state.writeFailed) R.string.intro_write_failed else R.string.intro_login_failed),
                Modifier.semantics { liveRegion = LiveRegionMode.Polite }, color = MaterialTheme.colorScheme.error)
        }
        Spacer(Modifier.weight(1f))
        val button = Modifier.fillMaxWidth().heightIn(min = 48.dp)
        Button(primary, button.testTag("intro_primary_$step"), enabled = enabled && (step != 3 || state.accountKnown)) {
            Text(stringResource(action))
        }
        if (step > 1) {
            OutlinedButton(secondary, button.testTag("intro_secondary_$step"), enabled = enabled) {
                Text(stringResource(if (step == 2) R.string.intro_later else R.string.intro_skip))
            }
        }
        val position = stringResource(R.string.intro_step, step)
        Row(Modifier.align(Alignment.CenterHorizontally).clearAndSetSemantics { contentDescription = position },
            horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            val color = MaterialTheme.colorScheme.primary
            for (index in 1..4) {
                Spacer(Modifier.size(9.dp).then(if (index == step) Modifier.background(color, CircleShape)
                    else Modifier.border(1.dp, color, CircleShape)))
            }
        }
    }
}

@Composable
private fun Example(step: Int, signed: Boolean) {
    val account = stringResource(if (signed) R.string.intro_signed else R.string.intro_account)
    val notice = stringResource(R.string.slot_title, "Firefox")
    val description = stringResource(R.string.intro_example) + " · " + when (step) {
        1 -> listOf(R.string.badge_open, R.string.badge_joined, R.string.badge_full)
            .map { stringResource(it) }.joinToString(", ")
        2 -> notice
        3 -> account + ". " + stringResource(R.string.intro_session)
        else -> stringResource(R.string.scan_processed, 57, 151)
    }
    Card(Modifier.fillMaxWidth().clearAndSetSemantics {
        testTag = "intro_sample"
        contentDescription = description
    }) {
        Column(Modifier.fillMaxWidth().padding(vertical = 12.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
            when (step) {
                1 -> {
                    SampleApp("Firefox", StatusBadge.OPEN)
                    SampleApp("Chrome", StatusBadge.JOINED)
                    SampleApp("Discord", StatusBadge.FULL)
                }
                2, 3 -> Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
                    horizontalArrangement = Arrangement.spacedBy(12.dp)) {
                    AppIcon("", null, installed = false, label = if (step == 2) "BetaScout" else "Google")
                    Column {
                        Text(if (step == 2) notice else account, style = MaterialTheme.typography.titleSmall)
                        Text(stringResource(if (step == 2) R.string.slot_text else R.string.intro_session),
                            style = MaterialTheme.typography.bodySmall)
                    }
                }
                else -> {
                    Text(stringResource(R.string.scan_fraction, 57, 151), Modifier.padding(horizontal = 16.dp),
                        style = MaterialTheme.typography.titleLarge)
                    LinearProgressIndicator(progress = { 57f / 151 }, Modifier.fillMaxWidth().padding(horizontal = 16.dp))
                    ScanRow(ScanTarget("", "Signal"), ScanResult.OPEN, false, false, openDetail = null)
                    ScanRow(ScanTarget("", "Telegram"), ScanResult.NONE, false, false, openDetail = null)
                }
            }
        }
    }
}

@Composable
private fun SampleApp(name: String, badge: StatusBadge) {
    Row(Modifier.padding(horizontal = 16.dp), verticalAlignment = Alignment.CenterVertically,
        horizontalArrangement = Arrangement.spacedBy(10.dp)) {
        AppIcon("", null, size = 32.dp, installed = false, label = name)
        NameAndStatus(8.dp, Modifier.weight(1f), name = { Text(name, style = MaterialTheme.typography.bodyMedium) }) {
            StatusBadgeChip(badge.style(MaterialTheme.colorScheme))
        }
    }
}
