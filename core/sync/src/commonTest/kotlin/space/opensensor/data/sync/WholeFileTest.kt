package space.opensensor.data.sync

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PrunedFile
import space.opensensor.archive.PrunedFiles
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.storage.StorageClass
import space.opensensor.storage.StorageException
import space.opensensor.storage.testkit.FakeStorageBudget
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Files of a link without `OPEN` and `READ`, through the same archive rules as [SyncEngineTest]. */
class WholeFileTest {
    private val store = MemoryArchiveStore()
    private val index = MemoryArchiveIndex()
    private val name = "thing=t/data_1000.parquet"
    private val key = ArchiveKey("t", name)
    private val bytes = FakeArchiveDevice.fakeParquet(1, 3_000)
    private val crc32 = ParquetVerify.crc32(bytes)
    private val whole = WholeRead.Bytes(bytes, crc32)

    private fun TestScope.engine(coordinator: DeviceCoordinator = DeviceCoordinator()) =
        SyncEngine(store, index, clock = { 1_000L }, coordinator = coordinator, io = StandardTestDispatcher(testScheduler))

    private suspend fun SyncEngine.store(read: WholeRead, settled: MutableList<FileOutcome> = ArrayList()): FileOutcome =
        storeWhole("t", "usb", name, bytes.size.toLong(), settled::add, { read }) {}

    @Test
    fun aCheckedFileIsCommittedAndRecordedOnce() = runTest {
        val settled = ArrayList<FileOutcome>()
        val first = engine().store(whole, settled)
        val second = engine().store(whole, settled)

        assertEquals(listOf(first, second), settled)
        assertFalse(assertIs<FileOutcome.Synced>(first).alreadyArchived)
        assertTrue(assertIs<FileOutcome.Synced>(second).alreadyArchived)
        assertContentEquals(bytes, store.files[ArchiveLayout.finalPath(key)])
        assertEquals(1, store.files.size)
        assertEquals(1, index.puts)
        assertEquals(crc32, index.records.single().crc32)
        assertEquals(0, store.openWriters)
    }

    @Test
    fun badBytesNeverTouchThePartialOfAnotherLink() = runTest {
        store.openPartial(key, PartialMeta(bytes.size.toLong(), crc32)).use { it.writeAt(0, bytes.copyOf(1_000)) }
        val before = store.files.mapValues { it.value.copyOf() }

        val bad = listOf(
            WholeRead.Bytes(bytes, crc32 + 1),
            WholeRead.Bytes(bytes.copyOf(2_000), crc32),
            bytes.copyOf().also { it[0] = 0 }.let { WholeRead.Bytes(it, ParquetVerify.crc32(it)) },
        )
        for (read in bad) assertIs<FileOutcome.Mismatch>(engine().store(read))
        assertIs<FileOutcome.Failed>(engine().store(WholeRead.Broken("damaged")))
        assertIs<FileOutcome.DeviceError>(engine().store(WholeRead.Refused("refused")))

        assertEquals(before.keys, store.files.keys)
        for ((path, content) in before) assertContentEquals(content, store.files[path])

        assertIs<FileOutcome.Synced>(engine().store(whole))
        assertContentEquals(bytes, store.files[ArchiveLayout.finalPath(key)])
    }

    @Test
    fun aDifferentSavedCopyIsKept() = runTest {
        val other = FakeArchiveDevice.fakeParquet(2, 3_000)
        store.files[ArchiveLayout.finalPath(key)] = other
        assertIs<FileOutcome.Mismatch>(engine().store(whole))
        assertContentEquals(other, store.files[ArchiveLayout.finalPath(key)])
    }

    @Test
    fun aRemovedFileIsNotReadAndAFullDiskIsAStorageFailure() = runTest {
        val removed = object : PrunedFiles by PrunedFiles.None {
            override suspend fun forThing(thing: String) = listOf(PrunedFile("t", name, bytes.size.toLong(), crc32, 1L))
        }
        var reads = 0
        val outcome = engine(DeviceCoordinator(removed)).storeWhole(
            "t",
            "usb",
            name,
            bytes.size.toLong(),
            read = {
                reads++
                whole
            },
        ) {}
        assertIs<FileOutcome.Removed>(outcome)
        assertEquals(0, reads)

        store.failWrite = { StorageException("no space") }
        assertTrue(assertIs<FileOutcome.Failed>(engine().store(whole)).storage)
        assertEquals(0, store.openWriters)
    }

