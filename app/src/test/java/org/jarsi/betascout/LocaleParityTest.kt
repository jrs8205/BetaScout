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
        for ((dir, word) in keyboards) {
            for (key in listOf("search_offer", "search_notice")) {
                assertTrue(dir, value(dir, key).contains(word, ignoreCase = true))
                assertTrue(dir, "3" in value(dir, key))
            }
            assertTrue(dir, "3" in value(dir, "search_how"))
            assertTrue(dir, "Google Play" in value(dir, "search_how"))
        }
        assertEquals("Google Playhin ei saatu yhteyttä, tai haku kesti liian kauan.", value("values-fi", "search_offline"))
        assertEquals("Google Play ei ottanut hakua vastaan. Play-haku on tunnin tauolla.", value("values-fi", "search_paused"))
    }

    @Test fun finnishPrivacyAndSharingWording() {
        verify("values-fi", "account_hint",
            "Kirjautuminen on vapaaehtoista. Kirjautuneena näet jäsenyytesi ja vapaat paikat. BetaScout tarkistaa omilta Google Playn testisivuiltasi asennetut ja kaikki tällä laitteella seuratut sovellukset, myös kirjautumatta lisätyt.")
        verify("values-fi", "account_privacy_note",
            "Kun olet kirjautunut, Google näkee, mitä testisivuja BetaScout lukee tarkistaessaan jäsenyytesi ja vapaat paikat. BetaScout ei koskaan liity puolestasi.")
        verify("values-fi", "share_prompt_body",
            "Voit auttaa kasvattamaan katalogia. Skannauksen jälkeen %1\$s lähetetään vain niiden asennettujen sovellusten pakettinimet, joiden betaa katalogissa ei vielä ole, myös ennen jakamisen käyttöönottoa löytyneet. Tilisi, jäsenyytesi ja laitteesi tietoja ei jaeta. Voit lopettaa jakamisen asetuksista.")
        verify("values-fi", "share_toggle_hint",
            "Skannauksen jälkeen %1\$s lähetetään vain niiden asennettujen sovellusten pakettinimet, joiden betaa katalogissa ei vielä ole, myös ennen jakamisen käyttöönottoa löytyneet. Tilisi, jäsenyytesi ja laitteesi tietoja ei jaeta.")
        verify("values-fi", "tracking_info",
            "Seurantalista on yhteinen tällä laitteella. Kun olet kirjautunut, skannaus kattaa kaikki seuratut sovellukset, myös kirjautumatta tai toisella tilillä lisätyt.")
        verify("values-fi", "history_signout",
            "Uloskirjautuminen poistaa kaikkien tilien tallennetut tulokset ja betahistorian.")
        verify("values-fi", "search_notice",
            "Oletuksena pois käytöstä. Kun kirjoitat vähintään 3 merkkiä ja pidät sekunnin tauon, hakusanat lähetetään Googlelle ilman Google-tiliäsi. Näppäimistön hakupainike lähettää ne heti. Play-linkkejä ei koskaan lähetetä hakusanoina.")
        verify("values-fi", "search_how",
            "Voit hakea Google Playsta kirjoittamalla vähintään 3 merkkiä ja odottamalla sekunnin tai painamalla hakupainiketta. Play-linkkejä ei koskaan lähetetä hakusanoina.")
    }

    private fun verify(dir: String, key: String, expected: String) {
        val text = File(resDir, "$dir/strings.xml").readText()
            .substringAfter("name=\"$key\">").substringBefore("</string>")
        assertEquals("$dir/$key", expected, text)
    }

    @Test fun allOffersExplainTheFullSendingRule() {
        verify("values", "search_offer",
            "While you type, Google gets your search terms without your account after a one-second pause (3 characters minimum). The keyboard Search key sends them immediately. Turn off in Settings. Play links are never sent as search terms.")
        verify("values-fi", "search_offer",
            "Kun kirjoitat vähintään 3 merkkiä ja pidät sekunnin tauon, hakusanat lähetetään Googlelle ilman Google-tiliäsi. Näppäimistön hakupainike lähettää ne heti. Voit kytkeä haun pois asetuksista. Play-linkkejä ei koskaan lähetetä hakusanoina.")
        verify("values-de", "search_offer",
            "Bei einer Schreibpause von einer Sekunde gehen ab 3 Zeichen die Suchbegriffe ohne dein Konto an Google. Die Suchtaste der Tastatur sendet sie sofort. In den Einstellungen abschaltbar. Play-Links werden nie als Suchbegriffe gesendet.")
        verify("values-es", "search_offer",
            "Al escribir al menos 3 caracteres y parar un segundo, se envía la búsqueda a Google sin tu cuenta. La tecla de búsqueda del teclado la envía al instante. Puedes desactivarla en Ajustes. Los enlaces de Play nunca se envían como términos de búsqueda.")
        verify("values-fr", "search_offer",
            "Après une pause de saisie d’une seconde, les termes (3 caractères minimum) sont envoyés à Google sans votre compte. La touche de recherche du clavier les envoie immédiatement. Désactivation dans les paramètres. Les liens Play ne sont jamais envoyés comme termes de recherche.")
        verify("values-it", "search_offer",
            "Dopo una pausa di un secondo durante la digitazione (almeno 3 caratteri), la ricerca viene inviata a Google senza il tuo account. Il tasto di ricerca della tastiera la invia subito. Puoi disattivarla nelle impostazioni. I link di Play non vengono mai inviati come termini di ricerca.")
        verify("values-pt-rBR", "search_offer",
            "Ao digitar pelo menos 3 caracteres e pausar por um segundo, a pesquisa é enviada ao Google sem sua conta. A tecla de pesquisa do teclado envia na hora. Desative nas configurações. Links do Play nunca são enviados como termos de pesquisa.")
    }

    @Test fun everyLanguageExplainsTheRecipientsAndScope() {
        // Installed, tracked, another account, account-free, link, risk, account cleanup.
        val terms = mapOf(
            "values" to listOf("installed", "tracked", "another account", "without your account", "Play links", "risk", "all accounts"),
            "values-fi" to listOf("asenne", "seurat", "toisella tilillä", "ilman Google-tiliäsi", "Play-link", "riski", "kaikkien tilien"),
            "values-de" to listOf("installiert", "beobachtet", "anderen Konto", "ohne dein Konto", "Play-Links", "Risiko", "aller Konten"),
            "values-es" to listOf("instalad", "siguen", "otra cuenta", "sin tu cuenta", "enlaces de Play", "riesgo", "todas las cuentas"),
            "values-fr" to listOf("installé", "suivies", "autre compte", "sans votre compte", "liens Play", "risque", "tous les comptes"),
            "values-it" to listOf("installat", "seguite", "altro account", "senza il tuo account", "link di Play", "rischio", "tutti gli account"),
            "values-pt-rBR" to listOf("instalad", "acompanhados", "outra conta", "sem sua conta", "Links do Play", "risco", "todas as contas"),
        )
        for ((dir, words) in terms) {
            val xml = File(resDir, "$dir/strings.xml").readText()
            fun check(key: String, vararg indices: Int) {
                val value = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
                for (i in indices) assertTrue("$dir $key needs ${words[i]}", value.contains(words[i], true))
            }
            check("account_hint", 0, 1)
            check("intro_pages", 0, 1)
            check("tracking_info", 1, 2)
            check("share_prompt_body", 0)
            check("share_toggle_hint", 0)
            check("search_notice", 3, 4)
            check("search_offer", 3, 4)
            check("search_how", 4)
            check("onboarding_risk", 5)
            check("history_signout", 6)
            assertTrue(dir, "Google" in xml.substringAfter("name=\"account_privacy_note\">").substringBefore("</string>"))
        }
    }

    @Test fun sharingIncludesEarlierFindsAndRiskIsExplicit() {
        val terms = mapOf(
            "values" to listOf("before you turned", "cannot be ruled out", "notifications or reminders"),
            "values-fi" to listOf("ennen jakamisen", "ei voi sulkea pois", "ilmoituksia ja muistutuksia"),
            "values-de" to listOf("vor dem Einschalten", "nicht ausschließen", "Benachrichtigungen oder Erinnerungen"),
            "values-es" to listOf("antes de activar", "no se puede descartar", "notificaciones ni recordatorios"),
            "values-fr" to listOf("avant l’activation", "ne peut être exclu", "notifications ni rappels"),
            "values-it" to listOf("prima di attivare", "Non si può escludere", "notifiche né promemoria"),
            "values-pt-rBR" to listOf("antes de ativar", "Não se pode descartar", "notificações nem lembretes"),
        )
        for ((dir, words) in terms) {
            val xml = File(resDir, "$dir/strings.xml").readText()
            fun value(key: String) = xml.substringAfter("name=\"$key\">").substringBefore("</string>")
            for (key in listOf("share_prompt_body", "share_toggle_hint")) {
                assertTrue("$dir $key", words[0] in value(key))
            }
            assertTrue(dir, words[1] in value("onboarding_risk"))
            assertTrue(dir, words[2] in value("intro_without"))
            if (dir == "values") {
                assertTrue("memberships" in value("account_hint"))
                for (key in listOf("search_notice", "search_offer", "search_how")) {
                    assertTrue(key, "Play links are never sent as search terms." in value(key))
                }
            }
        }
    }

    @Test fun trackingAndHistoryUseTheSameTermsAsTheControls() {
        verify("values-de", "track_limit",
            "Du kannst bis zu 50 nicht installierte Apps beobachten. Wähle bei einer davon „Nicht" +
            " mehr beobachten“, um eine weitere hinzuzufügen.")
        verify("values-es", "scan_changed",
            "Cambios en esta verificación")
        verify("values-fr", "history_left",
            "La participation n’est plus détectée")
        verify("values-fr", "track_limit",
            "Vous pouvez suivre 50 applis non installées au maximum. Sur l’une d’elles, touchez « Ne" +
            " plus suivre » avant d’en ajouter une autre.")
        verify("values-it", "tracking_failed",
            "Impossibile aggiornare le app seguite. Riprova.")
        verify("values-pt-rBR", "history_closed",
            "Encerrado")
        verify("values-pt-rBR", "history_opened",
            "Aberto")
        verify("values-pt-rBR", "history_filled",
            "Lotado")
        verify("values-pt-rBR", "tracking_failed",
            "Não foi possível atualizar o acompanhamento. Tente novamente.")
        verify("values-pt-rBR", "history_signout",
            "Sair da conta apaga os resultados e o histórico de betas de todas as contas.")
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
                "tracking_info", "track_bad_link", "track_app", "tracked_app", "search_tracked", "track_limit",
                "stop_tracking", "track_details", "history_signout", "not_checked", "scan_changed", "history_title", "history_first", "history_opened", "history_new",
                "history_member", "history_left", "history_filled", "history_closed", "slot_detail",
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
                assertTrue(prompt.contains("Skannauksen jälkeen"))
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

    @Test fun introductionUsesLocalProgramAndSlotNames() {
        verify("values-de", "onboarding_what",
            "Sieh nach, welche deiner Apps ein Beta-Programm bei Google Play haben. Wenn du angemeldet bist, siehst du auch, ob du jetzt beitreten kannst.")
        verify("values-de", "onboarding_notifications",
            "Wenn du eine App beobachtest und angemeldet bist, wirst du benachrichtigt, sobald eine Prüfung einen freien Beta-Platz findet.")
        verify("values-es", "onboarding_what",
            "Descubre cuáles de tus apps tienen un programa beta en Google Play. Si inicias sesión, también verás si puedes participar ahora.")
        verify("values-es", "intro_all", "Vamos a verificar todas tus apps de una vez.")
        verify("values-fr", "onboarding_honesty",
            "BetaScout ne s’inscrit jamais à votre place. L’appli ouvre la page d’inscription pour vous.")
    }

    @Test fun searchAndNotificationLabelsMatchTheIntroduction() {
        verify("values-fi", "search_known", "Beta-ohjelma · Tunnetaan")
        verify("values-fi", "search_unknown", "Beta-ohjelma · Ei tietoa")
        verify("values-de", "search_known", "Beta-Programm · Bekannt")
        verify("values-de", "search_unknown", "Beta-Programm · Unbekannt")
        verify("values-es", "slot_channel_name", "Plazas en betas")
        assertFalse(File(resDir, "values-fi/strings.xml").readText().contains("betaohjelma", ignoreCase = true))
    }

    @Test fun scanTitlesUseTheButtonTerm() {
        for ((dir, term) in mapOf("values-es" to "Verificación", "values-it" to "Verifica")) {
            val xml = File(resDir, "$dir/strings.xml").readText()
            val oldTerm = if (dir == "values-es") "análisis" else "scansion"
            assertFalse("$dir still contains $oldTerm", xml.contains(oldTerm, ignoreCase = true))
            verify(dir, "scan_title", term)
            for (key in listOf("scan_complete", "scan_cancelled", "scan_repeated", "scan_limited",
                "scan_interrupted", "scan_changed")) {
                val line = xml.substringAfter("name=\"$key\">").substringBefore("</string>")
                assertTrue("$dir $key", line.contains(term, ignoreCase = true))
            }
        }
        verify("values-it", "scan_changed", "Modifiche in questa verifica")
    }

    @Test fun optionalSignInExplainsItsBenefitInEveryLanguage() {
        val benefits = mapOf(
            "values" to "Sign in to see your memberships and where there’s room.",
            "values-fi" to "Kirjautuneena näet jäsenyytesi ja vapaat paikat.",
            "values-de" to "Nach der Anmeldung siehst du, an welchen Betas du teilnimmst und wo Plätze frei sind.",
            "values-es" to "Inicia sesión para ver en qué betas participas y dónde hay plazas libres.",
            "values-fr" to "Connectez-vous pour voir à quelles bêtas vous participez et où il reste des places.",
            "values-it" to "Accedi per vedere a quali beta partecipi e dove ci sono posti liberi.",
            "values-pt-rBR" to "Faça login para ver de quais programas beta você participa e onde há vagas.",
        )
        for ((dir, benefit) in benefits) {
            val hint = File(resDir, "$dir/strings.xml").readText()
                .substringAfter("name=\"account_hint\">").substringBefore("</string>")
            assertTrue(dir, benefit in hint)
        }
    }

    @Test fun defaultSharingRecipientNamesTheAppOnlyOnce() {
        for (dir in listOf("values", "values-de", "values-pt-rBR")) {
            val xml = File(resDir, "$dir/strings.xml").readText()
            fun value(key: String) = xml.substringAfter("name=\"$key\">").substringBefore("</string>")
            for (key in listOf("share_prompt_body", "share_toggle_hint")) {
                val shown = String.format(java.util.Locale.ROOT, value(key), value("catalog_recipient_default"))
                assertEquals("$dir $key", 1, Regex("BetaScout").findAll(shown).count())
            }
        }
    }

    @Test fun introductionStepsAndDescriptionsInEveryLanguage() {
        for (dir in localeDirs.keys + "values") {
            val xml = File(resDir, "$dir/strings.xml").readText()
            fun text(key: String) = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
            for (key in listOf("onboarding_title", "onboarding_continue", "onboarding_what", "onboarding_honesty",
                "intro_alert", "onboarding_notifications", "intro_without", "intro_allow", "intro_later",
                "intro_pages", "intro_login", "intro_skip", "intro_account", "intro_session", "intro_signed",
                "intro_login_failed", "intro_write_failed", "intro_scan", "intro_all", "intro_example")) {
                assertTrue("$dir $key", text(key).isNotBlank() && "%" !in text(key))
            }
            assertTrue("Google" in text("onboarding_risk"))
            assertTrue("150" in text("intro_background") && "10" in text("intro_background"))
            assertEquals(1, text("intro_step").count { it == '%' })
            assertTrue("2" in String.format(java.util.Locale.ROOT, text("intro_step"), 2))
        }
        verify("values-fi", "onboarding_title", "Tervetuloa BetaScoutiin")
        verify("values-fi", "onboarding_what", "Näet, millä sovelluksillasi on Google Playn beta-ohjelma. Kirjautuneena näet myös, pääseekö siihen nyt.")
        verify("values-fi", "onboarding_honesty", "BetaScout ei koskaan liity ohjelmiin puolestasi: se avaa liittymissivun sinulle.")
        verify("values-fi", "onboarding_notifications", "Kun seuraat sovellusta ja olet kirjautunut, saat ilmoituksen, kun tarkistus huomaa, että sen betaan pääsee.")
        verify("values-fi", "intro_without", "Ilman lupaa sovellus toimii muuten samoin, mutta ilmoituksia ja muistutuksia ei tule.")
        verify("values-fi", "intro_pages", "Kirjautuneena BetaScout lukee omilta testisivuiltasi, oletko mukana ja onko ohjelma auki vai täynnä. Tarkistus koskee asennettuja ja tällä laitteella seurattuja sovelluksia.")
        verify("values-fi", "intro_account", "Google-tili")
        verify("values-fi", "intro_session", "Istunto tallennetaan vain tähän puhelimeen")
        verify("values-fi", "intro_signed", "Olet kirjautunut")
        verify("values-fi", "onboarding_risk", "Vapaaehtoista. Testisivujen automaattinen luku on Googlen ehtojen harmaata aluetta, joten pientä tiliriskiä ei voi sulkea pois. Katalogi ja muistutukset toimivat kirjautumatta.")
        verify("values-fi", "intro_all", "Tarkistetaan kaikki sovelluksesi kerralla.")
        verify("values-fi", "intro_background", "Noin 10 minuuttia 150 sovellukselle. Voit käyttää puhelinta sen aikana, ja skannaus jatkuu taustalla. Jos ohitat, sovellukset tarkistetaan vähitellen taustalla.")
        verify("values-fi", "intro_login", "Kirjaudu")
        verify("values-fi", "onboarding_continue", "Jatka")
        verify("values-fi", "intro_later", "Ei nyt")
        verify("values-fi", "intro_allow", "Salli ilmoitukset")
        verify("values-fi", "account_signin", "Kirjaudu Googlella")
        verify("values-fi", "account_sync", "Skannaa nyt")
        verify("values-de", "slot_text", "Das Testprogramm nimmt wieder Tester auf. Tippe, um die Beitrittsseite zu öffnen.")
        verify("values-es", "intro_scan", "Primera verificación")
        verify("values-it", "intro_scan", "Prima verifica")
        verify("values-fr", "intro_background", "Environ 10 minutes pour 150 applis. Vous pouvez utiliser votre téléphone pendant que l’analyse continue en arrière-plan. Si vous l’ignorez, vos applis seront vérifiées progressivement en arrière-plan.")
        verify("values-fi", "intro_alert", "Ilmoitus, kun paikka vapautuu")
        verify("values-fi", "intro_scan", "Ensimmäinen skannaus")
        verify("values-fi", "intro_skip", "Ohita")
    }

    @Test fun supportNamesTheAppAndOnlyTheIntendedInstagramAccount() {
        for (dir in localeDirs.keys + "values") {
            val xml = File(resDir, "$dir/strings.xml").readText()
            fun text(key: String) = xml.substringAfter("name=\"$key\">", "").substringBefore("</string>")
            assertTrue(dir, "BetaScout" in text("support_title"))
            assertTrue(dir, "Instagram" in text("feedback_instagram"))
            assertTrue(dir, text("feedback_instagram_desc").endsWith("@jrs8205_developer"))
            assertTrue(dir, "GitHub" in text("support_github"))
            assertTrue(dir, text("support_coffee").isNotBlank() && text("support_failed").isNotBlank())
            assertEquals("PayPal", text("support_paypal"))
            assertEquals(1, text("support_text").count { it == '.' })
        }
        verify("values-pt-rBR", "support_text", "Se o BetaScout for útil, você pode me pagar um café ou patrocinar o desenvolvimento.")
        verify("values-fi", "support_title", "Tue BetaScoutia")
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
            assertTrue(strings.lineSequence().single { "name=\"history_all\"" in it }.contains("%1\$d"))
            val body = strings.lineSequence().single { it.contains("name=\"account_clear_body\"") }
            assertEquals(dir, 1, body.split("%1\$s").size - 1)
            assertTrue(dir, strings.contains("name=\"account_clear_confirm\""))
        }
    }
}
