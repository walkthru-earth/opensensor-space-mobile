package space.opensensor.data.local.database

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/**
 * A thing generation observed on an enrolled endpoint. Historical entries never reparent files:
 * archive identity and Hive paths retain their original thing. The address is the current app's
 * enrollment key, not a permanent physical-device ID or authorization for a replacement endpoint.
 * Legacy migration entries have no recorded BLE verification. They preserve existing associations.
 * No foreign key to `known_device`, since an epoch can be recorded before its row. Archive provenance
 * lives in each file's Hive path, so an epoch only lists an enrollment's earlier things. Forget on both
 * phones calls [KnownDeviceDao.forget], which drops the `known_device` row and every epoch at its
 * address, epochs left with no row included, in one transaction (#351, #394).
 */
@Entity(tableName = "thing_epoch", primaryKeys = ["address", "thing"])
data class ThingEpoch(
    val address: String,
    val thing: String,
    val deviceId: String?,
    val firstSeenEpochMs: Long,
    val observedFromAuthenticatedBle: Boolean,
)

@Dao
interface ThingEpochDao {
    /** Ignore a repeat observation so the first-seen provenance is immutable. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun recordIfAbsent(epoch: ThingEpoch): Long

    @Query("SELECT * FROM thing_epoch WHERE address = :address ORDER BY firstSeenEpochMs, thing")
    suspend fun forDevice(address: String): List<ThingEpoch>

    @Query("SELECT * FROM thing_epoch WHERE address = :address ORDER BY firstSeenEpochMs, thing")
    fun observeForDevice(address: String): Flow<List<ThingEpoch>>
}
