package org.jarsi.betascout.data.db

import androidx.room.ColumnInfo
import androidx.room.Entity
import androidx.room.PrimaryKey
import org.jarsi.betascout.domain.BetaSource
import org.jarsi.betascout.domain.KnownBetaStatus
import org.jarsi.betascout.domain.LiveBetaStatus
import org.jarsi.betascout.domain.ObservedMembership
import org.jarsi.betascout.domain.UserBetaState

@Entity(tableName = "installed_apps")
data class InstalledAppEntity(
    @PrimaryKey val packageName: String,
    val label: String,
    val versionName: String?,
    val versionCode: Long,
    val installerPackage: String?,
    val isSystem: Boolean,
    // defaultValue must match MIGRATION_4_5's ALTER TABLE default or Room's
    // schema validation rejects the migrated table.
    @ColumnInfo(defaultValue = "0") val hasLauncher: Boolean,
    val lastScanned: Long,
)

@Entity(tableName = "beta_programs")
data class BetaProgramEntity(
    @PrimaryKey val packageName: String,
    val appName: String,
    val testingUrl: String?,
    val knownStatus: KnownBetaStatus,
    val notes: String?,
    val source: BetaSource,
    val productionVersionCode: Long? = null,
)

@Entity(tableName = "beta_observations", primaryKeys = ["accountKey", "packageName"])
data class BetaObservationEntity(
    val accountKey: String,
    val packageName: String,
    val liveStatus: LiveBetaStatus,
    val observedMembership: ObservedMembership,
    val checkedAt: Long,
    val lastError: String?,
)

@Entity(tableName = "user_beta_status")
data class UserBetaStatusEntity(
    @PrimaryKey val packageName: String,
    val state: UserBetaState,
    val watching: Boolean,
    val reminderIntervalDays: Int,
    val lastCheckedByUser: Long?,
    val userNote: String?,
    val lastRemindedAt: Long?,
)

@Entity(tableName = "tracked_apps")
data class TrackedAppEntity(
    @PrimaryKey val packageName: String,
    val labelHint: String?,
    val trackId: String,
)

@Entity(
    tableName = "beta_events",
    indices = [androidx.room.Index(value = ["accountKey", "packageName", "id"])],
)
data class BetaEventEntity(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val accountKey: String,
    val packageName: String,
    val observedAt: Long,
    val kind: String,
    val liveStatus: LiveBetaStatus,
    val observedMembership: ObservedMembership,
)
