package org.jarsi.betascout.ui.theme

import androidx.compose.ui.unit.Density
import org.junit.Assert.*
import org.junit.Test

class FontScaleTest {
    @Test fun textCapsPreserveDisplayDensityAndSmallerFonts() {
        for (scale in listOf(.85f, 1f, 1.3f, 1.4f, 1.5f, 2f)) {
            val system = Density(2.625f, scale)
            val app = system.cappedText()
            val tab = app.cappedText(tabLabel = true)
            assertEquals(2.625f, app.density)
            assertEquals(app.density, tab.density)
            assertEquals(minOf(1.5f, scale), app.fontScale)
            assertEquals(minOf(1.3f, scale), tab.fontScale)
        }
    }
}
