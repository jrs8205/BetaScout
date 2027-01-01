package org.jarsi.betascout.ui.search

import java.util.Locale
import kotlinx.coroutines.test.runTest
import org.jarsi.betascout.data.betadb.*
import org.jarsi.betascout.domain.*
import org.jarsi.betascout.ui.applist.StatusBadge
import org.junit.Assert.*
import org.junit.Test

class SearchIndexTest {
    private val fi = Locale.forLanguageTag("fi")
    private fun app(id: String, hidden: Boolean = false) =
        AppBetaOverview(InstalledAppInfo(id, "Phone", null, 1, null, hidden, false, 1),
            BetaProgramInfo(id, "Phone"))

    private fun index(vararg names: String): SearchIndex {
        val programs = names.mapIndexed { i, name -> BetaProgramInfo("org.p$i", name) }
        return SearchIndex(listOf(app("org.p0"), app("org.p1", true)),
            CatalogIndex(CatalogServer(), null, programs.associateBy { it.packageName },
                mapOf("org.p2" to CatalogDetails(developer = "Studio", verifiedDay = 20818))), "org.self")
    }

    @Test fun rankBothFieldsAndKeepAccentsAndPunctuationLiteral() = runTest {
        val index = index("Alias", "Hidden", "AXy", "Xy", "B xy", "xyZ", "ä_%", "xyA")
        assertEquals(listOf("Xy", "xyA", "xyZ", "B xy", "AXy"),
            index.search(" XY ", fi).catalog.map { it.name })
        assertEquals("ä_%", index.search("Ä_%", fi).catalog.single().name)
        assertEquals("AXy", index.search("org.p2", fi).catalog.single().name)
        assertEquals(Matches(), index.search(" ", fi))
        assertEquals(Matches(), index.search("Studio", fi))
        assertEquals(Matches(), index.search("a_%", fi))
    }

    @Test fun localIdentityWinsBeforeOverflowAndBeforePlay() = runTest {
        val extra = listOf("org.p1","org.p0","org.p2","org.self","org.p3","org.new","org.new")
            .map { SearchRow(it, "Other") }
        val found = index("Alias", "Hidden", "Name", "Alias").search("alias", fi, extra)
        assertEquals("Phone", found.phone.single().name)
        assertEquals(StatusBadge.BETA, found.phone.single().badge)
        assertEquals(listOf("org.p3","org.p2"), found.catalog.map { it.pkg })
        assertEquals("Studio", found.sheet("org.p2")?.developer)
        assertEquals(20818L, found.sheet("org.p2")?.day)
        assertEquals(SearchRow("org.new", "Other"), found.play.single())
        assertNull(found.sheet("org.p0"))
        for (n in listOf(49, 50, 51, 25000)) {
            val many = index(*Array(n + 2) { "Same" }).search("same", fi, listOf(SearchRow("org.p9","Other")))
            assertEquals(minOf(n, 50), many.catalog.size)
            assertEquals(n > 50, many.more)
            assertTrue(many.play.isEmpty())
        }
    }

    @Test fun phoneMatchesIgnoreMembershipAndUsePackageOrLabel() = runTest {
        val apps = listOf(app("org.telegram.messenger"), app("org.second").copy(betaProgram = null))
        val index = SearchIndex(apps, null, "org.self")
        assertEquals(2, index.search("PHONE", fi).phone.size)
        assertEquals("org.telegram.messenger", index.search("MESSENGER", fi).phone.single().pkg)
        assertTrue(index.search("signal", fi).phone.isEmpty())
    }

    @Test fun dateIsAnEpochDayAndCanBeAbsent() {
        assertEquals("31.12.2026", verifiedDate(20818, fi))
        assertEquals("Jan 1, 1970", verifiedDate(0, Locale.US))
        for (day in listOf(null, -1L, Long.MAX_VALUE)) assertNull(verifiedDate(day, fi))
    }
}
