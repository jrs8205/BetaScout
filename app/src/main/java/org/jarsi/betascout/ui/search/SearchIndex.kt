package org.jarsi.betascout.ui.search

import org.jarsi.betascout.ui.applist.message
import java.text.Collator
import java.time.LocalDate
import java.time.format.DateTimeFormatter
import java.time.format.FormatStyle
import java.util.Locale
import java.util.PriorityQueue
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import org.jarsi.betascout.data.betadb.CatalogIndex
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.applist.StatusBadge
import org.jarsi.betascout.ui.applist.statusBadge

internal data class SearchRow(
    val pkg: String,
    val name: String,
    val developer: String? = null,
    val badge: StatusBadge? = null,
    val day: Long? = null,
    val feedback: Int? = null,
)

internal data class Matches(
    val phone: List<SearchRow> = emptyList(),
    val catalog: List<SearchRow> = emptyList(),
    val more: Boolean = false,
    val play: List<SearchRow> = emptyList(),
    val tracked: List<SearchRow> = emptyList(),
) {
    fun sheet(pkg: String?) = catalog.find { it.pkg == pkg } ?: play.find { it.pkg == pkg }
}

internal fun verifiedDate(day: Long?, locale: Locale): String? {
    if (day == null || day < 0 || day > LocalDate.of(9999, 12, 31).toEpochDay()) return null
    return LocalDate.ofEpochDay(day).format(DateTimeFormatter.ofLocalizedDate(FormatStyle.MEDIUM).withLocale(locale))
}

internal class SearchIndex(apps: List<AppBetaOverview>, catalog: CatalogIndex?, private val own: String) {
    private val installed = apps.associateBy { it.app.packageName }
    private val local = buildMap<String, Entry> {
        apps.forEach { app ->
            val id = app.app.packageName
            if (id != own && app.eligible) {
                val row = SearchRow(id, app.app.label, catalog?.details?.get(id)?.developer, app.statusBadge(),
                    feedback = app.checkFeedback?.message)
                put(id, Entry(row, catalog?.programs?.get(id)?.appName))
            }
        }
        catalog?.programs?.forEach { (id, program) ->
            if (id != own && id !in installed && isPackageName(id)) {
                val extra = catalog.details[id]
                val known = program.knownStatus != KnownBetaStatus.NO_PROGRAM
                put(id, Entry(SearchRow(id, program.appName, extra?.developer,
                    StatusBadge.BETA.takeIf { known }, extra?.verifiedDay?.takeIf { known })))
            }
        }
    }

    private class Entry(val row: SearchRow, alias: String? = null) {
        private val keys = listOfNotNull(row.name, row.pkg, alias).map { it.trim().lowercase() }
        fun rank(q: String) = keys.minOf { key ->
            when {
                key == q -> 0
                key.startsWith(q) -> 1
                !key.contains(q) -> 4
                key.indices.any { i -> i > 0 && !key[i - 1].isLetterOrDigit() && key.startsWith(q, i) } -> 2
                else -> 3
            }
        }
    }
    private data class Hit(val rank: Int, val row: SearchRow)

    suspend fun search(text: String, locale: Locale, remote: List<SearchRow> = emptyList()): Matches {
        val q = text.trim().lowercase()
        if (q.isEmpty()) return Matches()
        val collator = Collator.getInstance(locale)
        val order = compareBy<Hit> { it.rank }.thenComparator { a, b ->
            collator.compare(a.row.name, b.row.name)
        }.thenBy { it.row.pkg }
        val phone = mutableListOf<Hit>()
        val tracked = mutableListOf<Hit>()
        val best = PriorityQueue(order.reversed())
        var more = false
        val context = currentCoroutineContext()
        local.forEach { (id, entry) ->
            context.ensureActive()
            val rank = entry.rank(q)
            if (rank < 4) {
                val hit = Hit(rank, entry.row)
                if (installed[id]?.installation != null) phone += hit
                else if (id in installed) tracked += hit
                else {
                    best.add(hit)
                    if (best.size > 50) {
                        best.remove()
                        more = true
                    }
                }
            }
        }
        val watched = tracked.sortedWith(order).mapTo(mutableListOf()) { it.row }
        val apps = phone.sortedWith(order).mapTo(mutableListOf()) { it.row }
        val programs = best.sortedWith(order).mapTo(mutableListOf()) { it.row }
        val play = mutableListOf<SearchRow>()
        for (row in remote.distinctBy { it.pkg }.take(20)) {
            val id = row.pkg
            val known = local[id]
            when {
                id == own || !isPackageName(id) -> continue
                known == null -> if (id !in installed) play += row
                known.rank(q) < 4 -> continue // Includes matches outside the displayed 50.
                installed[id]?.installation != null -> apps += known.row
                id in installed -> watched += known.row
                programs.size < 50 -> programs += known.row
                else -> more = true
            }
        }
        return Matches(apps, programs, more, play, watched)
    }
}
