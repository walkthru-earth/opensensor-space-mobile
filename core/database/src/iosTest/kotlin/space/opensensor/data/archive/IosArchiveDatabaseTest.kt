@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package space.opensensor.data.archive

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import platform.Foundation.NSData
import platform.Foundation.NSFileManager
import platform.Foundation.create
import platform.Foundation.writeToFile
import platform.posix.EIO
import platform.posix.ENOSPC
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.IosArchiveStore
import space.opensensor.archive.PrunedFile
import space.opensensor.data.local.database.AppDatabase
import space.opensensor.data.local.database.ThingPlaceEntity
import space.opensensor.data.local.database.checkpointDurably
import space.opensensor.data.local.database.deleteTempDir
import space.opensensor.data.local.database.fileBytes
import space.opensensor.data.local.database.isDiskFull
import space.opensensor.data.local.database.newTempDir
import space.opensensor.data.local.database.openAppDatabase
import space.opensensor.data.local.database.prepareDatabaseDirectory
import space.opensensor.data.local.database.writeFile
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.sync.StorageJanitor
import space.opensensor.data.sync.ThingPlace
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import space.opensensor.storage.IosStorageTree
import space.opensensor.storage.StorageException
import space.opensensor.storage.StorageRole
import space.opensensor.storage.StorageRoots
import space.opensensor.storage.posixFailure
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** The iOS index on a real database file, with the one time import of an older build's receipts. */
class IosArchiveDatabaseTest {
    private val base = newTempDir()
    private val finals = "$base/SensorArchive"
    private val dir = "$base/database"
    private val store = IosArchiveStore(finals, "$base/archive-partial")
    private val thing = "53315f5f-cb85-4d8d-b623-d56266084189"
    private val name = "thing=$thing/year=2026/month=09/day=17/data_0930.parquet"
    private val bytes = ParquetVerify.MAGIC + ByteArray(40) { it.toByte() } + ParquetVerify.MAGIC
    private val fm = NSFileManager.defaultManager

    @AfterTest
    fun cleanUp() = deleteTempDir(base)

    private fun write(path: String, content: ByteArray) {
        fm.createDirectoryAtPath(path.substringBeforeLast('/'), true, null, null)
        val data = content.usePinned { NSData.create(bytes = it.addressOf(0), length = content.size.toULong()) }
        check(data.writeToFile(path, true))
    }

    @Test
    fun theFirstOpenImportsTheReceiptsAndALaterOpenDeletesThemAndSettles() = runTest {
        val receipt = "$finals/$thing/$name${ArchiveLayout.LEGACY_RECEIPT_SUFFIX}"
        val prunedFile = "$finals-pruned/pruned.v1"
        write("$finals/$thing/$name", bytes)
        write(receipt, """{"size":${bytes.size},"crc":${ParquetVerify.crc32(bytes)},"sourceDevice":"dev"}""".encodeToByteArray())
        write(prunedFile, "pruned-v1\n$thing\tother.parquet\t46\t5\t11\n".encodeToByteArray())
        val mark = PrunedFile(thing, "other.parquet", 46, 5, 11)

        IosArchiveDatabase(store, dir).apply {
            assertEquals(listOf(name), index.observeAll().first().map { it.name })
            assertEquals(listOf(mark), pruned.observeAll().first())
            close()
        }
        assertTrue(fm.fileExistsAtPath("$dir/${AppDatabase.FILE_NAME}"))
        assertTrue(fm.fileExistsAtPath("$dir/${IosArchiveDatabase.IMPORT_MARKER}"))
        assertTrue(fm.fileExistsAtPath(receipt))
        assertTrue(fm.fileExistsAtPath(prunedFile))

        // A later launch reads the same rows from the file, deletes the old files and replaces nothing.
        write(receipt, """{"size":${bytes.size},"crc":${ParquetVerify.crc32(bytes)},"sourceDevice":"later"}""".encodeToByteArray())
        IosArchiveDatabase(store, dir).apply {
            assertEquals("dev", index.get(ArchiveKey(thing, name))?.sourceDevice)
            assertEquals(listOf(mark), pruned.forThing(thing))
            close()
        }
        assertFalse(fm.fileExistsAtPath(receipt))
        assertFalse(fm.fileExistsAtPath("$finals-pruned"))
        assertTrue(fm.fileExistsAtPath("$dir/${IosArchiveDatabase.IMPORT_SETTLED}"))
    }

