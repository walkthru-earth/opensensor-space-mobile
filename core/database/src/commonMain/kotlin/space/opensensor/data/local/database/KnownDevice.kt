package space.opensensor.data.local.database

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.Upsert
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.async.executeSQL
import kotlinx.coroutines.flow.Flow
import space.opensensor.data.background.BackgroundSyncDevice

/** A logger we have connected to at least once. Keyed by Bluetooth address. */
@Entity(tableName = "known_device")
data class KnownDevice(
    @PrimaryKey override val address: String,
    /** Advertised local name such as `OS-6b40`, shown as is and never parsed. */
    override val name: String?,
    /** `info.thing` UUID once read; null until the first successful connection. */
    override val thing: String?,
    /** `info.dev`, 12 hex. */
    val deviceId: String?,
    val firmware: String?,
    val lastSeenEpochMs: Long,
    val lastConnectedEpochMs: Long?,
    /**
     * LAN bearer token from `GET_TOKEN`, stored as AES-GCM ciphertext under an Android Keystore key.
     * Rows read through the DAO carry the ciphertext, an opaque value good only for [hasLanToken]
     * and for writing the row back. Plaintext comes only from
     * [space.opensensor.data.local.security.LanCredentialStore], in the data layer. Writes
     * accept 64 hex chars, which the DAO encrypts. Never log it or show it. Schema v2.
     */
    val lanToken: String? = null,
    /** `TOKEN.port` (47390 on today's firmware). Schema v2. */
    val lanPort: Int? = null,
    /**
     * User opted this logger into unattended background syncs (WorkManager, ≥ 15 min apart).
     * Off by default; the switch lives on the Device screen and as a quick toggle on Files. Schema v3.
     */
    val autoSync: Boolean = false,
    /**
     * Companion Device Manager association for this address, once the user approved the system
     * dialog ("wake when nearby"): the id from `AssociationInfo.getId()` on API 33+, or
     * [COMPANION_ASSOCIATED_LEGACY] on API 31–32 where the framework only reports the address.
     * Null = never associated. The framework's own store is the truth; this column is the app's
     * memory of it so the Device screen and the presence service can skip a lookup. Schema v8.
     */
    val companionAssociationId: Int? = null,
) : BackgroundSyncDevice {
    override val hasLanToken: Boolean get() = lanToken != null
    val hasCompanion: Boolean get() = companionAssociationId != null

    /** Safe for logs: identity without the secret. */
    override fun toString(): String =
        "KnownDevice(address=$address, name=$name, thing=$thing, lanToken=${if (lanToken != null) "<set>" else "null"}, lanPort=$lanPort, autoSync=$autoSync, companion=$companionAssociationId)"

    companion object {
        /** API 31–32 associations have no id visible to the app; this marks "associated, id unknown". */
        const val COMPANION_ASSOCIATED_LEGACY = -1
    }
}

@Dao
interface KnownDeviceDao {
    @Query("SELECT * FROM known_device ORDER BY lastSeenEpochMs DESC")
    fun observeAll(): Flow<List<KnownDevice>>

    @Query("SELECT * FROM known_device WHERE address = :address")
    suspend fun get(address: String): KnownDevice?

    @Upsert
    suspend fun upsert(device: KnownDevice)

    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(device: KnownDevice): Long

    @Query("UPDATE known_device SET lastSeenEpochMs = :epochMs, name = COALESCE(:name, name) WHERE address = :address")
    suspend fun touch(address: String, name: String?, epochMs: Long)

    @Query("UPDATE known_device SET lanToken = :tokenHex, lanPort = :port WHERE address = :address")
    suspend fun setLanToken(address: String, tokenHex: String?, port: Int?)

    /**
     * Clears the LAN credential and port only while the row still holds [expected], in one
     * statement, so a credential renewed after [expected] was read survives. Returns the rows changed.
     */
    @Query("UPDATE known_device SET lanToken = NULL, lanPort = NULL WHERE address = :address AND lanToken = :expected")
    suspend fun clearLanTokenIfStored(address: String, expected: String): Int

