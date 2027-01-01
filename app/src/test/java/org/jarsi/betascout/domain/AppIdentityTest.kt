package org.jarsi.betascout.domain

import org.junit.Assert.*
import org.junit.Test

class AppIdentityTest {
    @Test fun installationFactsAreOptional() {
        val tracked = AppBetaOverview(UninstalledApp("a.b", "Test"), trackId = "id")
        assertNull(tracked.installation)
        assertTrue(tracked.eligible)
        val system = InstalledAppInfo("a.b", "Name", null, 2, null, true, false, 1)
        assertFalse(AppBetaOverview(system).eligible)
        assertFalse(tracked.copy(app = system).eligible)
        assertEquals(system, tracked.copy(app = system).installation)
    }
}
