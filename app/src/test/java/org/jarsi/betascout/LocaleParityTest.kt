package org.jarsi.betascout

import java.io.File
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Assert.assertFalse
import org.junit.Test

/**
 * Every shipped locale must translate exactly the keys the default locale
 * declares translatable, and every locale must be listed in locales_config.xml
 * so Android 13+ offers it as a per-app language.
 */
class LocaleParityTest {
    @Test fun offerNamesTheKeyboardAndFinnishMessagesAreExplicit() {
        val keyboards = mapOf("values" to "keyboard", "values-fi" to "näppäimistön", "values-de" to "Tastatur",
            "values-es" to "teclado", "values-fr" to "clavier", "values-it" to "tastiera", "values-pt-rBR" to "teclado")
        fun value(dir: String, key: String) = File(resDir, "$dir/strings.xml").readText()
            .substringAfter("name=\"$key\">", "").substringBefore("</string>")
        for ((dir, word) in keyboards) assertTrue(dir, word in value(dir, "search_offer"))
        assertEquals("Kun painat näppäimistön hakupainiketta, hakusanat lähetetään Googlelle ilman Google-tiliäsi. " +
            "Voit kytkeä haun pois asetuksista.", value("values-fi", "search_offer"))
        assertEquals("Google Playhin ei saatu yhteyttä, tai haku kesti liian kauan.", value("values-fi", "search_offline"))
        assertEquals("Google Play ei ottanut hakua vastaan. Play-haku on tunnin tauolla.", value("values-fi", "search_paused"))
        assertEquals("Kirjautuneena BetaScout lukee skannauksessa vain omia testisivujasi. " +
            "Se ei koskaan liity betoihin puolestasi.", value("values-fi", "account_privacy_note"))
    }

    @Test fun joinedBadgeLeavesTheDecorativeMarkToTheIcon() {
        for (dir in localeDirs.keys + "values") {
            val label = File(resDir, "$dir/strings.xml").readText()
                .substringAfter("name=\"badge_joined\">", "").substringBefore("</string>")
            assertTrue(dir, label.isNotBlank() && '✓' !in label)
        }
    }

    @Test fun searchLabelsInAllLanguages() {
        val labels = mapOf("tab_search" to "Haku", "search_phone" to "Puhelimessasi",
            "search_catalog" to "Katalogista", "search_verified" to "Viimeksi vahvistettu",
            "search_play" to "Google Playsta", "search_also" to "Hae myös Google Playsta",
            "search_enable" to "Ota käyttöön", "open_play_page" to "Avaa Playssa")
        for (dir in localeDirs.keys + "values") {
            val xml = File(resDir, "$dir/strings.xml").readText()
            for (key in listOf("search_notice", "search_offer", "search_how", "search_busy",
                "search_no_play", "search_no_extra", "search_blocked", "search_offline", "search_layout",
                "search_service", "search_paused", "search_setting_error", "search_empty", "search_loading",
                "search_unavailable", "search_more", "search_known", "search_unknown", "search_absent")) {
                val value = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
                assertTrue("$dir $key", value.isNotBlank() && '%' !in value)
            }
            for ((key, finnish) in labels) {
                val value = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
                assertTrue("$dir $key", value.isNotBlank() && '%' !in value)
                if (dir == "values-fi") assertEquals(finnish, value)
            }
        }
    }


    @Test
    fun `scan placeholders match all positions types and repetitions`() {
        val formats = mapOf(
            "account_scan_progress" to "1d 2d 3s",
            "scan_fraction" to "1d 2d",
            "scan_checked_total" to "1d 2d",
            "scan_duration" to "1d 2d",
            "scan_elapsed" to "1d 2d",
            "scan_processed" to "1d 2d",
            "scan_count" to "1s 2d",
            "scan_eta_short" to "1d",
            "scan_eta_long" to "1d 2d",
        )
        for (dir in localeDirs.keys + "values") {
            val xml = File(resDir, "$dir/strings.xml").readText()
            for ((key, expected) in formats) {
                val line = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
                val args = Regex("%([0-9]+)[$]([a-zA-Z])").findAll(line)
                    .map { it.groupValues[1] + it.groupValues[2] }.sorted().joinToString(" ")
                assertEquals("$dir $key", expected, args)
                assertEquals(expected.split(' ').size, line.count { it == '%' })
            }
        }
    }

