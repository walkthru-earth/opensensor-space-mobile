package space.opensensor.data.local.database

import androidx.room3.Dao
import androidx.room3.Entity
import androidx.room3.Index
import androidx.room3.Insert
import androidx.room3.OnConflictStrategy
import androidx.room3.PrimaryKey
import androidx.room3.Query
import androidx.room3.Transaction
import androidx.room3.migration.Migration
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.async.executeSQL
import kotlinx.coroutines.flow.Flow
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.TemplateUse
import space.opensensor.model.BoardTemplate

/**
 * One verified Parquet file in the local archive. The row key is `(thing, name)`. The file is
 * immutable, so `bytes` and `crc32` are consistency checks against the device manifest. The same
 * file anywhere else, such as the cloud, is found by `(thing, sha256)` and its File Item id (#273).
 *
 * A row exists only after the file passed size + CRC-32 + `PAR1` verification and was renamed
 * into place: a partial or mismatched download never gets a row.
 */
@Entity(
    tableName = "archived_file",
    indices = [
        Index(value = ["thing", "name"], unique = true),
        Index(value = ["thing", "sha256"]),
        Index("templateSha256"),
        Index("dictionarySha256"),
    ],
)
data class ArchivedFile(
    @PrimaryKey(autoGenerate = true) val id: Long = 0,
    val thing: String,
    /** Relative Hive path exactly as the device reported it. */
    val name: String,
    val bytes: Long,
    /** CRC-32 (IEEE) as an unsigned 32-bit value. */
    val crc32: Long,
    val sha256: String,
    val syncedAtEpochMs: Long,
    /** Bluetooth address (or fake id) of the device the copy came from. */
    val sourceDevice: String,

    // ---- History index (schema v5). All nullable: null means "not indexed yet" (a row written before
    // v4, or a file the reader refused — see indexError). Derived from the file's own footer/rows by
    // `ParquetIndexer`, never from the Hive name.
    /** When the index below was computed; null until then. */
    val indexedAtEpochMs: Long? = null,
    /** Why indexing failed (`ParquetFormatException` message), else null. */
    val indexError: String? = null,
    val rows: Long? = null,
    val rowGroups: Int? = null,
    val bootId: String? = null,
    /** `file.purpose` of the `opensensor` footer, `telemetry` for thing data, `codec-comparison-duplicate-rows` for benchmark copies. */
    val purpose: String? = null,
    /** Rows with a UTC timestamp and their span (the event time column, held in nanoseconds). 0 / null for unsynced files. */
    val utcRows: Long? = null,
    val firstUtcNs: Long? = null,
    val lastUtcNs: Long? = null,
    val firstMonoUs: Long? = null,
    val lastMonoUs: Long? = null,
    val firstSeq: Long? = null,
    val lastSeq: Long? = null,

    // ---- Estimated time (schema v6). An older app set it for files with no UTC rows.
    // `ArchiveIndexRepair.clearEstimates` empties it, and nothing writes it now.
    val estFirstUtcNs: Long? = null,
    val estLastUtcNs: Long? = null,
    val estAnchorFile: String? = null,

    // ---- Footer digests (schema v5). The `dictionary.sha256` and `template.sha256` the file names, so
    // History resolves its template at each derive and a newly served template rebuilds its days.
    val dictionarySha256: String? = null,
    val templateSha256: String? = null,

    // ---- Upload status (schema v6, #273). When an upload status listing first showed this file in the
    // cloud with the same File Item id and SHA-256, else null.
    val uploadedAtEpochMs: Long? = null,
) {
    /** The same test as [space.opensensor.archive.ArchiveRecord.isIndexed]. */
    val isIndexed: Boolean get() = indexedAtEpochMs != null && indexError == null

    /** The file has real UTC rows. */
    val hasUtc: Boolean get() = (utcRows ?: 0L) > 0L

    /** The file is placed on the timeline by an estimate only. */
    val hasEstimatedUtc: Boolean get() = !hasUtc && estFirstUtcNs != null && estLastUtcNs != null

    /** Real or estimated span start/end, whichever the file has. */
    val timelineFirstNs: Long? get() = if (hasUtc) firstUtcNs else estFirstUtcNs
    val timelineLastNs: Long? get() = if (hasUtc) lastUtcNs else estLastUtcNs
}

