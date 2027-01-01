package org.jarsi.betascout.data.db

import androidx.room.Dao
import androidx.room.Insert
import androidx.room.OnConflictStrategy
import androidx.room.Query
import androidx.room.Transaction
import androidx.room.Upsert
import kotlinx.coroutines.flow.Flow
import org.jarsi.betascout.domain.UserBetaStatusInfo

/** SQLite before 3.32 (Android 8-11) rejects statements with more than 999 host
 *  parameters, so list-bound deletes are chunked well under that limit. */
internal const val SQL_VARIABLE_CHUNK = 500

private const val INSTALLED_IN_ORDER = "SELECT * FROM installed_apps ORDER BY label COLLATE NOCASE, packageName"

@Dao
interface InstalledAppDao {

    @Query(INSTALLED_IN_ORDER)
    fun observeAll(): Flow<List<InstalledAppEntity>>

    /** One-shot read for scan runs; a direct query, not an observable flow. */
    @Query(INSTALLED_IN_ORDER)
    suspend fun getAll(): List<InstalledAppEntity>

    @Query("SELECT packageName FROM installed_apps")
    suspend fun getAllPackageNames(): List<String>

    @Upsert
    suspend fun upsertAll(apps: List<InstalledAppEntity>)

    @Query("DELETE FROM installed_apps WHERE packageName IN (:packageNames)")
    suspend fun deleteIn(packageNames: List<String>)

    /** Replaces the scan result: removes uninstalled apps and updates the rest. */
    @Transaction
    suspend fun replaceAll(apps: List<InstalledAppEntity>) {
        val keep = apps.mapTo(HashSet()) { it.packageName }
        getAllPackageNames().filterNot { it in keep }
            .chunked(SQL_VARIABLE_CHUNK)
            .forEach { deleteIn(it) }
        upsertAll(apps)
    }
}

@Dao
interface BetaProgramDao {

    @Query("SELECT * FROM beta_programs")
    fun observeAll(): Flow<List<BetaProgramEntity>>

    @Query("SELECT * FROM beta_programs")
    suspend fun getAll(): List<BetaProgramEntity>

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIgnoring(programs: List<BetaProgramEntity>)

    @Upsert
    suspend fun upsertAll(programs: List<BetaProgramEntity>)

    @Query("SELECT packageName FROM beta_programs")
    suspend fun getAllPackageNames(): List<String>

    @Query("DELETE FROM beta_programs WHERE packageName IN (:packageNames)")
    suspend fun deleteIn(packageNames: List<String>)

    /** Catalog load: mirrors the catalog exactly — beta_programs is fully derived
     *  from it, so programs the backend removed disappear here too. User data lives
     *  in separate tables and is untouched. */
    @Transaction
    suspend fun replaceAll(programs: List<BetaProgramEntity>) {
        val keep = programs.mapTo(HashSet()) { it.packageName }
        getAllPackageNames().filterNot { it in keep }
            .chunked(SQL_VARIABLE_CHUNK)
            .forEach { deleteIn(it) }
        upsertAll(programs)
    }

    @Upsert
    suspend fun upsert(program: BetaProgramEntity)

    @Query("SELECT EXISTS(SELECT 1 FROM beta_programs WHERE source = 'REMOTE')")
    suspend fun hasRemote(): Boolean

    @Query("SELECT COUNT(*) FROM beta_programs")
    suspend fun count(): Int
}

data class CommittedPage(
    val previous: org.jarsi.betascout.domain.LiveBetaStatus?,
    val change: org.jarsi.betascout.domain.BetaChange?,
)

@Dao
interface BetaObservationDao {
    @Query("SELECT * FROM beta_events WHERE accountKey = :owner AND packageName = :pkg ORDER BY id DESC")
    fun events(owner: String, pkg: String): Flow<List<BetaEventEntity>>

    @Query("SELECT EXISTS(SELECT 1 FROM beta_events WHERE accountKey = :owner AND packageName = :pkg)")
    suspend fun started(owner: String, pkg: String): Boolean

    @Insert
    suspend fun appendEvents(events: List<BetaEventEntity>)

