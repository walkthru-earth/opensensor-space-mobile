package space.opensensor.data.archive

import androidx.room.useWriterConnection
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.archive.PrunedFile
import space.opensensor.data.history.LegacyFileCleanup
import space.opensensor.data.history.UtcColumns
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetLogicalType.TimeUnit
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.data.local.database.AppDatabase
import space.opensensor.data.local.database.GatedDaos
import space.opensensor.data.local.database.databaseGate
import space.opensensor.data.local.database.deleteTempDir
import space.opensensor.data.local.database.fileAppDatabase
import space.opensensor.data.local.database.newTempDir
import space.opensensor.data.sync.DeviceCoordinator
import space.opensensor.storage.DatabaseState
import space.opensensor.storage.StorageEntry
import space.opensensor.storage.StorageRole
import space.opensensor.storage.StorageRoots
import space.opensensor.storage.StorageTree
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertTrue

/**
 * Removing recordings from a phone with no space left, over a real database. The page limit is the full
 * disk for the database, and the disk stub gives the space back only when a file is deleted.
 */
class RemovalOnFullDiskTest {
    private val dir = newTempDir()
    private val path = "$dir/${AppDatabase.FILE_NAME}"
    private val db = fileAppDatabase(path)
    private val thing = "thing-a"
    private val key = ArchiveKey(thing, "legacy-parquet/first.parquet")

    @AfterTest
    fun cleanUp() {
        db.close()
        deleteTempDir(dir)
    }

    private suspend fun limitPages(count: Long) = db.useWriterConnection { it.usePrepared("PRAGMA max_page_count = $count") { row -> row.step() } }

    /** A file in the old layout, the only kind the cleanup removes. */
    private fun oldFile(): ByteArray {
        var out = ByteArray(0)
        val sink = object : ParquetSink {
            override fun write(bytes: ByteArray) {
                out += bytes
            }
        }
        ParquetWriter(sink, listOf(ParquetWriter.Column(UtcColumns.EVENT_NS, ParquetType.INT64, timestampUtc = TimeUnit.NANOS))).run {
            begin()
            rowGroup(listOf(ColumnValues.Int64(longArrayOf(1_728_000_000_000_000_000L), null)))
            finish()
        }
        return out
    }

    /** One final file on a disk that has [full] room left until that file is deleted. */
    private class Disk(private val key: ArchiveKey, private var bytes: ByteArray?) :
        ArchiveStore,
        StorageTree {
        val full: Boolean get() = bytes != null
        override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
        override suspend fun discardPartial(key: ArchiveKey) = Unit
        override suspend fun exists(key: ArchiveKey): Boolean = bytes != null
        override fun reader(key: ArchiveKey, partial: Boolean): ByteReader = ByteArrayReader(checkNotNull(bytes))
        override suspend fun commit(key: ArchiveKey) = Unit
        override suspend fun listFinal(thing: String?): List<ArchiveKey> = listOfNotNull(key.takeIf { full })
        override fun list(dir: String): List<StorageEntry> = emptyList()
        override fun delete(path: String) {
            check(path == "/archive/${key.thing}/${key.name}")
            bytes = null
        }
    }

    @Test
    fun removingARecordingFreesTheSpaceItsOwnMarkNeeds() = runTest {
        val file = oldFile()
        val disk = Disk(key, file)
        val gate = databaseGate(db, path, { if (disk.full) 0L else Long.MAX_VALUE }, {})
        val daos = GatedDaos(db, gate)
        val index = RoomArchiveIndex(daos.archivedFiles)
        val room = RoomPrunedFiles(daos.prunedFiles)
        index.put(ArchiveRecord(thing, key.name, file.size.toLong(), 1, "s", 1, "dev"))
        limitPages(1)
        // The free part of the last page fills up first, as on a phone that wrote until nothing fitted.
        var marks = 0
        while (marks < 10_000) {
            try {
                room.put(PrunedFile(thing, "legacy-parquet/${marks.toString().padStart(5, '0')}.parquet", 1, 1, 1))
            } catch (e: Exception) {
                break
            }
            marks++
        }
        assertFails { room.put(PrunedFile(thing, key.name, file.size.toLong(), 1, 1)) }
        // Deleting the file is what gives the database its pages back.
        val pruned = object : space.opensensor.archive.PrunedFiles by room {
            override suspend fun put(file: PrunedFile) {
                if (!disk.full) limitPages(1L shl 30)
                room.put(file)
            }
        }
        val cleanup = LegacyFileCleanup(
            disk,
            index,
            StorageRoots(mapOf(StorageRole.Archive to "/archive")),
            disk,
            DeviceCoordinator(pruned),
            Dispatchers.Default,
            isFull = gate::isFull,
        )

        val report = cleanup.remove(cleanup.plan())
        assertEquals(1, report.removed, "$report after $marks marks")
        assertTrue(!disk.full)
        assertEquals(emptyList(), index.observeAll().first())
        assertTrue(pruned.forThing(thing).any { it.name == key.name && it.bytes == file.size.toLong() }, "sync skips it")
        assertEquals(DatabaseState.Open, gate.state.value)
    }
}
