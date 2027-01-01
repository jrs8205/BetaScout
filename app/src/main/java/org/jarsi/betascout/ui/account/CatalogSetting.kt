package org.jarsi.betascout.ui.account

import android.widget.Toast
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.relocation.BringIntoViewRequester
import androidx.compose.foundation.relocation.bringIntoViewRequester
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.ArrowDropDown
import androidx.compose.ui.draw.rotate
import androidx.compose.ui.platform.LocalContext
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import org.jarsi.betascout.ui.components.openCatalogGuide
import org.jarsi.betascout.ui.components.openInBrowser
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalSoftwareKeyboardController
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.window.Dialog
import androidx.compose.ui.window.DialogProperties
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.ui.Modifier
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.unit.dp
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import javax.inject.Inject
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.*
import kotlinx.coroutines.launch
import org.jarsi.betascout.R
import org.jarsi.betascout.data.betadb.*
import org.jarsi.betascout.data.remote.*
import org.jarsi.betascout.data.settings.SettingsRepository

@HiltViewModel
class CatalogSettingsModel @Inject constructor(
    private val settings: SettingsRepository,
    private val service: CatalogService,
) : ViewModel() {
    val choice = settings.catalogChoice.stateIn(viewModelScope, SharingStarted.Eagerly, null)
    val status = service.status
    var sharingFailed by mutableStateOf(false)
        private set
    var failed by mutableStateOf(false)
        private set
    var busy by mutableStateOf(false)
        private set

    fun share(server: CatalogServer, enabled: Boolean) = update(sharing = true) {
        settings.setShareDiscoveries(enabled, server)
    }

    fun retry() = update(refresh = true) { service.refresh() }

    fun save(server: CatalogServer, draft: String, close: () -> Unit) = update {
        service.save(server, draft)
        close()
    }

    private fun update(refresh: Boolean = false, sharing: Boolean = false, action: suspend () -> Unit) {
        if (busy) return
        busy = true
        failed = false
        sharingFailed = false
        viewModelScope.launch {
            try {
                action()
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // Refresh failures already have their own status and retry line.
                sharingFailed = sharing
                failed = !sharing && !refresh
            } finally {
                busy = false
            }
        }
    }
}

@Composable
internal fun AdvancedSettings(choice: CatalogChoice?, model: CatalogSettingsModel) {
    var expanded by remember { mutableStateOf(false) }
    val description = stringResource(if (expanded) R.string.catalog_expanded else R.string.catalog_collapsed)
    val section = remember { BringIntoViewRequester() }
    Column(Modifier.fillMaxWidth().bringIntoViewRequester(section), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        TextButton(
            onClick = { expanded = !expanded },
            modifier = Modifier.fillMaxWidth().heightIn(min = 48.dp).semantics { stateDescription = description },
        ) {
            Text(stringResource(R.string.catalog_advanced), Modifier.weight(1f))
            Icon(Icons.Default.ArrowDropDown, contentDescription = null, modifier = Modifier.rotate(if (expanded) 180f else 0f))
        }
        if (expanded) {
            CatalogSetting(choice, model)
            LaunchedEffect(Unit) { section.bringIntoView() }
        }
    }
}

@Composable
private fun CatalogSetting(choice: CatalogChoice?, model: CatalogSettingsModel) {
    val status by model.status.collectAsStateWithLifecycle()
    val server = choice?.server
    val message = when {
        choice?.pending == true -> R.string.catalog_pending
        model.failed -> R.string.catalog_failed
        choice == null -> R.string.catalog_loading
        status == CatalogStatus.INCOMPATIBLE -> R.string.catalog_incompatible
        status == CatalogStatus.OFFLINE -> R.string.catalog_offline
        else -> null
    }
    var editing by rememberSaveable { mutableStateOf(false) }
    Card(
        modifier = Modifier.fillMaxWidth(),
        enabled = server != null,
        onClick = { editing = true },
        shape = MaterialTheme.shapes.large,
        colors = CardDefaults.cardColors(containerColor = MaterialTheme.colorScheme.surfaceContainer),
    ) {
        Column(Modifier.padding(16.dp), verticalArrangement = Arrangement.spacedBy(6.dp)) {
            Text(stringResource(R.string.catalog_server), style = MaterialTheme.typography.titleSmall)
            if (server != null) {
                val name = if (server.base == DEFAULT_CATALOG) stringResource(R.string.catalog_default) else server.base
                Text(name, style = MaterialTheme.typography.bodyMedium)
            }
            if (message != null) Text(stringResource(message), style = MaterialTheme.typography.bodySmall)
        }
    }
    if (message != null) {
        TextButton(onClick = model::retry, enabled = !model.busy) { Text(stringResource(R.string.retry)) }
    }
    if (editing && server != null) {
        CatalogEditor(server, message, model.busy, { editing = false }) {
            model.save(server, it) { editing = false }
        }
    }
}

