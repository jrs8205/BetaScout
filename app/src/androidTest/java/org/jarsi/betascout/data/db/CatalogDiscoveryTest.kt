package org.jarsi.betascout.data.db

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.runBlocking
import org.jarsi.betascout.domain.*
import org.junit.Assert.*
import org.junit.Test

class CatalogDiscoveryTest {
    @Test fun projectionRequiresInstallationAccountRemoteCatalogAndProgramPage() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val observations = db.betaObservationDao()
            val catalog = db.betaProgramDao()
            val installed = db.installedAppDao()
            val names = listOf("open", "closed", "full", "unknown", "none", "listed", "another")
            installed.replaceAll(names.map { InstalledAppEntity("com.$it", it, null, 1, null, false, true, 1) })
            suspend fun see(name: String, status: LiveBetaStatus, account: String = "current") {
                observations.upsert(BetaObservationEntity(account, "com.$name", status, ObservedMembership.JOINED, 1, null))
            }
            see("open", LiveBetaStatus.OPEN)
            see("closed", LiveBetaStatus.CLOSED)
            see("full", LiveBetaStatus.FULL)
            see("unknown", LiveBetaStatus.UNKNOWN)
            see("none", LiveBetaStatus.NO_PROGRAM)
            see("listed", LiveBetaStatus.OPEN)
            see("another", LiveBetaStatus.OPEN, "other")
            see("removed", LiveBetaStatus.OPEN)
            val listed = BetaProgramInfo("com.listed", "Listed", source = BetaSource.BUNDLED).toEntity()
            catalog.replaceAll(listOf(listed))
            assertFalse(catalog.hasRemote())
            assertTrue(observations.discoveries("current").isEmpty())
            catalog.replaceAll(listOf(listed.copy(source = BetaSource.REMOTE)))
            assertTrue(catalog.hasRemote())
            assertEquals(listOf("com.closed", "com.full", "com.open"), observations.discoveries("current").sorted())
            installed.deleteIn(listOf("com.open"))
            assertEquals(listOf("com.closed", "com.full"), observations.discoveries("current").sorted())
        } finally {
            db.close()
        }
    }
}