    @Test
    fun tryAgainOpensOnlyOnceTheImportThatFailedWorks() = runTest {
        write("$finals/$thing/$name", bytes)
        write("$finals/$thing/$name${ArchiveLayout.LEGACY_RECEIPT_SUFFIX}", """{"size":${bytes.size},"crc":${ParquetVerify.crc32(bytes)}}""".encodeToByteArray())
        // A folder where the marker goes, so the import cannot finish while the database itself reads.
        val blocked = "$dir/${IosArchiveDatabase.IMPORT_MARKER}"
        write("$blocked/file", byteArrayOf(1))
        IosArchiveDatabase(store, dir).apply {
            assertTrue(gate.tryOpen())
            assertFails { index.things() }
            assertEquals<DatabaseState>(DatabaseState.Failed(DatabaseProblem.OTHER), gate.state.value)

            assertFalse(gate.tryOpen(), "the cause is still there")
            assertEquals<DatabaseState>(DatabaseState.Failed(DatabaseProblem.OTHER), gate.state.value)

            fm.removeItemAtPath(blocked, null)
            assertTrue(gate.tryOpen())
            assertEquals(listOf(name), index.observeAll().first().map { it.name })
            assertEquals(DatabaseState.Open, gate.state.value)
            close()
        }
    }

    @Test
    fun aDatabaseFolderThatCannotBeMadeIsAStorageError() {
        write("$dir/file", byteArrayOf(1))
        assertFailsWith<StorageException> { prepareDatabaseDirectory("$dir/file/below/${AppDatabase.FILE_NAME}") }
    }

    /** The text is all [isDiskFull] reads, so a failed system call has to say it there. */
    @Test
    fun aSystemCallWithoutSpaceIsAFullDisk() {
        assertTrue(isDiskFull(posixFailure("cannot write", ENOSPC)))
        assertFalse(isDiskFull(posixFailure("cannot write", EIO)))
    }

    @Test
    fun aBusyCheckpointWritesNoMarkerAndDeletesNothing() = runTest {
        val receipt = "$finals/$thing/$name${ArchiveLayout.LEGACY_RECEIPT_SUFFIX}"
        write("$finals/$thing/$name", bytes)
        write(receipt, """{"size":${bytes.size},"crc":${ParquetVerify.crc32(bytes)}}""".encodeToByteArray())
        val path = "$dir/${AppDatabase.FILE_NAME}"
        openAppDatabase(path).apply {
            checkpointDurably()
            close()
        }
        // A reader on the snapshot before the import keeps a full checkpoint from finishing.
        val reader = BundledSQLiteDriver().open(path)
        try {
            reader.execSQL("BEGIN")
            reader.prepare("SELECT count(*) FROM archived_file").use { it.step() }

            IosArchiveDatabase(store, dir).apply {
                assertFails { index.get(ArchiveKey(thing, name)) }
                // The database is only busy, so no message shows, and a screen's flow waits instead of throwing.
                assertEquals(DatabaseState.Open, gate.state.value)
                close()
            }
            assertFalse(fm.fileExistsAtPath("$dir/${IosArchiveDatabase.IMPORT_MARKER}"))
            assertTrue(fm.fileExistsAtPath(receipt))
        } finally {
            reader.close()
        }

        IosArchiveDatabase(store, dir).apply {
            assertEquals(listOf(name), index.observeAll().first().map { it.name })
            close()
        }
        assertTrue(fm.fileExistsAtPath("$dir/${IosArchiveDatabase.IMPORT_MARKER}"))
    }

    @Test
    fun theUploadedThingsComeFromTheDatabaseFile() = runTest {
        val record = ArchiveRecord(thing, name, bytes.size.toLong(), ParquetVerify.crc32(bytes), "a".repeat(64), 1_000L, "dev")
        IosArchiveDatabase(store, dir).apply {
            index.put(record)
            index.put(record.copy(thing = "other", name = name.replace(thing, "other"), uploadedAtEpochMs = null))
            assertEquals(emptySet(), index.observeUploadedThings().first())
            index.put(record.copy(uploadedAtEpochMs = 2_000L))
            close()
        }
        IosArchiveDatabase(store, dir).apply {
            assertEquals(setOf(thing), index.observeUploadedThings().first())
            close()
        }
    }

