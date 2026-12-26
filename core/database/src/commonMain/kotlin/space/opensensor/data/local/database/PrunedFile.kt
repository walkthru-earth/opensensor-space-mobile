package space.opensensor.data.local.database

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.Query
import kotlinx.coroutines.flow.Flow

/** A sensor file the user removed from this phone in Settings. Sync skips it while the device lists the same size. */
@Entity(tableName = "pruned_file", primaryKeys = ["thing", "name"])
data class PrunedFileEntity(
    val thing: String,
    val name: String,
    val bytes: Long,
    val crc32: Long,
    val prunedAtEpochMs: Long,
)

@Dao
interface PrunedFileDao {
    @Query("SELECT * FROM pruned_file ORDER BY thing, name")
    fun observeAll(): Flow<List<PrunedFileEntity>>

    @Query("SELECT * FROM pruned_file WHERE thing = :thing")
    suspend fun forThing(thing: String): List<PrunedFileEntity>

    /** The key is the whole primary key and nothing references the row, so `REPLACE` is an upsert. */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(file: PrunedFileEntity)

    @Query("DELETE FROM pruned_file WHERE thing = :thing AND name = :name")
    suspend fun delete(thing: String, name: String)

    @Query("DELETE FROM pruned_file")
    suspend fun clear(): Int
}