/**
 * The identity columns of one archived file, all the sync planner compares against a listing. A
 * projection, so a planner input never loads the history index columns (#63).
 */
data class ArchivedFileIdentity(val thing: String, val name: String, val bytes: Long, val crc32: Long)

/** A thing's newest timed end, null when its timed files carry no end. */
data class ThingTimedEnd(val thing: String, val lastNs: Long?)

/** Per-thing archive totals for the device list, computed in SQL instead of over every row. */
data class ThingArchiveGlance(
    val thing: String,
    val files: Int,
    val lastSyncedMs: Long?,
    /** Newest `lastUtcNs` of the thing, null when no file has UTC rows. */
    val lastDataUtcNs: Long?,
)

/** One pair of footer digests the files of a thing carry, with the newest row and sync of those files. */
data class ThingTemplateKey(val thing: String, val dictionarySha256: String?, val templateSha256: String?, val lastUtcNs: Long?, val syncedAtEpochMs: Long)

/** The board template of each thing, the newest one [templates] resolves, by the same rule as [FileTemplates.newestOf]. */
fun List<ThingTemplateKey>.newestTemplates(templates: FileTemplates = FileTemplates.SERVED): Map<String, BoardTemplate> =
    groupBy { it.thing }.mapNotNull { (thing, keys) ->
        templates.newestUsed(keys.map { TemplateUse(it.dictionarySha256, it.templateSha256, it.lastUtcNs, it.syncedAtEpochMs) })?.let { thing to it }
    }.toMap()

/**
 * The rows the app reads. A `data_` file without a slot name is ignored (`DataFileName.isIgnored`), so it
 * stays in the table and on disk and no list, count or chart holds it. `GLOB` has no alternation, so two
 * loose forms come first and the hours 24 to 29, the minutes 05, 35, 10 and 40 and the numbers 00 and 01
 * are then taken out.
 */
private const val READ = "(name NOT GLOB '*/data_*' OR ((name GLOB '*/data_[0-2][0-9][0134][05].parquet' " +
    "OR name GLOB '*/data_[0-2][0-9][0134][05]_[0-9][0-9].parquet') AND name NOT GLOB '*/data_2[4-9]*' " +
    "AND name NOT GLOB '*/data_??[03]5*' AND name NOT GLOB '*/data_??[14]0*' AND name NOT GLOB '*_0[01].parquet'))"

/**
 * The reads of many rows leave out ignored files ([READ]). [get], the writes and [things] do not, since
 * a caller with a key means that row and a thing is known by any file it has.
 */
@Dao
interface ArchivedFileDao {
    @Query("SELECT * FROM archived_file WHERE $READ ORDER BY name")
    fun observeAll(): Flow<List<ArchivedFile>>

    @Query("SELECT * FROM archived_file WHERE thing = :thing AND $READ ORDER BY name")
    fun observeForThing(thing: String): Flow<List<ArchivedFile>>

    @Query("SELECT * FROM archived_file WHERE thing = :thing AND $READ")
    suspend fun forThing(thing: String): List<ArchivedFile>

    /** Identity columns of one thing's files. Room re-runs it only when `archived_file` changes. */
    @Query("SELECT thing, name, bytes, crc32 FROM archived_file WHERE thing = :thing AND $READ ORDER BY name")
    fun observeIdentitiesForThing(thing: String): Flow<List<ArchivedFileIdentity>>

    @Query("SELECT thing, name, bytes, crc32 FROM archived_file WHERE thing = :thing AND $READ ORDER BY name")
    suspend fun identitiesForThing(thing: String): List<ArchivedFileIdentity>

    /** One row per thing with files, for the device list (count, last sync, newest data). */
    @Query(
        "SELECT thing, COUNT(*) AS files, MAX(syncedAtEpochMs) AS lastSyncedMs, MAX(lastUtcNs) AS lastDataUtcNs " +
            "FROM archived_file WHERE $READ GROUP BY thing"
    )
    fun observeThingGlances(): Flow<List<ThingArchiveGlance>>

    /**
     * The template digests of each thing's files, one row per pair, for the device list ([newestTemplates]).
     * Every pair, since the newest file may name a template this phone cannot resolve yet.
     */
    @Query(
        "SELECT thing, dictionarySha256, templateSha256, MAX(lastUtcNs) AS lastUtcNs, MAX(syncedAtEpochMs) AS syncedAtEpochMs FROM archived_file " +
            "WHERE (dictionarySha256 IS NOT NULL OR templateSha256 IS NOT NULL) AND $READ GROUP BY thing, dictionarySha256, templateSha256"
    )
    fun observeThingTemplateKeys(): Flow<List<ThingTemplateKey>>

