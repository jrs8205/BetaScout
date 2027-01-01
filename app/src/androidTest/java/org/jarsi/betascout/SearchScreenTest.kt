package org.jarsi.betascout

import android.os.Bundle
import android.view.accessibility.AccessibilityNodeInfo
import androidx.compose.runtime.*
import java.util.Locale
import java.util.concurrent.atomic.AtomicReference
import org.jarsi.betascout.ui.applist.StatusBadge
import org.jarsi.betascout.ui.search.*
import org.junit.Assert.*
import org.junit.Test

class SearchScreenTest {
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
