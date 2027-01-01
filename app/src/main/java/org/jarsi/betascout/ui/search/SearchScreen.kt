package org.jarsi.betascout.ui.search

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.*
import androidx.compose.foundation.lazy.*
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.BasicTextField
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material.icons.Icons
import androidx.compose.material.icons.filled.Clear
import androidx.compose.material3.*
import androidx.compose.runtime.*
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.graphics.SolidColor
import androidx.compose.ui.platform.*
import androidx.compose.ui.res.stringResource
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.style.TextOverflow
import androidx.compose.ui.unit.dp
import androidx.lifecycle.compose.LifecycleResumeEffect
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import java.util.Locale
import org.jarsi.betascout.domain.localInput
import org.jarsi.betascout.domain.playPackage
import org.jarsi.betascout.R
import org.jarsi.betascout.ui.components.*

@Composable
internal fun SearchScreen(session: SearchSession, open: (String) -> Unit) {
    val locale = LocalConfiguration.current.locales[0]
    val state by session.state.collectAsStateWithLifecycle()
    LifecycleResumeEffect(session, locale) {
        session.resume(locale)
        onPauseOrDispose { session.pause() }
    }
    val model: TrackingModel = androidx.hilt.navigation.compose.hiltViewModel()
    val tracking = model.tracking
    val error by tracking.invalid.collectAsStateWithLifecycle()
    fun link(words: String) {
        val pkg = playPackage(words, model.own)
        if (pkg == null) tracking.invalid.value = true
        else tracking.select(SearchRow(pkg, pkg))
    }
    SearchContent(state, locale, { text ->
        tracking.invalid.value = false
        val paste = wholeLinkEdit(state.query, text)
        session.edit(if (text.length > org.jarsi.betascout.domain.INPUT_LIMIT) "" else text)
        if (paste || text.length > org.jarsi.betascout.domain.INPUT_LIMIT) link(text)
    }, open, takeFocus = session::takeTabFocus,
        submit = { if (localInput(state.query)) link(state.query) else session.submit() },
        enable = { session.play?.toggle(true) }, choose = tracking::select, invalid = error)
    TrackingSheet(tracking, locale, open)
}

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun SearchContent(
    state: SearchState,
    locale: Locale,
    edit: (String) -> Unit,
    open: (String) -> Unit,
    submit: () -> Unit = {},
    enable: () -> Unit = {},
    takeFocus: () -> Boolean = { false },
    choose: ((SearchRow) -> Unit)? = null,
    invalid: Boolean = false,
) {
    val keyboard = LocalSoftwareKeyboardController.current
    val focus = remember { FocusRequester() }
    val list = rememberLazyListState()
    var selected by remember(state.query) { mutableStateOf<String?>(null) }
    val matches = state.matches
    val sheet = matches.sheet(selected)
    LaunchedEffect(sheet) { if (sheet == null) selected = null }
    LaunchedEffect(Unit) { if (takeFocus()) focus.requestFocus() }
    Column(Modifier.fillMaxSize().imePadding().padding(horizontal = 12.dp)) {
        // Field contents stay in the task's model only.
        CompositionLocalProvider(LocalSaveableStateRegistry provides null) {
            Surface(shape = MaterialTheme.shapes.large, color = MaterialTheme.colorScheme.surfaceContainerHigh) {
                Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                    BasicTextField(
                        state.query, { list.requestScrollToItem(0); edit(it) },
                        Modifier.weight(1f).heightIn(min = 48.dp).focusRequester(focus).testTag("query"),
                        singleLine = true,
                        textStyle = MaterialTheme.typography.bodyLarge.copy(color = LocalContentColor.current),
                        cursorBrush = SolidColor(MaterialTheme.colorScheme.primary),
                        keyboardOptions = KeyboardOptions(autoCorrectEnabled = false, imeAction = ImeAction.Search),
                        keyboardActions = KeyboardActions(onSearch = { keyboard?.hide(); submit() }),
                        decorationBox = { input ->
                            Box(Modifier.padding(horizontal = 12.dp), contentAlignment = Alignment.CenterStart) {
                                if (state.query.isEmpty()) Text(stringResource(R.string.search_hint), maxLines = 1)
                                input()
                            }
                        },
                    )
                    if (state.query.isNotEmpty()) IconButton(onClick = {
                        edit("")
                        focus.requestFocus()
                        keyboard?.show()
                    }) { Icon(Icons.Default.Clear, stringResource(R.string.search_clear)) }
                }
            }
        }
        if (invalid) {
            Text(stringResource(R.string.track_bad_link), color = MaterialTheme.colorScheme.error)
        } else if (localInput(state.query)) {
            TextButton(onClick = submit) { Text(stringResource(R.string.track_details)) }
        } else if (state.query.isNotBlank() && (!state.loading || matches != Matches() || state.play.enabled != null)) {
            LazyColumn(Modifier.fillMaxWidth().testTag("results"), state = list) {
                fun section(title: Int, rows: List<SearchRow>, detail: Boolean = false) {
                    if (rows.isEmpty()) return
                    item("section$title") {
                        org.jarsi.betascout.ui.scan.SectionTitle(
                            stringResource(title) + " (" + String.format(locale, "%d", rows.size) + ")",
                            Modifier.padding(top = 6.dp),
                        )
                    }
                    items(rows, key = { it.pkg }) { row ->
                        SearchItem(row, title != R.string.search_phone) {
                            keyboard?.hide()
                            if (detail) open(row.pkg) else if (choose != null) choose(row) else selected = row.pkg
                        }
                    }
                }
                section(R.string.search_phone, matches.phone, detail = true)
                section(R.string.search_tracked, matches.tracked, detail = true)
                section(R.string.search_catalog, matches.catalog)
                if (matches.more) item { Text(stringResource(R.string.search_more)) }
                section(R.string.search_play, matches.play)
                if (state.loading) item { Text(stringResource(R.string.search_loading)) }
                if (state.unavailable) item { Text(stringResource(R.string.search_unavailable)) }
                if (state.noMatches) {
                    item { Text(stringResource(R.string.search_empty)) }
                }
                item("play_footer") { PlayFooter(state, locale, enable) }
            }
        } else if (state.query.isNotBlank()) Text(stringResource(R.string.search_loading))
    }
    if (sheet != null) {
        val density = LocalDensity.current
        ModalBottomSheet(onDismissRequest = { selected = null },
            sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
            CompositionLocalProvider(LocalDensity provides density) { Facts(sheet, locale) }
        }
    }
}