    @Test
    fun aCollectionPlansWholeFilesAndForgetsNothingAShortListingLeavesOut() = runTest {
        val collector = ArchiveCollector(store, index, engine(), FakeStorageBudget(), testTimeSource)
        val listed = listOf(Frame.File(bytes.size.toLong(), name), Frame.File(500, "../up.parquet"))
        // A partial of a radio link does not shorten this one, whose bytes all arrive again.
        store.openPartial(key, PartialMeta(bytes.size.toLong(), crc32)).use { it.writeAt(0, bytes.copyOf(1_000)) }
        val progress = ArrayList<CollectionProgress>()

        val first = collector.collectWhole("t", "usb", listed, onProgress = progress::add) { entry, onFile ->
            onFile(FileProgress(entry.name, entry.bytes, entry.bytes, 0, 0))
            whole
        }
        assertEquals(listOf(FileNotSaved("../up.parquet", FileProblem.INVALID_ENTRY)), first.notSaved)
        assertEquals(1, first.newFiles)
        assertEquals(bytes.size.toLong(), progress.first().bytesTotal)
        assertEquals(bytes.size.toLong(), progress.last().receivedBytes)

        collector.collectWhole("t", "usb", emptyList()) { _, _ -> error("nothing to read") }
        assertEquals(1, index.records.size)
    }

    @Test
    fun aThingHasASourceOnlyWithItsFirstFile() = runTest {
        val sources = ArrayList<String>()
        val collector = ArchiveCollector(store, index, engine(), FakeStorageBudget(), testTimeSource, recordSource = { sources += it })
        val listed = listOf(Frame.File(bytes.size.toLong(), name), Frame.File(bytes.size.toLong(), "thing=t/data_1015.parquet"))
        collector.collectWhole("t", "import", listed) { _, _ -> WholeRead.Refused("not a file of this sensor") }
        assertEquals(emptyList(), sources)
        collector.collectWhole("t", "import", listed) { _, _ -> whole }
        assertEquals(listOf("t"), sources, "once for both files")
        collector.collectWhole("t", "usb", listed) { _, _ -> error("nothing to read") }
        assertEquals(listOf("t", "t"), sources, "a run with nothing new still notes it, as a radio link does")
    }

    @Test
    fun aStorageFailureChecksRoomByTheSameRuleAsThePlan() = runTest {
        val names = listOf("thing=t/data_1000.parquet", "thing=t/data_1015.parquet")
        val listed = names.map { Frame.File(bytes.size.toLong(), it) }
        for (listedName in names) {
            store.openPartial(ArchiveKey("t", listedName), PartialMeta(bytes.size.toLong(), crc32)).use { it.writeAt(0, bytes.copyOf(1_000)) }
        }
        store.failWrite = { failing -> if (failing.name == names[0]) StorageException("write refused") else null }
        // Room for what the files still add. The bytes of a partial are on the disk already and are
        // written over in place.
        val grows = listed.sumOf { it.bytes - 1_000 }
        val budget = FakeStorageBudget(StorageClass.entries.associateWith { grows + ARCHIVE_HEADROOM_BYTES })
        val progress = ArrayList<CollectionProgress>()

        val summary = ArchiveCollector(store, index, engine(), budget, testTimeSource).collectWhole("t", "usb", listed, onProgress = progress::add) { _, _ -> whole }

        assertEquals(listOf(FileNotSaved(names[0], FileProblem.STORAGE)), summary.notSaved)
        assertEquals(1, summary.newFiles)
        assertContentEquals(bytes, store.files[ArchiveLayout.finalPath(ArchiveKey("t", names[1]))])
        assertEquals(List(2) { StorageClass.Durable to grows + ARCHIVE_HEADROOM_BYTES }, budget.reservations)
        assertEquals(listed.sumOf { it.bytes }, progress.first().bytesTotal, "every byte arrives again")
    }
}
