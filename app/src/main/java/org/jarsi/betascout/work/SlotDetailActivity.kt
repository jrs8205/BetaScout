package org.jarsi.betascout.work

import android.os.Bundle
import android.widget.Toast
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.activity.enableEdgeToEdge
import androidx.activity.viewModels
import androidx.compose.runtime.getValue
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.SavedStateHandle
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.lifecycleScope
import dagger.hilt.android.AndroidEntryPoint
import javax.inject.Inject
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import org.jarsi.betascout.MainViewModel
import org.jarsi.betascout.R
import org.jarsi.betascout.data.settings.SessionStanding
import org.jarsi.betascout.data.settings.SettingsRepository
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.appdetail.AppDetailScreen
import org.jarsi.betascout.ui.theme.BetaScoutTheme

@AndroidEntryPoint
class SlotDetailActivity : ComponentActivity() {
    @Inject lateinit var repository: AppRepository
    @Inject lateinit var settings: SettingsRepository

    private val entry: SlotEntry by viewModels()

    override fun onCreate(savedInstanceState: Bundle?) {
        super.onCreate(savedInstanceState)
        enableEdgeToEdge()
        lifecycleScope.launch {
            val parts = intent.data?.pathSegments.orEmpty()
            val pkg = intent.getStringExtra("packageName")
            val error = if (parts.size != 3 || parts[0] != pkg) R.string.app_not_found
            else entry.validate(parts[1], parts[2],
                { repository.getApps().find { it.app.packageName == pkg } },
                { settings.playSession.first() }, settings::readSessionStanding)
            if (error != null) {
                Toast.makeText(this@SlotDetailActivity, error, Toast.LENGTH_SHORT).show()
                finish()
                return@launch
            }
            setContent {
                val main: MainViewModel = hiltViewModel()
                val color by main.useDynamicColor.collectAsStateWithLifecycle()
                BetaScoutTheme(useDynamicColor = color) { AppDetailScreen(onBack = ::finish) }
            }
        }
    }
}

// A notification identifies the watch and account at entry. Later observations can change.
internal class SlotEntry(private val saved: SavedStateHandle) : ViewModel() {
    suspend fun validate(
        id: String, generation: String,
        currentRow: suspend () -> AppBetaOverview?, currentSession: suspend () -> PlaySession?,
        standing: suspend () -> SessionStanding?,
    ): Int? {
        if (saved.get<Boolean>("validated") == true) return null
        val row = currentRow() ?: return R.string.app_not_found
        if (row.trackId != id || row.userStatus?.watching != true) return R.string.app_not_found
        val session = currentSession() ?: return if (standing() == SessionStanding.EXPIRED)
            R.string.account_relogin else R.string.account_signin
        if (generation != session.generation.toString()) return R.string.app_not_found
        saved["validated"] = true
        return null
    }
}