    @Query("""DELETE FROM beta_events WHERE id IN (SELECT id FROM beta_events
        WHERE accountKey = :owner AND packageName = :pkg ORDER BY id DESC LIMIT -1 OFFSET 100)""")
    suspend fun prune(owner: String, pkg: String)

    @Query("DELETE FROM beta_events")
    suspend fun clearEvents()

    @Transaction
    suspend fun clearAccountData() {
        clearEvents()
        deleteAll()
    }

    @Transaction
    suspend fun record(row: BetaObservationEntity): CommittedPage {
        val owner = row.accountKey
        val pkg = row.packageName
        val previous = get(owner, pkg)
        val kinds = org.jarsi.betascout.domain.changes(previous?.toDomain(), row.toDomain(), started(owner, pkg))
        upsert(row)
        if (kinds.isNotEmpty()) {
            appendEvents(kinds.map { kind ->
                BetaEventEntity(0, owner, pkg, row.checkedAt, kind.name, row.liveStatus, row.observedMembership)
            })
            prune(owner, pkg)
        }
        return CommittedPage(previous?.liveStatus, kinds.firstOrNull { it.programme })
    }

    @Transaction
    suspend fun stamp(owner: String, pkg: String, reason: String) {
        get(owner, pkg)?.let { upsert(it.copy(lastError = reason)) }
    }


    @Query("""
        SELECT o.packageName FROM beta_observations o
        JOIN installed_apps i ON i.packageName = o.packageName
        WHERE o.accountKey = :accountKey AND o.liveStatus IN ('OPEN', 'FULL', 'CLOSED')
        AND EXISTS (SELECT 1 FROM beta_programs WHERE source = 'REMOTE')
        AND NOT EXISTS (SELECT 1 FROM beta_programs b WHERE b.packageName = o.packageName)
    """)
    suspend fun discoveries(accountKey: String): List<String>

    @Query("SELECT * FROM beta_observations")
    fun observeAll(): Flow<List<BetaObservationEntity>>

    /** One-shot read for scan runs; a direct query, not an observable flow. */
    @Query("SELECT * FROM beta_observations")
    suspend fun getAll(): List<BetaObservationEntity>

    @Query("SELECT * FROM beta_observations WHERE accountKey = :accountKey")
    suspend fun getAllForAccount(accountKey: String): List<BetaObservationEntity>

    @Query("SELECT * FROM beta_observations WHERE accountKey = :accountKey AND packageName = :packageName")
    suspend fun get(accountKey: String, packageName: String): BetaObservationEntity?

    @Query("DELETE FROM beta_observations")
    suspend fun deleteAll()

    @Upsert
    suspend fun upsert(observation: BetaObservationEntity)
}

@Dao
interface UserBetaStatusDao {

    @Query("SELECT * FROM user_beta_status")
    fun observeAll(): Flow<List<UserBetaStatusEntity>>

    @Query("SELECT * FROM user_beta_status WHERE packageName = :packageName")
    fun observe(packageName: String): Flow<UserBetaStatusEntity?>

    /** One-shot read for worker runs; a direct query, not an observable flow. */
    @Query("SELECT * FROM user_beta_status")
    suspend fun getAll(): List<UserBetaStatusEntity>

    @Query("SELECT * FROM user_beta_status WHERE packageName = :packageName")
    suspend fun get(packageName: String): UserBetaStatusEntity?

    @Upsert
    suspend fun upsert(status: UserBetaStatusEntity)

    /** Serialize the read with the write so a UI edit also preserves intervening reminders and edits. */
    @Transaction
    suspend fun edit(packageName: String, transform: (UserBetaStatusInfo) -> UserBetaStatusInfo) {
        val current = get(packageName)?.toDomain() ?: UserBetaStatusInfo(packageName)
        upsert(transform(current).toEntity())
    }

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertMissing(statuses: List<UserBetaStatusEntity>)

    @Query("UPDATE user_beta_status SET lastRemindedAt = :at WHERE packageName IN (:packages)")
    suspend fun setReminderTime(packages: List<String>, at: Long)

    @Transaction
    suspend fun markReminded(packages: List<String>, at: Long) {
        for (batch in packages.chunked(SQL_VARIABLE_CHUNK)) {
            insertMissing(batch.map { UserBetaStatusInfo(it).toEntity() })
            setReminderTime(batch, at)
        }
    }
}
