package space.opensensor.usb

import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.sync.ArchiveCollector
import space.opensensor.data.sync.CollectionProgress
import space.opensensor.data.sync.DeviceCoordinator
import space.opensensor.data.sync.FileNotSaved
import space.opensensor.data.sync.FileOutcome
import space.opensensor.data.sync.FileProblem
import space.opensensor.data.sync.SyncEngine
import space.opensensor.link.DisconnectCause
import space.opensensor.link.LinkClosedException
import space.opensensor.storage.testkit.FakeStorageBudget
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class SerialCollectorTest {
    private val store = MemoryArchiveStore()
    private val index = MemoryArchiveIndex()
    private val coordinator = DeviceCoordinator()
    private val log = ArrayList<String>()

    private fun TestScope.archive(): ArchiveCollector {
        val engine = SyncEngine(store, index, clock = { 1_000L }, coordinator = coordinator, log = log::add, io = StandardTestDispatcher(testScheduler))
        return ArchiveCollector(store, index, engine, FakeStorageBudget(), testTimeSource)
    }

    private suspend fun TestScope.collect(
        console: FakeConsole,
        outcomes: MutableList<FileOutcome> = ArrayList(),
        progress: MutableList<CollectionProgress> = ArrayList(),
    ): SerialCollection = SerialArchiveClient.use(console, time = testTimeSource) { SerialCollector(archive()).collect(it, outcomes::add, progress::add) }

    private fun saved(console: FakeConsole, file: FakeConsole.BoardFile) = store.files[ArchiveLayout.finalPath(ArchiveKey(console.thing, file.name))]

    @Test
    fun filesLandUnderTheirThingAndNameWithTheReceiptOfAnyLink() = runTest {
        val console = FakeConsole()
        console.logBetween = { at -> FakeConsole.LOGS[at % FakeConsole.LOGS.size] }
        val progress = ArrayList<CollectionProgress>()
        val run = collect(console, progress = progress)

        assertEquals(console.thing, run.identity.thing)
        assertEquals(2, run.summary.newFiles)
        assertEquals(emptyList(), run.summary.notSaved)
        for (file in console.files) {
            assertContentEquals(file.bytes, saved(console, file))
            val record = index.records.single { it.name == file.name }
            assertEquals(console.thing, record.thing)
            assertEquals(file.bytes.size.toLong(), record.bytes)
            assertEquals(ParquetVerify.crc32(file.bytes), record.crc32)
            assertEquals(SerialCollector.SOURCE, record.sourceDevice)
        }
        assertEquals(2_000, progress.last().receivedBytes)
        assertFalse(log.any { FakeConsole.SECRET in it }, "the log quotes the stream")
        assertTrue(coordinator.tryAdmit(console.thing), "the thing is free again")
    }

    @Test
    fun aSavedFileIsNotReadAgain() = runTest {
        collect(FakeConsole())
        val again = FakeConsole()
        val run = collect(again)
        assertEquals(0, run.summary.newFiles)
        assertTrue(run.summary.complete)
        assertFalse(again.commands.any { it.startsWith("parquet get") })
        assertEquals(2, index.puts)
    }

    @Test
    fun aBadFileIsNeverSavedAndTheNextOneIs() = runTest {
        val console = FakeConsole()
        val (bad, good) = console.files
        console.answer = { command, _ ->
            if (command == "parquet get ${bad.name}") FakeConsole.transfer(bad.name, bad.bytes, crc32 = 1).joinToString("") { "$it\n" } else null
        }
        val run = collect(console)
        assertEquals(listOf(FileNotSaved(bad.name, FileProblem.CHECK_FAILED)), run.summary.notSaved)
        assertEquals(setOf(ArchiveLayout.finalPath(ArchiveKey(console.thing, good.name))), store.files.keys)
        assertEquals(listOf(good.name), index.records.map { it.name })
    }

    @Test
    fun aFileThatIsNotParquetOrNotTheListedSizeIsNeverSaved() = runTest {
        val console = FakeConsole()
        val (noMagic, resized) = console.files
        console.files[0] = FakeConsole.BoardFile(noMagic.name, noMagic.bytes.copyOf().also { it[0] = 0 })
        console.answer = { command, _ ->
            if (command == "parquet get ${resized.name}") FakeConsole.transfer(resized.name, FakeConsole.parquet(5, 900)).joinToString("") { "$it\n" } else null
        }
        val run = collect(console)
        assertEquals(setOf(FileProblem.CHECK_FAILED), run.summary.notSaved.map { it.problem }.toSet())
        assertEquals(2, run.summary.notSaved.size)
        assertTrue(store.files.isEmpty())
        assertTrue(index.records.isEmpty())
    }

    @Test
    fun aPulledCableKeepsWhatWasSavedAndTheNextRunFetchesTheRest() = runTest {
        val console = FakeConsole()
        val (first, second) = console.files
        console.answer = { command, _ -> if (command == "parquet get ${second.name}") console.reply(command).take(700) + FakeConsole.UNPLUG else null }
        val thrown = assertFailsWith<LinkClosedException> { collect(console) }
        assertEquals(DisconnectCause.PeerClosed(), thrown.disconnectCause)
        assertContentEquals(first.bytes, saved(console, first))
        assertEquals(1, store.files.size, "no partial is left")

        val next = FakeConsole()
        collect(next)
        assertEquals(listOf("parquet get ${second.name}"), next.commands.filter { it.startsWith("parquet get") })
        assertContentEquals(second.bytes, saved(console, second))
    }

    @Test
    fun aListingWithALostLineForgetsNothing() = runTest {
        collect(FakeConsole())
        val short = FakeConsole()
        short.files.removeAt(0)
        collect(short)
        assertEquals(2, index.records.size)
        assertEquals(2, store.files.size)
    }

    @Test
    fun filesOutsideTheBoundsAreReported() = runTest {
        val console = FakeConsole()
        console.files += FakeConsole.BoardFile("tiny.parquet", ByteArray(5))
        val run = collect(console)
        assertEquals(listOf(FileNotSaved("tiny.parquet", FileProblem.REFUSED)), run.summary.notSaved)
        assertEquals(3, run.summary.files)
    }

    @Test
    fun anOddFileOfAnotherThingIsLeftOutAsOnBluetooth() = runTest {
        val console = FakeConsole()
        val other = "thing=11111111-2222-3333-4444-555555555555/year=2026/month=09/day=15/"
        console.files += FakeConsole.BoardFile(other + "data_1000.parquet", ByteArray(5))
        console.files += FakeConsole.BoardFile(other + "data_1015.parquet", FakeConsole.parquet(6, 400))
        val run = collect(console)
        assertTrue(run.summary.complete, run.summary.notSaved.toString())
        assertEquals(2, run.summary.newFiles)
        assertFalse(console.commands.any { other in it })
    }

    @Test
    fun aThingAnotherLinkCollectsIsBusy() = runTest {
        val console = FakeConsole()
        assertTrue(coordinator.tryAdmit(console.thing))
        val thrown = assertFailsWith<LinkClosedException> { collect(console) }
        assertEquals(DisconnectCause.Busy, thrown.disconnectCause)
        assertFalse("parquet list" in console.commands)
        assertFalse(coordinator.tryAdmit(console.thing), "the other link keeps its claim")
    }
}
