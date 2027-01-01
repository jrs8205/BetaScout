package org.jarsi.betascout.data.db

import kotlinx.coroutines.async
import androidx.room.testing.MigrationTestHelper
import androidx.test.ext.junit.runners.AndroidJUnit4
import androidx.test.platform.app.InstrumentationRegistry
import org.junit.Assert.assertEquals
import org.junit.Rule
import org.junit.Test
import org.junit.runner.RunWith

private const val DB_NAME = "migration-test.db"

/**
 * Walks a database created at the shipped v2 schema (v0.3.2 installs) through every
 * migration to the current version, validating each resulting schema against the
 * exported schema JSONs and asserting that user data survives.
 */
@RunWith(AndroidJUnit4::class)
class MigrationTest {

    @get:Rule
    val helper = MigrationTestHelper(
        InstrumentationRegistry.getInstrumentation(),
        AppDatabase::class.java,
    )

    @Test fun concurrentAdmissionsShareOneRemainingSlot() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.installedAppDao()
            repeat(49) { assertEquals("ADDED", dao.add("org.a$it", null, 2).name) }
            val adds = listOf("x.first", "x.second").map { pkg ->
                async(kotlinx.coroutines.Dispatchers.IO) { dao.add(pkg, null, 3).name }
            }
            assertEquals(setOf("LIMIT", "ADDED"), adds.map { it.await() }.toSet())
            assertEquals(50, dao.rows().count { it.user?.watching == true && it.installation == null })
            val row = InstalledAppEntity("org.a1", "App", null, 1, null, false, true, 8)
            dao.reconcile(listOf(row))
            assertEquals(49, dao.absentCount())
            assertEquals(row, dao.rows().single { it.pkg == row.packageName }.installation)
            dao.watch(row.packageName, false, null, 10)
            dao.reconcile(emptyList())
            assertEquals(49, dao.rows().size)
        } finally {
            db.close()
        }
    }

    @Test fun failedEventRollsBackObservationAndPruningIsScoped() = kotlinx.coroutines.runBlocking {
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        val db = androidx.room.Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        try {
            val dao = db.betaObservationDao()
            val old = BetaObservationEntity("owner", "a.b", org.jarsi.betascout.domain.LiveBetaStatus.FULL,
                org.jarsi.betascout.domain.ObservedMembership.NOT_JOINED, 10, null)
            val open = old.copy(liveStatus = org.jarsi.betascout.domain.LiveBetaStatus.OPEN)
            dao.record(old)
            val sql = db.openHelper.writableDatabase
            sql.execSQL("CREATE TRIGGER reject BEFORE INSERT ON beta_events BEGIN SELECT RAISE(ABORT,'fixture'); END")
            assertEquals(true, runCatching { dao.record(open) }.isFailure)
            assertEquals(old, dao.get("owner", "a.b"))
            sql.execSQL("DROP TRIGGER reject")
            dao.record(old.copy(accountKey = "other"))
            dao.record(old.copy(packageName = "c.d"))
            repeat(102) { dao.record((if (it % 2 == 0) open else old).copy(checkedAt = 1)) }
            sql.query("SELECT COUNT(*), SUM(kind='FIRST') FROM beta_events").use {
                it.moveToFirst()
                assertEquals(102, it.getInt(0))
                assertEquals(2, it.getInt(1))
            }
            dao.clearAccountData()
            assertEquals(false, dao.started("other", "a.b"))
            assertEquals(0, dao.getAll().size)
        } finally {
            db.close()
        }
    }

    @Test fun populatedFiveKeepsEveryValueAndStartsEmpty() {
        fun rows(db: androidx.sqlite.db.SupportSQLiteDatabase, table: String) =
            db.query("SELECT * FROM $table ORDER BY rowid").use { c ->
                buildList { while (c.moveToNext()) add((0 until c.columnCount).map { c.getString(it) }) }
            }
        fun snapshot(db: androidx.sqlite.db.SupportSQLiteDatabase) =
            listOf("installed_apps", "beta_programs", "user_beta_status", "beta_observations")
                .associateWith { rows(db, it) }

        val before = helper.createDatabase(DB_NAME, 5).use { db ->
            db.execSQL("INSERT INTO installed_apps VALUES ('a.b','App',NULL,42,NULL,1,1,123)")
            db.execSQL("INSERT INTO beta_programs VALUES ('a.b','App',NULL,'UNKNOWN','notes','REMOTE',9)")
            // old.app disappeared after the last mirror read. gone.app is already absent.
            db.execSQL("INSERT INTO installed_apps VALUES ('old.app','Removed',NULL,42,NULL,0,1,1)")
            for (pkg in listOf("a.b", "old.app", "gone.app")) {
                db.execSQL("INSERT INTO user_beta_status VALUES ('$pkg','JOINED',1,5,21,'memo',17)")
                for (key in listOf("first", "second")) {
                    val error = if (pkg == "old.app") "'previous error'" else "NULL"
                    db.execSQL("INSERT INTO beta_observations VALUES ('$key','$pkg','FULL','NOT_JOINED',45,$error)")
                }
            }
            snapshot(db)
        }
        helper.runMigrationsAndValidate(DB_NAME, 6, true, *APP_MIGRATIONS).use { db ->
            assertEquals(before, snapshot(db))
            assertEquals(0, rows(db, "tracked_apps").size)
            assertEquals(0, rows(db, "beta_events").size)
        }
        val context = InstrumentationRegistry.getInstrumentation().targetContext
        fun layout(db: androidx.sqlite.db.SupportSQLiteDatabase) =
            listOf("tracked_apps", "beta_events").map { table ->
                listOf("table_info", "index_list").map { pragma ->
                    db.query("PRAGMA $pragma($table)").use { c ->
                        buildList { while (c.moveToNext()) add((0 until c.columnCount).map { c.getString(it) }) }
                    }
                }
            }
        val fresh = androidx.room.Room.inMemoryDatabaseBuilder(context, AppDatabase::class.java).build()
        val expected = try { layout(fresh.openHelper.writableDatabase) } finally { fresh.close() }
        repeat(2) {
            val reopened = androidx.room.Room.databaseBuilder(context, AppDatabase::class.java, DB_NAME)
                .addMigrations(*APP_MIGRATIONS).build()
            try {
                assertEquals(expected, layout(reopened.openHelper.writableDatabase))
                assertEquals(before, snapshot(reopened.openHelper.writableDatabase))
            } finally {
                reopened.close()
            }
        }
    }

    @Test
    fun migratesFrom2To6PreservingUserData() {
        helper.createDatabase(DB_NAME, 2).apply {
            execSQL(
                "INSERT INTO installed_apps " +
                    "(packageName, label, versionName, versionCode, installerPackage, isSystem, lastScanned) " +
                    "VALUES ('com.example.app', 'Example', '1.0', 10, 'com.android.vending', 0, 123)",
            )
            execSQL(
                "INSERT INTO beta_programs " +
                    "(packageName, appName, testingUrl, knownStatus, productionVersionCode, notes, source) " +
                    "VALUES ('com.example.app', 'Example', NULL, 'UNKNOWN', 9, NULL, 'REMOTE')",
            )
            execSQL(
                "INSERT INTO user_beta_status " +
                    "(packageName, state, watching, reminderIntervalDays, lastCheckedByUser, userNote, lastRemindedAt) " +
                    "VALUES ('com.example.app', 'JOINED', 1, 7, 42, 'my note', 41)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(
            DB_NAME, 6, true, *APP_MIGRATIONS,
        )

        db.query(
            "SELECT label, versionCode, hasLauncher FROM installed_apps WHERE packageName = 'com.example.app'",
        ).use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("Example", cursor.getString(0))
            assertEquals(10L, cursor.getLong(1))
            // Added by MIGRATION_4_5 with DEFAULT 0; the next package scan fills it in.
            assertEquals(0L, cursor.getLong(2))
        }
        db.query(
            "SELECT state, watching, userNote FROM user_beta_status WHERE packageName = 'com.example.app'",
        ).use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals("JOINED", cursor.getString(0))
            assertEquals(1L, cursor.getLong(1))
            assertEquals("my note", cursor.getString(2))
        }
        db.query("SELECT COUNT(*) FROM beta_programs").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals(1L, cursor.getLong(0))
        }
        db.query("SELECT COUNT(*) FROM beta_observations").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals(0L, cursor.getLong(0))
        }
    }

    @Test
    fun migration3To4DropsUnattributableObservations() {
        helper.createDatabase(DB_NAME, 3).apply {
            execSQL(
                "INSERT INTO beta_observations " +
                    "(packageName, liveStatus, observedMembership, checkedAt, lastError) " +
                    "VALUES ('com.example.app', 'OPEN', 'JOINED', 1, NULL)",
            )
            close()
        }

        val db = helper.runMigrationsAndValidate(DB_NAME, 4, true, MIGRATION_3_4)

        // v3 rows were package-only and cannot be attributed to an account; the
        // migration drops them and the next signed-in scan rebuilds the table.
        db.query("SELECT COUNT(*) FROM beta_observations").use { cursor ->
            assertEquals(true, cursor.moveToFirst())
            assertEquals(0L, cursor.getLong(0))
        }
    }
}