    /** The things with at least one file that went up to the cloud, for Discover's "Includes your sensor" (#273). */
    @Query("SELECT DISTINCT thing FROM archived_file WHERE uploadedAtEpochMs IS NOT NULL AND $READ")
    fun observeUploadedThings(): Flow<List<String>>

    /** True while any file waits for its first index pass, without reading the rows. */
    @Query("SELECT EXISTS(SELECT 1 FROM archived_file WHERE indexedAtEpochMs IS NULL AND $READ)")
    fun observeAnyNeverIndexed(): Flow<Boolean>

    /** The newest real or estimated end per thing over files History can place, as `ArchiveIndex.latestTimedEnds`. */
    @Query(
        "SELECT thing, MAX(CASE WHEN utcRows > 0 THEN lastUtcNs ELSE estLastUtcNs END) AS lastNs FROM archived_file " +
            "WHERE indexedAtEpochMs IS NOT NULL AND indexError IS NULL AND (purpose IS NULL OR purpose = 'telemetry') " +
            "AND (utcRows > 0 OR (estFirstUtcNs IS NOT NULL AND estLastUtcNs IS NOT NULL)) AND $READ GROUP BY thing"
    )
    fun observeLatestTimed(): Flow<List<ThingTimedEnd>>

    @Query("SELECT * FROM archived_file WHERE thing = :thing AND name = :name")
    suspend fun get(thing: String, name: String): ArchivedFile?

    @Query("SELECT COUNT(*) FROM archived_file WHERE $READ")
    fun observeCount(): Flow<Int>

    /**
     * `REPLACE`, not `@Upsert`, for the same reason as `DerivedDayDao.upsert`: auto-generated id plus a
     * unique `(thing, name)` index means `@Upsert` cannot update a row it did not fetch first. The
     * indexer passes fetched rows (id set), but `SyncEngine` writes a fresh row after a verified
     * download and must win over any stale row of the same name.
     */
    @Insert(onConflict = OnConflictStrategy.REPLACE)
    suspend fun upsert(file: ArchivedFile)

    /** Inserts only when (thing, name) has no row. Returns the new row id, or -1 when one exists. */
    @Insert(onConflict = OnConflictStrategy.IGNORE)
    suspend fun insertIfAbsent(file: ArchivedFile): Long

    /**
     * Reads the row of `(thing, name)` and writes [transform] of it in one transaction, the same as
     * Room's `withTransaction`, so two writers of different columns never lose each other's change (#60).
     */
    @Transaction
    suspend fun update(thing: String, name: String, transform: (ArchivedFile) -> ArchivedFile) {
        get(thing, name)?.let { upsert(transform(it)) }
    }

    /** Rows not yet indexed, or whose last attempt failed and may pass now, the SQL form of [ArchiveRecord.needsIndex]. */
    @Query("SELECT * FROM archived_file WHERE (indexedAtEpochMs IS NULL OR (indexError IS NOT NULL AND indexError != '${ArchiveRecord.OTHER_FORMAT}')) AND $READ ORDER BY (indexedAtEpochMs IS NULL) DESC, name LIMIT :limit")
    suspend fun unindexed(limit: Int): List<ArchivedFile>

    /**
     * Indexed telemetry files of one thing on the timeline between [fromNs, toNs): real UTC rows,
     * or an estimated span (§4.6) when the file has none. A file with no start or no end stays out,
     * as in `ArchiveRecord.onTimeline`. Ordered by (real or estimated) first time.
     */
    @Query(
        "SELECT * FROM archived_file WHERE thing = :thing AND indexedAtEpochMs IS NOT NULL AND indexError IS NULL " +
            "AND (purpose IS NULL OR purpose = 'telemetry') AND $READ " +
            "AND (CASE WHEN utcRows > 0 THEN lastUtcNs ELSE estLastUtcNs END) >= :fromNs " +
            "AND (CASE WHEN utcRows > 0 THEN firstUtcNs ELSE estFirstUtcNs END) < :toNs " +
            "ORDER BY CASE WHEN utcRows > 0 THEN firstUtcNs ELSE estFirstUtcNs END"
    )
    suspend fun withUtcBetween(thing: String, fromNs: Long, toNs: Long): List<ArchivedFile>