    @Test
    fun aThingPlaceOutlivesARelaunchAndGoesWhenRemoved() = runTest {
        val place = ThingPlace(thing, "88283082a7fffff", 1_000L)
        IosArchiveDatabase(store, dir).apply {
            places.put(place)
            close()
        }
        IosArchiveDatabase(store, dir).apply {
            assertEquals(listOf(place), places.observeAll().first())
            places.remove(thing)
            assertEquals(emptyList(), places.observeAll().first())
            close()
        }
    }

    @Test
    fun readersWaitWhileTheFileCannotOpenAndGoOnAfterASecondTry() = runTest {
        val path = "$dir/${AppDatabase.FILE_NAME}"
        openAppDatabase(path).apply {
            thingPlaceDao().put(ThingPlaceEntity(thing, "cell", 1L, false))
            close()
        }
        fun version(value: Int) = BundledSQLiteDriver().open(path).run {
            execSQL("PRAGMA user_version = $value")
            close()
        }
        version(AppDatabase.VERSION + 1)
        val before = fileBytes(path)
        IosArchiveDatabase(store, dir).apply {
            // Every flow a screen collects without its own error handling, where a throw ends the app.
            val places = backgroundScope.async { places.observeAll().first() }
            val records = backgroundScope.async { index.observeAll().first() }
            val days = backgroundScope.async { tiers.observeDays(thing).first() }
            assertEquals<DatabaseState>(DatabaseState.Failed(DatabaseProblem.NEWER_VERSION), gate.state.first { it is DatabaseState.Failed })
            assertTrue(listOf(places, records, days).none { it.isCompleted })
            assertContentEquals(before, fileBytes(path))

            version(AppDatabase.VERSION)
            assertTrue(gate.tryOpen())
            assertEquals(listOf("cell"), places.await().map { it.cell })
            assertEquals(emptyList(), records.await())
            days.await()
            close()
        }
    }

    /** Adopting needs the store and the database only, as in the app's start before the first derive. */
    private fun janitor(database: IosArchiveDatabase) = StorageJanitor(StorageRoots(mapOf(StorageRole.Archive to finals)), IosStorageTree(), store, database.index, Dispatchers.Default, keepDays = {})

    @Test
    fun theRecordingsAreListedAgainAfterTheDatabaseFileWasEmptied() = runTest {
        val path = "$dir/${AppDatabase.FILE_NAME}"
        write("$finals/$thing/$name", bytes)
        IosArchiveDatabase(store, dir).apply {
            index.put(ArchiveRecord(thing, name, bytes.size.toLong(), ParquetVerify.crc32(bytes), "a".repeat(64), 1_000L, "dev"))
            places.put(ThingPlace(thing, "cell", 1L))
            close()
        }
        assertTrue(fm.fileExistsAtPath("$dir/${IosArchiveDatabase.IMPORT_MARKER}"))
        listOf("-wal", "-shm").forEach { fm.removeItemAtPath(path + it, null) }
        writeFile(path, ByteArray(0))

        IosArchiveDatabase(store, dir).apply {
            assertTrue(gate.tryOpen())
            assertEquals(emptyList(), index.observeAll().first())
            assertEquals(1, janitor(this).run().adopted)
            assertEquals(listOf(name to StorageJanitor.ADOPTED_SOURCE), index.observeAll().first().map { it.name to it.sourceDevice })
            assertEquals(emptyList(), places.observeAll().first())
            close()
        }
    }

    @Test
    fun aLockedDatabaseIsNeverAProblem() = runBlocking<Unit> {
        val path = "$dir/${AppDatabase.FILE_NAME}"
        openAppDatabase(path).close()
        val other = BundledSQLiteDriver().open(path)
        try {
            IosArchiveDatabase(store, dir).apply {
                index.things()
                other.execSQL("BEGIN IMMEDIATE")
                assertFails { places.put(ThingPlace(thing, "cell", 1L)) }
                assertEquals(DatabaseState.Open, gate.state.value)
                other.execSQL("ROLLBACK")
                places.put(ThingPlace(thing, "cell", 1L))
                close()
            }
            other.execSQL("PRAGMA locking_mode = EXCLUSIVE")
            other.execSQL("PRAGMA journal_mode = DELETE")
            other.execSQL("BEGIN EXCLUSIVE")
            IosArchiveDatabase(store, dir).apply {
                assertFalse(gate.tryOpen())
                assertEquals(DatabaseState.Opening, gate.state.value)
                close()
            }
        } finally {
            other.close()
        }
    }
}
