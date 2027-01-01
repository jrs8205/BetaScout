package org.jarsi.betascout.data.db

import androidx.room.Room
import androidx.test.platform.app.InstrumentationRegistry
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import org.junit.Assert.assertEquals
import org.junit.Test

class InstalledOrderTest {
    @Test
    fun bothReadsUseTheSameStableOrder() = runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.installedAppDao()
            fun app(pkg: String, name: String) = InstalledAppEntity(pkg, name, null, 1, null, false, true, 0)
            dao.upsertAll(listOf(app("z", "Beta"), app("a", "beta"), app("c", "Äiti"), app("d", "Alpha")))
            val order = listOf("d", "a", "z", "c")
            assertEquals(order, dao.getAll().map { it.packageName })
            assertEquals(order, dao.observeAll().first().map { it.packageName })
        } finally {
            db.close()
        }
    }
}