    /**
     * Records a verified connection on an existing row. Writes identity and timestamps only and
     * never the user's settings or the LAN credential, so changes made meanwhile survive.
     * A null [name] keeps the stored one.
     */
    @Query(
        "UPDATE known_device SET name = COALESCE(:name, name), thing = :thing, deviceId = :deviceId, " +
            "firmware = :firmware, lastSeenEpochMs = :epochMs, lastConnectedEpochMs = :epochMs WHERE address = :address",
    )
    suspend fun recordConnection(address: String, name: String?, thing: String?, deviceId: String?, firmware: String?, epochMs: Long)

    /**
     * [recordConnection] for a hardware id that was pinned again after a reflash. The saved name can be the
     * one from before it, so [linkName], the name the Bluetooth link holds, replaces it, unless a scan heard
     * the sensor since its last connection and may have saved the new one. [recordConnection] writes one
     * instant to both times and [touch] moves only the last seen one, so they differ after a scan. It is
     * one statement, so a name that a scan saves just before it is kept.
     */
    @Query(
        "UPDATE known_device SET name = CASE WHEN name IS NOT NULL AND lastSeenEpochMs IS NOT lastConnectedEpochMs THEN name " +
            "ELSE COALESCE(:linkName, name) END, thing = :thing, deviceId = :deviceId, " +
            "firmware = :firmware, lastSeenEpochMs = :epochMs, lastConnectedEpochMs = :epochMs WHERE address = :address",
    )
    suspend fun recordRepinnedConnection(address: String, linkName: String?, thing: String?, deviceId: String?, firmware: String?, epochMs: Long)

    @Query("SELECT * FROM known_device WHERE thing = :thing LIMIT 1")
    suspend fun findByThing(thing: String): KnownDevice?

    @Query("UPDATE known_device SET autoSync = :enabled WHERE address = :address")
    suspend fun setAutoSync(address: String, enabled: Boolean)

    /** Devices the worker should try, most recently connected first. */
    @Query("SELECT * FROM known_device WHERE autoSync = 1 ORDER BY lastConnectedEpochMs DESC")
    suspend fun autoSyncDevices(): List<KnownDevice>

    /** Every known device for "Collect from all loggers", most recently connected first. */
    @Query("SELECT * FROM known_device ORDER BY lastConnectedEpochMs DESC")
    suspend fun allByLastConnected(): List<KnownDevice>

    @Query("SELECT COUNT(*) FROM known_device WHERE autoSync = 1")
    fun observeAutoSyncCount(): Flow<Int>

    @Query("UPDATE known_device SET companionAssociationId = :associationId WHERE address = :address")
    suspend fun setCompanionAssociation(address: String, associationId: Int?)

    /** Devices with a stored LAN token and the switch on: the only ones a Wi-Fi-arrival run can reach. */
    @Query("SELECT COUNT(*) FROM known_device WHERE autoSync = 1 AND lanToken IS NOT NULL")
    suspend fun autoSyncLanCount(): Int

    @Query("DELETE FROM known_device WHERE address = :address")
    suspend fun delete(address: String)

    /** Every Thing epoch at [address], with or without a row. Only [forget] calls it. */
    @Query("DELETE FROM thing_epoch WHERE address = :address")
    suspend fun deleteThingEpochs(address: String)

    /**
     * Forget on both phones. Drops the row at [address] and every Thing epoch there, epochs left with
     * no row included, in one transaction, so a failure keeps both and Forget can run again (#394).
     */
    @Transaction
    suspend fun forget(address: String) {
        delete(address)
        deleteThingEpochs(address)
    }
}

/**
 * Version 7 to 8 clears every LAN token that is not `enc1` ciphertext, with its port, so no plaintext
 * token stays in the table of a sensor that never connects again. The next bonded Bluetooth session
 * fetches a new one. `secure_delete` overwrites the freed bytes. Nothing else changes. The prefix stays
 * fixed here, as a migration always runs on version 7 data.
 */
object Migration7To8 : Migration(7, 8) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.executeSQL("PRAGMA secure_delete = ON")
        connection.executeSQL("UPDATE `known_device` SET `lanToken` = NULL, `lanPort` = NULL WHERE `lanToken` IS NOT NULL AND substr(`lanToken`, 1, 5) != 'enc1:'")
    }
}