    @Test fun openBetasAndCheckedAppsUseLocalizedPlurals() {
        for (dir in localeDirs.keys + "values") {
            val xml = File(resDir, "$dir/strings.xml").readText()
            fun plural(key: String, n: Int): String {
                val block = xml.substringAfter("<plurals name=\"$key\">", "").substringBefore("</plurals>")
                val form = when (n) {
                    1 -> "one"
                    1_000_000 -> "many"
                    else -> "other"
                }
                val text = block.substringAfter("<item quantity=\"$form\">", "").substringBefore("</item>")
                assertEquals("$dir $key $form", listOf("%1\$d"), Regex("%\\d+[$]\\w").findAll(text).map { it.value }.toList())
                return String.format(java.util.Locale.ROOT, text, n)
            }
            if (dir in listOf("values-es", "values-fr", "values-it", "values-pt-rBR")) {
                plural("scan_open_betas", 1_000_000)
                plural("scan_app_count", 1_000_000)
            }
            val titles = listOf(1, 3).map { plural("scan_open_betas", it) }
            val totals = listOf(1, 151).map { plural("scan_app_count", it) }
            val complete = xml.substringAfter("name=\"scan_complete\">").substringBefore("</string>")
            if (dir == "values-fi") {
                assertEquals("Skannaus valmis", complete)
                assertEquals(listOf("1 beta auki", "3 betaa auki"), titles)
                assertEquals(listOf("1 sovellus", "151 sovellusta"), totals)
            }
            if (dir == "values") {
                assertEquals("Scan complete", complete)
                assertEquals(listOf("1 open beta", "3 open betas"), titles)
                assertEquals(listOf("1 app", "151 apps"), totals)
            }
            for (key in listOf("scan_join_now", "scan_all_results", "scan_filters")) {
                assertTrue("$dir $key", xml.substringAfter("name=\"$key\">", "").substringBefore("</string>").isNotBlank())
            }
        }
    }

    @Test fun summaryAndDetailActionAreNamedInEveryLanguage() {
        for (dir in localeDirs.keys + "values") {
            val xml = File(resDir, "$dir/strings.xml").readText()
            for (key in listOf("scan_all", "scan_open_detail")) {
                val line = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
                assertTrue("$dir $key", line.isNotBlank() && '%' !in line)
            }
        }
    }

    @Test fun showScanIsNamedInEveryLanguage() {
        for (dir in localeDirs.keys + "values") {
            val text = File(resDir, "$dir/strings.xml").readText()
                .substringAfter("name=\"scan_show\">", "").substringBefore("</string>")
            assertTrue(dir, text.isNotBlank() && '%' !in text)
            if (dir == "values") assertEquals("Show scan", text)
            if (dir == "values-fi") assertEquals("Näytä skannaus", text)
        }
    }

    @Test fun sharingPromptNamesTheThreeThingsKeptPrivateInEveryLanguage() {
        val words = mapOf(
            "values" to listOf("account", "membership", "device"),
            "values-fi" to listOf("tili", "jäsenyy", "laitte"),
            "values-de" to listOf("konto", "mitgliedschaft", "gerät"),
            "values-es" to listOf("cuenta", "participaciones", "dispositivo"),
            "values-fr" to listOf("compte", "adhésions", "appareil"),
            "values-it" to listOf("account", "adesioni", "dispositivo"),
            "values-pt-rBR" to listOf("conta", "participações", "aparelho"),
        )
        for ((dir, required) in words) {
            val xml = File(resDir, "$dir/strings.xml").readText()
            fun value(key: String) = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
            val prompt = value("share_prompt_body")
            for (word in required) assertTrue("$dir $word", prompt.contains(word, ignoreCase = true))
            if (dir == "values-fi") {
                assertTrue(prompt.contains("Skannauksissa"))
                assertTrue(value("share_toggle_hint").startsWith("Skannauksen jälkeen"))
                assertTrue(value("catalog_warning").contains("uudelleen käyttöön uudelle palvelimelle"))
            }
            if (dir == "values-es") assertTrue(value("share_toggle_hint").contains("participaciones"))
        }
    }

