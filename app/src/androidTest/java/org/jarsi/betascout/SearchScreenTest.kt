package org.jarsi.betascout

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.*
import java.util.Locale
import kotlinx.coroutines.flow.*
import org.jarsi.betascout.data.settings.SessionRead
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.theme.BetaScoutTheme
import java.util.concurrent.atomic.AtomicReference
import org.jarsi.betascout.ui.applist.StatusBadge
import org.jarsi.betascout.ui.search.*
import org.junit.Assert.*
import org.junit.Test

class SearchScreenTest {
    @Test fun trackingSheetConfirmsOnceAndKeepsTheResult() {
        for ((failure, message) in listOf(
            null to R.string.not_checked,
            DataError.ScanInProgress() to R.string.account_scan_in_progress,
            DataError.ScanBlocked(Long.MAX_VALUE) to R.string.account_scan_blocked,
            DataError.NeedsLogin() to R.string.account_relogin,
            Exception("fetch") to R.string.detail_check_failed,
            null to R.string.track_limit,
        )) {
            val repo = SheetRepository().apply {
                error = failure
                if (message == R.string.track_limit) result = AddResult.LIMIT
            }
            val owner = PlaySession("fixture@example.com", "fixture", 1)
            val session = MutableStateFlow<PlaySession?>(owner)
            CatalogSurface().show({
                val scope = rememberCoroutineScope()
                val tracking = remember {
                    Tracking(scope, repo, flowOf(null), { SessionRead.Present(owner) }, { session.value = null }, session)
                }
                LaunchedEffect(Unit) { tracking.select(SearchRow(repo.pkg, "Fixture")) }
                BetaScoutTheme { TrackingSheet(tracking, Locale.US, {}) }
            }) {
                label(R.string.search_absent)
                val track = context.getString(R.string.track_app)
                await { node -> node.text?.toString() == track &&
                    generateSequence(node) { it.parent }.any { it.isClickable && it.isEnabled } }
                assertEquals(0, repo.adds.get())
                click(R.string.track_app)
                label(message)
                val limit = message == R.string.track_limit
                if (!limit) label(R.string.tracked_app)
                assertEquals(1, repo.adds.get())
                assertEquals(if (limit) 0 else 1, repo.checks.get())
            }
        }
    }

    @Test fun offerAndKeyboardHaveSeparateActions() {
        val calls = java.util.concurrent.atomic.AtomicInteger()
        val words = mutableStateOf("fixture")
        val enabled = mutableStateOf(false)
        CatalogSurface().show({
            SearchContent(SearchState(words.value, loading = false, play = PlayState(enabled.value)), Locale.US,
                { words.value = it }, {}, { calls.incrementAndGet() }, { enabled.value = true })
        }) {
            click(R.string.search_enable)
            label(R.string.search_how)
            assertEquals(0, calls.get())
            val field = await { it.isEditable }
            assertTrue(field.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "another")
            }
            assertTrue(field.refresh() && field.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            val edited = await { it.isEditable && "another" in it.text?.toString().orEmpty() }
            assertEquals(0, calls.get())
            if (android.os.Build.VERSION.SDK_INT >= 30) {
                assertTrue(edited.performAction(AccessibilityNodeInfo.AccessibilityAction.ACTION_IME_ENTER.id))
                await { calls.get() == 1 && it.isEditable }
            }
            hideKeyboard()
        }
    }

    @Test fun typedResultsOpenDetailOrFacts() {
        val opened = AtomicReference<String>()
        val phone = SearchRow("org.phone", "Phone result")
        val item = SearchRow("org.cat", "Catalog result", "Developer", StatusBadge.BETA, 20818)
        CatalogSurface().show({
            var words by remember { mutableStateOf("") }
            val matches = if (words == "result") Matches(listOf(phone), listOf(item)) else Matches()
            SearchContent(SearchState(words, matches, false), Locale.US, { words = it }, opened::set)
        }) {
            val args = Bundle().apply {
                putCharSequence(AccessibilityNodeInfo.ACTION_ARGUMENT_SET_TEXT_CHARSEQUENCE, "result")
            }
            assertTrue(await { it.isEditable }.performAction(AccessibilityNodeInfo.ACTION_SET_TEXT, args))
            hideKeyboard()
            fun clickRow(name: String) {
                val row = await { name in it.text?.toString().orEmpty() }
                val target = generateSequence(row) { it.parent }.first { it.refresh() && it.isClickable }
                assertTrue(target.performAction(AccessibilityNodeInfo.ACTION_CLICK))
            }
            clickRow(phone.name)
            await { opened.get() == phone.pkg && item.name in it.text?.toString().orEmpty() }
            clickRow(item.name)
            label(R.string.search_known)
            await { it.text?.toString() == item.pkg }
            await { "Dec 31, 2026" in it.text?.toString().orEmpty() }
            label(R.string.open_play_page)
        }
    }
}
