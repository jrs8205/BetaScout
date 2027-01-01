package org.jarsi.betascout.data.remote

import org.jsoup.Jsoup
import org.junit.Assert.*
import org.junit.Test

class PublicResultsTest {
    private fun fixture(name: String) = javaClass.getResource("/search/s_$name.html")!!.readText()
    private val page = fixture("d_wa")
    private fun parse(text: String) = PublicResults.parse(text)
    private fun replaceData(json: String) = page.substringBefore("data:") + "data:" + json + ", sideChannel: {}});</script>"

    @Test fun orderMatchesIndependentLinksAndFeaturedDeveloperSurvives() {
        for (name in listOf("d_en", "d_fi", "d_wa", "m_en", "m_fi")) {
            val html = fixture(name)
            val ids = Jsoup.parse(html).select("a[href]").map { it.attr("href").substringAfter("?id=") }
            val hits = parse(html).hits
            assertEquals(20, ids.distinct().size)
            assertEquals(ids, hits.map { it.pkg })
            assertTrue(hits.all { it.title.isNotBlank() && !it.developer.isNullOrBlank() })
        }
        assertEquals(PlayHit("com.whatsapp", "WhatsApp", "WhatsApp LLC"), parse(page).hits.first())
        assertEquals("Signal Foundation", parse(fixture("m_fi")).hits.first().developer)
    }

    @Test fun noResultsInBothLanguagesNeedsTheCompleteNotice() {
        for (lang in listOf("en", "fi")) {
            val empty = fixture("empty_$lang")
            assertEquals(PlayPage(), parse(empty))
            for (changed in listOf(empty.replace(",null,2]", ",null,9]"),
                empty.replace("null,[],0", "null,[1],0"), empty.replace("<b>", ""),
                empty.replace("null,[],0", "null,[],1"),
                empty.replace(",null,1]", ",null,9]"))) {
                assertEquals(Trouble.UNKNOWN_LAYOUT, parse(changed).trouble)
            }
        }
    }

    @Test fun distinctMobileAndDesktopRequestProfiles() {
        for (lang in listOf("en", "fi")) {
            assertTrue("[5,[20,20]]" in fixture("m_$lang"))
            assertTrue("[8,[20,50]]" in fixture("d_$lang"))
            assertEquals(parse(fixture("m_$lang")), parse(fixture("d_$lang")))
        }
    }

    @Test fun distinguishConfirmedEmptyConsentAndUnknown() {
        assertEquals(Trouble.UNKNOWN_LAYOUT, parse(replaceData("[[null,[[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[]]]]]]")).trouble)
        val consent = """<form action="https://consent.google.com/save"></form>"""
        assertEquals(Trouble.BLOCKED, parse(consent).trouble)
        for (bad in listOf("", "<a href='/store/apps/details?id=com.fake'>", page.take(500),
            page.replace("lGYRle", "other"), replaceData("[[null,[]]]"), page + page,
            replaceData("[".repeat(50) + "]".repeat(50)))) {
            assertEquals(Trouble.UNKNOWN_LAYOUT, parse(bad).trouble)
        }
    }

    @Test fun skipInvalidAndDuplicateEvenWhenKeysChange() {
        val shifted = page.replace("ds:4", "ds:13")
            .replace("WhatsApp LLC", "Name ] \\\" [")
        assertEquals("Name ] \" [", parse(shifted).hits.first().developer)
        for (id in listOf("x", "org.x&", "com.whatsapp.w4b")) {
            val hits = parse(shifted.replace("\"com.whatsapp\"", "\"$id\"")).hits
            assertEquals(19, hits.size)
            assertEquals("com.whatsapp.w4b", hits.first().pkg)
        }
    }

    @Test fun capEvenIfMoreRowsAreReturned() {
        val rows = (1..25).joinToString(",") { """[[["com.app$it",7],null,null,"Title $it"]]""" }
        val result = parse(replaceData("[[null,[[null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,null,[[$rows]]]]]]"))
        assertEquals((1..20).map { "com.app$it" }, result.hits.map { it.pkg })
        assertNull(result.hits.first().developer)
    }
}