@Composable
internal fun CatalogEditor(
    server: CatalogServer,
    message: Int?,
    busy: Boolean,
    close: () -> Unit,
    save: (String) -> Unit,
) {
    var draft by rememberSaveable(server.revision) { mutableStateOf(server.base) }
    var submitted by rememberSaveable { mutableStateOf(false) }
    val reason = if (submitted) CatalogAddress.error(draft) else null
    val density = LocalDensity.current
    Dialog(
        onDismissRequest = { if (!busy) close() },
        properties = DialogProperties(usePlatformDefaultWidth = false, decorFitsSystemWindows = false),
    ) {
        CompositionLocalProvider(LocalDensity provides density) {
            val focus = LocalFocusManager.current
            val keyboard = LocalSoftwareKeyboardController.current
            Surface(
                modifier = Modifier.safeDrawingPadding().padding(horizontal = 16.dp, vertical = 4.dp)
                    .widthIn(max = 560.dp).fillMaxWidth(),
                shape = MaterialTheme.shapes.extraLarge,
                color = MaterialTheme.colorScheme.surfaceContainerHigh,
            ) {
                Column(Modifier.padding(horizontal = 16.dp, vertical = 8.dp)) {
                    // Only the form scrolls. Reserve the full button row
                    // before measuring the form against the space above the IME.
                    Column(
                        Modifier.weight(1f, fill = false).verticalScroll(rememberScrollState()),
                        verticalArrangement = Arrangement.spacedBy(8.dp),
                    ) {
                        Text(stringResource(R.string.catalog_server), style = MaterialTheme.typography.titleLarge)
                        OutlinedTextField(
                            value = draft,
                            onValueChange = { draft = it },
                            label = { Text(stringResource(R.string.catalog_address)) },
                            singleLine = true,
                            enabled = !busy,
                            isError = reason != null,
                            modifier = Modifier.fillMaxWidth(),
                            keyboardOptions = KeyboardOptions(
                                keyboardType = KeyboardType.Uri,
                                capitalization = KeyboardCapitalization.None,
                                autoCorrectEnabled = false,
                                imeAction = ImeAction.Done,
                            ),
                            keyboardActions = KeyboardActions(onDone = {
                                keyboard?.hide()
                                focus.clearFocus()
                            }),
                        )
                        TextButton(onClick = { draft = DEFAULT_CATALOG }, enabled = !busy) {
                            Text(stringResource(R.string.catalog_restore))
                        }
                        Text(stringResource(R.string.catalog_help))
                        val context = LocalContext.current
                        TextButton(onClick = {
                            keyboard?.hide()
                            focus.clearFocus()
                            if (!openCatalogGuide(context::openInBrowser)) {
                                Toast.makeText(context, R.string.catalog_guide_failed, Toast.LENGTH_SHORT).show()
                            }
                        }) { Text(stringResource(R.string.catalog_guide)) }
                        Text(stringResource(R.string.catalog_warning))
                    }
                    (reason?.resource() ?: message?.takeIf { it == R.string.catalog_failed })?.let {
                        Text(stringResource(it), color = MaterialTheme.colorScheme.error,
                            modifier = Modifier.heightIn(max = 112.dp).verticalScroll(rememberScrollState()))
                    }
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.End) {
                        TextButton(onClick = close, enabled = !busy, modifier = Modifier.weight(1f, fill = false)) {
                            Text(stringResource(R.string.catalog_cancel))
                        }
                        TextButton(onClick = {
                            keyboard?.hide()
                            focus.clearFocus()
                            submitted = true
                            if (CatalogAddress.error(draft) == null) save(draft)
                        }, enabled = !busy, modifier = Modifier.weight(1f, fill = false)) {
                            Text(stringResource(R.string.catalog_save))
                        }
                    }
                }
            }
        }
    }
}

private fun AddressError.resource() = when (this) {
    AddressError.LENGTH -> R.string.catalog_length
    AddressError.HTTPS -> R.string.catalog_https
    AddressError.HOST -> R.string.catalog_host
    AddressError.USER -> R.string.catalog_user
    AddressError.QUERY -> R.string.catalog_query
    AddressError.FRAGMENT -> R.string.catalog_fragment
    AddressError.PORT -> R.string.catalog_port
    AddressError.PATH -> R.string.catalog_path
}