    /** Indexed files of one thing (for the time-estimate pass). */
    @Query("SELECT * FROM archived_file WHERE thing = :thing AND indexedAtEpochMs IS NOT NULL AND indexError IS NULL AND $READ")
    suspend fun indexedForThing(thing: String): List<ArchivedFile>

    /**
     * True when an indexed file's footer names one of [descs], or names one of [dicts] with a desc that
     * is not one of [pinned] (`desc:dict`), on the digest indices. The SQL form of
     * [space.opensensor.archive.ArchiveRecord.mayResolveAnew].
     */
    @Query(
        "SELECT EXISTS(SELECT 1 FROM archived_file WHERE indexedAtEpochMs IS NOT NULL AND indexError IS NULL AND $READ " +
            "AND (templateSha256 IN (:descs) OR (dictionarySha256 IN (:dicts) " +
            "AND (templateSha256 IS NULL OR templateSha256 || ':' || dictionarySha256 NOT IN (:pinned)))))",
    )
    suspend fun anyIndexedNames(descs: List<String>, dicts: List<String>, pinned: List<String>): Boolean

    @Query("SELECT DISTINCT thing FROM archived_file")
    suspend fun things(): List<String>

    @Query("DELETE FROM archived_file WHERE thing = :thing AND name = :name")
    suspend fun delete(thing: String, name: String)

    /** One statement, so one transaction and one change for every open list. Returns the rows deleted. */
    @Query("DELETE FROM archived_file WHERE thing = :thing AND name IN (:names)")
    suspend fun deleteAll(thing: String, names: List<String>): Int

    /** One thing's files with these bytes, under any name, on the `(thing, sha256)` index. */
    @Query("SELECT * FROM archived_file WHERE thing = :thing AND sha256 = :sha256 AND $READ ORDER BY name")
    suspend fun withSha256(thing: String, sha256: String): List<ArchivedFile>

    /**
     * Sets the upload time of `(thing, name)` from an upload status listing, only while the row still
     * holds [sha256] and has no upload time. Returns the rows changed, 0 or 1.
     */
    @Query(
        "UPDATE archived_file SET uploadedAtEpochMs = :atEpochMs " +
            "WHERE thing = :thing AND name = :name AND sha256 = :sha256 AND uploadedAtEpochMs IS NULL",
    )
    suspend fun markUploaded(thing: String, name: String, sha256: String, atEpochMs: Long): Int
}

/**
 * Version 4 to 5 adds the footer `dictionary.sha256` and `template.sha256` to `archived_file`. Only
 * the file's footer has them, so every row indexed without error is reopened and the back-fill reads
 * each footer once. Until then a row awaits its index and holds its days in History. Both digests are
 * indexed, so a template change asks in one query whether any file names it.
 */
object Migration4To5 : Migration(4, 5) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.executeSQL("ALTER TABLE `archived_file` ADD COLUMN `dictionarySha256` TEXT")
        connection.executeSQL("ALTER TABLE `archived_file` ADD COLUMN `templateSha256` TEXT")
        connection.executeSQL("CREATE INDEX IF NOT EXISTS `index_archived_file_templateSha256` ON `archived_file` (`templateSha256`)")
        connection.executeSQL("CREATE INDEX IF NOT EXISTS `index_archived_file_dictionarySha256` ON `archived_file` (`dictionarySha256`)")
        connection.executeSQL("UPDATE `archived_file` SET `indexedAtEpochMs` = NULL WHERE `indexedAtEpochMs` IS NOT NULL AND `indexError` IS NULL")
    }
}

/**
 * Version 8 to 9 changes no table. The app reads another footer version since then, so what an older app
 * noted about a file can be wrong both ways. Every row indexed without error is reopened and the back-fill reads
 * each footer once. No row and no file goes. Until then a row awaits its index and holds its days in History.
 */
object Migration8To9 : Migration(8, 9) {
    override suspend fun migrate(connection: SQLiteConnection) {
        connection.executeSQL("UPDATE `archived_file` SET `indexedAtEpochMs` = NULL WHERE `indexedAtEpochMs` IS NOT NULL AND `indexError` IS NULL")
    }
}
