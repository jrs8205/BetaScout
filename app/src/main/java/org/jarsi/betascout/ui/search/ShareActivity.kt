package org.jarsi.betascout.ui.search

import android.app.Activity
import android.content.Intent
import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.compose.material3.Surface
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.platform.LocalConfiguration
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import dagger.hilt.android.AndroidEntryPoint
import org.jarsi.betascout.MainViewModel
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.INPUT_LIMIT
import org.jarsi.betascout.domain.playPackage
import org.jarsi.betascout.ui.appdetail.AppDetailScreen
import org.jarsi.betascout.ui.onboarding.OnboardingScreen
import org.jarsi.betascout.ui.theme.BetaScoutTheme

internal fun sharedPackage(intent: Intent, own: String): String? {
    if (intent.action != Intent.ACTION_SEND || intent.type != "text/plain") return null
    return try {
        val text = intent.getCharSequenceExtra(Intent.EXTRA_TEXT) ?: return null
        if (text.length > INPUT_LIMIT) null else playPackage(text.toString(), own, shared = true)
    } catch (_: RuntimeException) {
        null
    }
}

// This is the only exported share component. Never forward the incoming intent or its grants.
class ShareActivity : Activity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        if (savedInstanceState == null) {
            val pkg = sharedPackage(intent, packageName)
            if (pkg == null) Toast.makeText(this, R.string.track_bad_link, Toast.LENGTH_LONG).show()
            else startActivity(Intent(this, ConfirmActivity::class.java)
                .putExtra("packageName", pkg).addFlags(Intent.FLAG_ACTIVITY_NEW_TASK or Intent.FLAG_ACTIVITY_MULTIPLE_TASK))
        }
        finish()
    }
}

@AndroidEntryPoint
class ConfirmActivity : ComponentActivity() {
    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        val pkg = intent.getStringExtra("packageName") ?: return finish()
        enableEdgeToEdge()
        setContent {
            val main: MainViewModel = hiltViewModel()
            val ready by main.onboardingDone.collectAsStateWithLifecycle()
            val color by main.useDynamicColor.collectAsStateWithLifecycle()
            var detail by rememberSaveable { mutableStateOf(false) }
            BetaScoutTheme(useDynamicColor = color) {
                when {
                    ready == null -> Unit
                    ready == false -> Surface { OnboardingScreen(onDone = main::completeOnboarding) }
                    detail -> AppDetailScreen(onBack = ::finish)
                    else -> {
                        val model: TrackingModel = hiltViewModel()
                        val tracking = model.tracking
                        val selection by tracking.selection.collectAsStateWithLifecycle()
                        var started by remember { mutableStateOf(false) }
                        LaunchedEffect(selection, started) {
                            if (!started) {
                                if (tracking.selection.value == null) tracking.select(SearchRow(pkg, pkg))
                                started = true
                            } else if (tracking.selection.value == null && !detail) finish()
                        }
                        TrackingSheet(tracking, LocalConfiguration.current.locales[0],
                            open = { detail = true }, dismiss = ::finish)
                    }
                }
            }
        }
    }
}