    @Test fun advancedNamesTheDefaultWithoutPrintingItsAddress() {
        for (dir in localeDirs.keys + "values") {
            val xml = File(resDir, "$dir/strings.xml").readText()
            fun value(key: String) = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
            val recipient = value("catalog_recipient_default")
            assertTrue(dir, "BetaScout" in recipient && "%" !in recipient && "https:" !in recipient)
            assertFalse("https:" in value("catalog_default"))
            for (key in listOf("share_prompt_body", "share_toggle_hint")) {
                val template = value(key)
                assertFalse(String.format(template, recipient).contains("https:"))
                val custom = String.format(value("catalog_recipient_custom"), "https://mirror.example")
                assertTrue("https://mirror.example" in String.format(template, custom))
            }
            if (dir == "values-fi") {
                assertEquals("Lisäasetukset", value("catalog_advanced"))
                assertEquals("Lue ohje", value("catalog_guide"))
                assertEquals("BetaScoutin katalogipalvelimelle", recipient)
            }
            if (dir == "values") {
                assertEquals("Advanced", value("catalog_advanced"))
                assertEquals("Read the guide", value("catalog_guide"))
            }
        }
    }

    @Test fun catalogEditorAndRecipientInEveryLanguage() {
        val fields = "advanced expanded collapsed guide guide_failed default recipient_default recipient_custom server address help warning save cancel restore loading failed pending incompatible offline length https host user query fragment port path".split(" ").map { "catalog_$it" }
        for (dir in localeDirs.keys + "values") {
            val xml = File(resDir, "$dir/strings.xml").readText()
            for (key in fields + listOf("share_prompt_body", "share_toggle_hint",
                "open_play_page", "play_copied", "play_failed", "play_invalid")) {
                val value = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
                assertTrue("$dir $key", value.isNotBlank())
                val expected = if (key == "catalog_recipient_custom" || key.startsWith("share_")) listOf("%1\$s") else emptyList()
                assertEquals("$dir $key", expected, Regex("%[0-9]+[$][a-zA-Z]").findAll(value).map { it.value }.toList())
                assertEquals(expected.size, value.count { it == '%' })
            }
        }
    }

    private val localeDirs = mapOf(
        "values-de" to "de",
        "values-es" to "es",
        "values-fi" to "fi",
        "values-fr" to "fr",
        "values-it" to "it",
        "values-pt-rBR" to "pt-BR",
    )

    private val resDir: File = listOf("src/main/res", "app/src/main/res")
        .map { File(System.getProperty("user.dir"), it) }
        .firstOrNull { it.isDirectory }
        ?: error("res directory not found from ${System.getProperty("user.dir")}")

    private val stringTag = Regex("""<string\s+name="([^"]+)"([^>]*)>""")

    private fun keysOf(file: File, includeUntranslatable: Boolean = false): Set<String> {
        assertTrue("missing strings file: $file", file.isFile)
        return stringTag.findAll(file.readText())
            .filter { includeUntranslatable || !it.groupValues[2].contains("translatable=\"false\"") }
            .map { it.groupValues[1] }
            .toSet()
    }

    @Test
    fun `every locale translates exactly the default translatable keys`() {
        val expected = keysOf(File(resDir, "values/strings.xml"))
        for (dir in localeDirs.keys) {
            val actual = keysOf(File(resDir, "$dir/strings.xml"), includeUntranslatable = true)
            val missing = expected - actual
            val extra = actual - expected
            assertEquals("$dir missing=$missing extra=$extra", expected, actual)
        }
    }

    @Test
    fun `locales_config lists the default language and every translation`() {
        val config = File(resDir, "xml/locales_config.xml").readText()
        val listed = Regex("""android:name="([^"]+)"""").findAll(config)
            .map { it.groupValues[1] }
            .toSet()
        assertEquals((localeDirs.values + "en").toSet(), listed)
    }

    @Test
    fun cleanupExplainsTheActualScanButtonInEveryLanguage() {
        for (dir in localeDirs.keys + "values") {
            val strings = File(resDir, "$dir/strings.xml").readText()
            val body = strings.lineSequence().single { it.contains("name=\"account_clear_body\"") }
            assertEquals(dir, 1, body.split("%1\$s").size - 1)
            assertTrue(dir, strings.contains("name=\"account_clear_confirm\""))
        }
    }
}
