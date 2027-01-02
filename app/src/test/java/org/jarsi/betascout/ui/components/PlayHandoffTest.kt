package org.jarsi.betascout.ui.components

import android.content.ActivityNotFoundException
import org.jarsi.betascout.domain.BetaLinkBuilder
import org.junit.Assert.*
import org.junit.Test

class PlayHandoffTest {
    private val calls = mutableListOf<String>()
    private val web = "https://play.google.com/store/apps/details?id=com.sample"
    private val market = "com.android.vending market://details?id=com.sample"

    private fun open(step: Int, pkg: String = " com.sample ") = handoff(pkg,
        play = { target, uri ->
            calls += "$target $uri"
            if (step > 1) throw ActivityNotFoundException()
        },
        browser = {
            calls += it
            if (step > 2) throw SecurityException()
        },
        copy = {
            calls += "copy $it"
            if (step > 3) throw IllegalStateException()
        },
    )

    @Test fun exactSupportDestinationsAndPayPalFallback() {
        val expected = mapOf(
            SupportLink.INSTAGRAM to "https://www.instagram.com/jrs8205_developer/",
            SupportLink.GITHUB to "https://github.com/sponsors/jrs8205",
            SupportLink.COFFEE to "https://buymeacoffee.com/jrs8205",
            SupportLink.PAYPAL to "https://paypal.me/JarsiS",
        )
        for ((link, url) in expected) {
            calls.clear()
            assertTrue(link.open({ pkg, value -> calls += "$pkg $value" }, { calls += it }))
            val target = if (link == SupportLink.PAYPAL) "com.paypal.android.p2pmobile $url" else url
            assertEquals(listOf(target), calls)
        }
        for (error in listOf(ActivityNotFoundException(), SecurityException())) {
            calls.clear()
            assertTrue(SupportLink.PAYPAL.open({ _, _ -> throw error }, { calls += it }))
            assertEquals(listOf(expected[SupportLink.PAYPAL]), calls)
            assertFalse(SupportLink.PAYPAL.open({ _, _ -> throw error }, { throw error }))
        }
    }

    @Test fun catalogGuideOnlyUsesTheFixedBrowserPage() {
        assertTrue(openCatalogGuide { calls += it })
        assertEquals(listOf("https://github.com/jrs8205/BetaScout/blob/main/docs/self-hosting.md"), calls)
        assertFalse(openCatalogGuide { throw ActivityNotFoundException() })
        assertFalse(openCatalogGuide { throw SecurityException() })
    }

    @Test fun listingRequiresAGenericBrowserThatHandlesThisLink() {
        val a = BrowserCandidate("org.a", "View", 0, 0, true)
        val b = a.copy(packageName = "org.b")
        val store = a.copy(packageName = "org.store", authorities = 1)
        val others = listOf(store, a.copy(paths = 1), a.copy(authorities = null), b.copy(handlesListing = false))
        assertTrue(chooseBrowsers(others, store.packageName).isEmpty())
        assertEquals(listOf(a), chooseBrowsers(others + a, store.packageName))
        assertEquals(listOf(b), chooseBrowsers(listOf(a, store, b), b.packageName))
        assertEquals(listOf(a, b), chooseBrowsers(listOf(a, b, a, store), null))
        assertTrue(chooseBrowsers(emptyList(), null).isEmpty())
    }

    @Test fun wordsAreEncodedOnceForAllThreeDestinations() {
        val params = "q=%C3%A4%20%2B%25%26%23&c=apps"
        val expected = "https://play.google.com/store/search?$params&hl=pt-BR"
        val words = " ä +%&# "
        assertEquals(expected, BetaLinkBuilder.playSearch(words, "pt-BR"))
        assertThrows(IllegalArgumentException::class.java) { BetaLinkBuilder.playSearch(" ", "en") }
        val result = handoff(null, { target, link ->
            calls += "$target $link"
            throw SecurityException()
        }, { calls += it; throw ActivityNotFoundException() }, { calls += it }, words, "pt-BR")
        assertEquals(PlayResult.COPIED, result)
        assertEquals(listOf("com.android.vending market://search?$params", expected, expected), calls)
    }

    @Test fun onlyPlayFirst() {
        assertEquals(PlayResult.OPENED, open(1))
        assertEquals(listOf(market), calls)
    }

    @Test fun browserNext() {
        assertEquals(PlayResult.OPENED, open(2))
        assertEquals(listOf(market, web), calls)
    }

    @Test fun copyOnlyWhenBothFail() {
        assertEquals(PlayResult.COPIED, open(3))
        assertEquals(listOf(market, web, "copy $web"), calls)
        calls.clear()
        assertEquals(PlayResult.FAILED, open(4))
        assertEquals(listOf(market, web, "copy $web"), calls)
    }

    @Test fun noLaunchOrLinkForInvalidName() {
        for (invalid in listOf("", "a", "org.a&x", "org.a#b", "org.a?", "org..b", "org/a", "org.9", "com.a\n")) {
            assertEquals(PlayResult.INVALID, open(1, invalid))
            assertThrows(IllegalArgumentException::class.java) { BetaLinkBuilder.playStoreWebUrl(invalid) }
            assertThrows(IllegalArgumentException::class.java) { BetaLinkBuilder.playStoreUri(invalid) }
        }
        assertTrue(calls.isEmpty())
    }

    @Test fun deniedPlayAndVanishedBrowserAlsoCopy() {
        val result = handoff("com.sample", { _, _ -> throw SecurityException() },
            { throw ActivityNotFoundException() }, { calls += it })
        assertEquals(PlayResult.COPIED, result)
        assertEquals(listOf(web), calls)
    }
}
