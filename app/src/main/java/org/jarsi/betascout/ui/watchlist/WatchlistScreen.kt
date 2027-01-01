package org.jarsi.betascout.ui.watchlist

import org.jarsi.betascout.ui.applist.message
import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.material3.Card
import androidx.compose.material3.CardDefaults
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.TopAppBar
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.hilt.navigation.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.text.DateFormat
import java.util.Date
import org.jarsi.betascout.R
import org.jarsi.betascout.ui.scan.ScanProgressStrip
import org.jarsi.betascout.ui.scan.ScanStatusViewModel
import org.jarsi.betascout.ui.scan.showStrip
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.domain.BetaLinkBuilder
import org.jarsi.betascout.ui.components.AppIcon
import org.jarsi.betascout.ui.applist.statusLineRes
import org.jarsi.betascout.ui.components.NameAndStatus
import org.jarsi.betascout.ui.components.openUrl

@Composable
fun WatchlistScreen(
    onAppClick: (String) -> Unit,
    scanViewModel: ScanStatusViewModel,
    onOpenScan: (String) -> Unit,
    viewModel: WatchlistViewModel = hiltViewModel(),
) {
    val uiState by viewModel.uiState.collectAsStateWithLifecycle()
    androidx.lifecycle.compose.LifecycleResumeEffect(viewModel) {
        viewModel.refresh()
        onPauseOrDispose { }
    }
    val scan by scanViewModel.state.collectAsStateWithLifecycle()
    WatchlistContent(
        uiState = uiState,
        progress = {
            if (scan.showStrip) ScanProgressStrip(
                scan, { scanViewModel.cancel(scan) }, onOpenScan, Modifier.padding(horizontal = 16.dp),
            )
        },
        onAppClick = onAppClick,
        onCheckNow = viewModel::markChecked,
    )
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun WatchlistContent(
    uiState: WatchlistUiState,
    progress: @Composable () -> Unit,
    onAppClick: (String) -> Unit,
    onCheckNow: (String) -> Unit,
) {
    Scaffold(
        topBar = {
            Column {
                TopAppBar(title = { Text(stringResource(R.string.watchlist_title)) })
                progress()
            }
        },
    ) { padding ->
        when {
            uiState.isLoading -> Box(
                Modifier.fillMaxSize().padding(padding),
                contentAlignment = Alignment.Center,
            ) { CircularProgressIndicator() }

            uiState.apps.isEmpty() -> Box(
                Modifier.fillMaxSize().padding(padding).padding(24.dp),
                contentAlignment = Alignment.Center,
            ) { Text(stringResource(R.string.watchlist_empty)) }

            else -> LazyColumn(
                modifier = Modifier.fillMaxSize().padding(padding),
                contentPadding = PaddingValues(16.dp),
                verticalArrangement = Arrangement.spacedBy(6.dp),
            ) {
                items(uiState.apps, key = { it.app.packageName }) { row ->
                    WatchedAppRow(
                        row = row,
                        onClick = { onAppClick(row.app.packageName) },
                        onCheckNow = { onCheckNow(row.app.packageName) },
                    )
                }
            }
        }
    }
}

@Composable
private fun WatchedAppRow(
    row: AppBetaOverview,
    onClick: () -> Unit,
    onCheckNow: () -> Unit,
) {
    val context = LocalContext.current
    val dateFormat = remember { DateFormat.getDateTimeInstance(DateFormat.MEDIUM, DateFormat.SHORT) }
    val status = row.userStatus

    Card(
        modifier = Modifier.fillMaxWidth().clickable(onClick = onClick),
        shape = MaterialTheme.shapes.medium,
        colors = CardDefaults.cardColors(
            containerColor = MaterialTheme.colorScheme.surfaceContainer,
        ),
    ) {
        Row(
            modifier = Modifier
                .fillMaxWidth()
                .padding(horizontal = 12.dp, vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(12.dp),
        ) {
            AppIcon(label = row.app.label, installed = row.installation != null, packageName = row.app.packageName, contentDescription = null)

            NameAndStatus(
                gap = 12.dp,
                modifier = Modifier.weight(1f),
                name = {
                    Column {
                        Text(
                            text = row.app.label,
                            style = MaterialTheme.typography.bodyLarge,
                            maxLines = 1,
                            overflow = TextOverflow.Ellipsis,
                        )
                        Text(
                            text = if (row.installation == null) stringResource(R.string.search_absent)
                                else stringResource(R.string.interval_line, status?.reminderIntervalDays ?: 7),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                        if (row.installation == null) {
                            row.checkFeedback?.let { Text(stringResource(it.message), style = MaterialTheme.typography.bodySmall) }
                            Text(stringResource(row.statusLineRes()), style = MaterialTheme.typography.bodySmall)
                        } else Text(
                            text = status?.lastCheckedByUser
                                ?.let { stringResource(R.string.last_checked, dateFormat.format(Date(it))) }
                                ?: stringResource(R.string.never_checked),
                            style = MaterialTheme.typography.bodySmall,
                            color = MaterialTheme.colorScheme.onSurfaceVariant,
                        )
                    }
                },
            ) {
                TextButton(
                    onClick = {
                        // Checking = opening the beta page yourself; stamp it as checked.
                        openUrl(
                            context,
                            row.betaProgram?.testingUrl ?: BetaLinkBuilder.testingUrl(row.app.packageName),
                        )
                        onCheckNow()
                    },
                ) { Text(stringResource(R.string.check_now)) }
            }
        }
    }
}