@Composable
private fun SearchItem(row: SearchRow, absent: Boolean, click: () -> Unit) {
    Row(Modifier.fillMaxWidth().heightIn(min = 48.dp).testTag("result:" + row.pkg).clickable(onClick = click),
        verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(6.dp)) {
        val secondary = row.developer ?: row.pkg
        val large = LocalDensity.current.fontScale >= 1.5f
        if (!large) {
            Surface(shape = MaterialTheme.shapes.medium, color = MaterialTheme.colorScheme.secondaryContainer,
                modifier = Modifier.size(36.dp).clearAndSetSemantics { }) {
                Box(contentAlignment = Alignment.Center) {
                    Text(row.name.firstOrNull()?.let { if (it.isHighSurrogate()) row.name.take(2) else it.uppercase() }.orEmpty(), style = MaterialTheme.typography.titleMedium)
                }
            }
        }
        NameAndStatus(
            gap = 6.dp,
            modifier = Modifier.weight(1f),
            name = {
                Column {
                    if (absent) Text(stringResource(R.string.search_absent), style = MaterialTheme.typography.labelSmall)
                    if (large) {
                        Text(row.name + " · " + secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = if (absent) MaterialTheme.typography.bodySmall else MaterialTheme.typography.bodyMedium)
                    } else {
                        Text(row.name, maxLines = 1, overflow = TextOverflow.Ellipsis)
                        Text(secondary, maxLines = 1, overflow = TextOverflow.Ellipsis,
                            style = MaterialTheme.typography.bodySmall)
                    }
                    row.feedback?.let { Text(stringResource(it), style = MaterialTheme.typography.bodySmall) }
                }
            },
        ) {
            row.badge?.let { StatusBadgeChip(it.style(MaterialTheme.colorScheme)) }
        }
    }
}

@Composable
internal fun PlayFeedback(result: PlayResult?) {
    val id = when (result) {
        PlayResult.COPIED -> R.string.play_copied
        PlayResult.INVALID -> R.string.play_invalid
        PlayResult.FAILED -> R.string.play_failed
        else -> return
    }
    Text(stringResource(id))
}

@Composable
internal fun Facts(row: SearchRow, locale: Locale, choice: Selection? = null,
    confirm: () -> Unit = {}, details: () -> Unit = {}) {
    val context = LocalContext.current
    var feedback by remember(row.pkg) { mutableStateOf<PlayResult?>(null) }
    Column(Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).padding(20.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp)) {
        Text(row.name, style = MaterialTheme.typography.titleLarge)
        row.developer?.let { Text(it) }
        Text(row.pkg)
        if (choice?.tracked == true || choice?.installed == true) {
            if (choice.tracked) Text(stringResource(R.string.tracked_app))
            choice.status?.let { Text(stringResource(it)) }
        } else Text(stringResource(if (row.badge != null) R.string.search_known else R.string.search_unknown))
        verifiedDate(row.day, locale)?.let { Text(stringResource(R.string.search_verified) + " · " + it) }
        if (choice?.installed != true) Text(stringResource(R.string.search_absent))
        if (choice != null) {
            choice.message?.let { Text(stringResource(it)) }
            if (!choice.installed) Text(stringResource(R.string.tracking_info), style = MaterialTheme.typography.bodySmall)
            if (choice.tracked || choice.installed) {
                Button(onClick = details) { Text(stringResource(R.string.track_details)) }
            }
            if (!choice.installed && (!choice.tracked || choice.retry)) {
                Button(onClick = confirm, enabled = !choice.busy) {
                    Text(stringResource(if (choice.retry) R.string.detail_check_status_now else R.string.track_app))
                }
            }
        }
        Row {
            Button(onClick = { feedback = openPlayPage(context, row.pkg) }) {
                Text(stringResource(R.string.open_play_page))
            }
        }
        PlayFeedback(feedback)
    }
}

// BasicTextField supplies replacement text, without a clipboard flag.
internal fun wholeLinkEdit(old: String, next: String): Boolean =
    localInput(next) && next.length > 1 &&
        (old.isEmpty() || (!next.startsWith(old) && !old.startsWith(next)) ||
            (!localInput(old) && next.length > old.length + 1))

@OptIn(ExperimentalMaterial3Api::class)
@Composable
internal fun TrackingSheet(tracking: Tracking, locale: Locale, open: (String) -> Unit,
    dismiss: () -> Unit = tracking::dismiss) {
    val selected by tracking.selection.collectAsStateWithLifecycle()
    val item = selected ?: return
    val density = LocalDensity.current
    val keyboard = LocalSoftwareKeyboardController.current
    LaunchedEffect(item.row.pkg) { keyboard?.hide() }
    ModalBottomSheet(onDismissRequest = dismiss,
        sheetState = rememberModalBottomSheetState(skipPartiallyExpanded = true)) {
        CompositionLocalProvider(LocalDensity provides density) {
            Facts(item.row, locale, item, tracking::confirm) {
                tracking.dismiss()
                open(item.row.pkg)
            }
        }
    }
}
