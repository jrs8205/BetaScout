package org.jarsi.betascout.domain

import org.junit.Assert.*
import org.junit.Test

class PlayLinkTest {
    private val details = "https://play.google.com/store/apps/details?id=org.demo"
    private val testing = "https://play.google.com/apps/testing/org.demo"

    @Test fun embeddedOrPartialLinksAreLocalOnly() {
        val cases = listOf(
            "url=play.google.com/apps/testing/a.b", "xPLAY.GOOGLE.COM/", "🎯play.google.com/…",
            "https%253A%252F%252Fplay.google.com%252Fapps%252Ftesting%252Fa.b",
            "(play.google.com/apps/testing/a.b)", "\"play.google.com/store/apps/details?id=a.b\"",
            "\u200Bplay.google.com/apps/testing/a.b", "see play.google.com/store/apps/details?id=a.b",
            "«PLAY.GOOGLE.COM/apps/testing/a.b»", "<play.google.com/store/apps/details?id=a.b>",
            "https%3A%2F%2Fplay.google.com%2Fstore%2Fapps%2Fdetails%3Fid%3Da.b",
            "see play.google.comexample", "\u2066play.google.comstore",
            "https://", "://", "http://", "https%3a%2f%2fplay.google.com%2f…",
        )
        for (text in cases) {
            assertTrue(text, localInput(text))
            assertNull(text, playPackage(text, "own"))
        }
    }

    @Test fun countEveryPlayLinkEvenWhenGluedToText() {
        val a = "https://play.google.com/store/apps/details?id=a.b"
        val c = "https://play.google.com/store/apps/details?id=c.d"
        for ((text, expected) in listOf(
            "https://evil.example/?u=$a" to null, "See https://example.com/$c." to null,
            "Old:$a New: $c" to null, "Old:$a,New:$c" to null, "App:$a" to "a.b",
            "\u200E$a" to "a.b", "\u200F$c." to "c.d", "Link:($a)." to "a.b",
            "https://example.org App:$c" to "c.d", "$a \u2066$c\u2069" to null,
        )) assertEquals(text, expected, playPackage(text, "own", shared = true))
    }

    @Test fun ordinaryPunctuationIsSearchable() {
        for (words in listOf("Twitter/X", "3G/4G", "AC/DC", "draw \\ edit", "www.name", "market: prices")) {
            assertFalse(words, localInput(words))
        }
        for (text in listOf(details, "play.google.com/apps/testing/foo", "https://example.org", "Try $testing")) {
            assertTrue(text, localInput(text))
        }
    }

    @Test fun shareBoundaryAndAnotherUrlInProse() {
        assertEquals("org.demo", playPackage(details.padStart(4096), "own", true))
        assertNull(playPackage(details.padStart(4097), "own", true))
        for (text in listOf("www.example.org $details", "$details https://example.org",
            "Friendly For Twitter/X $details", "($details)", "“$testing”", "[$details],",
            "Try $testing.", "App: <$testing>", "'$details',", "«$testing»", "$details,")) {
            assertEquals(text, "org.demo", playPackage(text, "own", true))
        }
        assertNull(playPackage("($details), $testing.", "own", true))
        assertNull(playPackage("https://example.org", "own", true))
    }

    @Test fun extractOnePackageOnly() {
        for (link in listOf(details + "&hl=en", testing + "?utm_source=test")) {
            assertTrue(localInput(link))
            assertEquals("org.demo", playPackage(" $link ", "own"))
            assertNull(playPackage("try $link", "own"))
            assertEquals("org.demo", playPackage("try $link", "own", true))
            assertNull(playPackage(link, "org.demo"))
        }
        for (bad in listOf(details + "&id=org.demo", details + "&%69d=x", "$details $testing",
            testing + "/extra", testing + "%2F", testing + "#bad", details.replace("https", "http"),
            details.replace(".com", ".com.evil"), testing.replace(".com", ".com:80"),
            testing.replace("play.", "me@play."), testing + "?a=%", "x".repeat(4096) + " " + details)) {
            assertTrue(localInput(bad))
            assertNull(bad, playPackage(bad, "own", true))
            assertNull(bad, playPackage(bad, "own"))
        }
        assertFalse(localInput("example words"))
    }
}
