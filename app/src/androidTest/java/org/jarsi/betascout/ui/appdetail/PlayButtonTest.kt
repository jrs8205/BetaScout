package org.jarsi.betascout.ui.appdetail

import org.jarsi.betascout.CatalogSurface
import org.jarsi.betascout.R
import org.jarsi.betascout.domain.AppBetaOverview
import org.jarsi.betascout.domain.InstalledAppInfo
import org.jarsi.betascout.ui.components.handoff
import org.junit.Assert.*
import org.junit.Test

class PlayButtonTest {
    @Test fun missingHandlersShowCopyConfirmationInTheDetailCard() {
        val app = InstalledAppInfo("org.sample", "Sample", "1", 1, null, false, true, 1)
        val links = java.util.concurrent.CopyOnWriteArrayList<String>()
        CatalogSurface().show({
            InfoCard(AppBetaOverview(app), false, false, null, {}, openListing = { _, name ->
                handoff(name, { _, _ -> throw SecurityException() }, { throw SecurityException() }, { links.add(it) })
            })
        }) {
            label(R.string.observed_title)
            click(R.string.open_play_page)
            label(R.string.play_copied)
            assertEquals(listOf("https://play.google.com/store/apps/details?id=org.sample"), links.toList())
        }
    }
}
