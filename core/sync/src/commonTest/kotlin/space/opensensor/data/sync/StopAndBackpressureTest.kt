package space.opensensor.data.sync

import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.currentTime
import kotlinx.coroutines.test.runCurrent
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveStore
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.ble.openSession
import space.opensensor.data.protocol.Opcode
import space.opensensor.link.LinkEvent
import space.opensensor.storage.testkit.FakeStorageBudget
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * Stop and a late reply after Stop, over the link a run shares with the next one (issue #55). Stop
 * must not wait for the device, and the link settles the abandoned `READ` and the owed `CLOSE`.
 * `WriterBackpressureTest` has the slow disk, which needs a second thread.
 */
class StopAndBackpressureTest {
    private val store = MemoryArchiveStore()
    private val index = MemoryArchiveIndex()

    private fun TestScope.engine(archive: ArchiveStore = store) =
        SyncEngine(archive, index, windowRetryBackoffMs = 5, clock = { 1_000L }, io = StandardTestDispatcher(testScheduler))

    private fun finalBytes(thing: String, name: String): ByteArray? = store.files[ArchiveLayout.finalPath(ArchiveKey(thing, name))]

    private suspend fun SyncEngine.pull(session: DeviceSession, fake: FakeArchiveDevice, at: Int, progress: (FileProgress) -> Unit = {}): FileOutcome {
        val f = fake.files[at]
        return download(session, fake.thing, fake.address, f.name, f.bytes.size.toLong(), fake.maxRead, onProgress = progress)
    }

    @Test
    fun stopDuringReadReturnsAtOnceThenTheLinkSendsAbortAndCloseAndTheNextViewResumes() = runTest {
        val fake = FakeArchiveDevice(backgroundScope).apply { chunkDelayMs = 1 }
        val first = openSession(fake, backgroundScope)
        val file = fake.files[0]

        val job = launch { engine().pull(first, fake, 0) }
        advanceTimeBy(20)
        runCurrent()
        assertEquals(1, fake.readCount, "the first READ window is streaming")

        val stopAt = currentTime
        job.cancelAndJoin()
        assertTrue(currentTime - stopAt < 100, "Stop took ${currentTime - stopAt} ms of virtual time")

        // The link runs in the background scope, so let virtual time pass for its drain.
        delay(1_000)
        val afterRead = fake.requests.drop(fake.requests.indexOf(Opcode.READ) + 1)
        assertEquals(listOf(Opcode.ABORT, Opcode.CLOSE), afterRead, "requests ${fake.requests}")
        val held = assertNotNull(store.partialLengths(fake.thing)[file.name], "the partial stays for resume")
        assertTrue(held > 0, "bytes written before Stop are kept")

        fake.chunkDelayMs = 0
        val second = DeviceSession(first.link, first.transport)
        val progress = ArrayList<FileProgress>()
        assertIs<FileOutcome.Synced>(engine().pull(second, fake, 0) { progress += it })

        assertEquals(held, fake.readOffsets[1], "the second view resumes from the partial, reads ${fake.readOffsets}")
        assertEquals(held, progress.first().resumedFrom)
        assertContentEquals(file.bytes, finalBytes(fake.thing, file.name))
        assertEquals(Opcode.CLOSE, fake.requests.last())
    }

    @Test
    fun aLateClosedAfterAStoppedRunIsConsumedAndTheNextRunListsEveryFile() = runTest {
        val events = ArrayList<LinkEvent>()
        val fake = FakeArchiveDevice(backgroundScope).apply {
            chunkDelayMs = 1
            closedDelayMs = 1_500
        }
        val first = DeviceSession.over(fake, backgroundScope, log = events::add).also { it.link.open() }
        val collector = ArchiveCollector(store, index, engine(), FakeStorageBudget(), testTimeSource)

        val runA = launch { collector.collect(first, fake.thing, fake.address, fake.maxRead) {} }
        advanceTimeBy(20)
        runCurrent()
        assertEquals(1, fake.readCount, "run A is inside its first READ")
        runA.cancelAndJoin()

        fake.chunkDelayMs = 0
        val second = DeviceSession(first.link, first.transport)
        val startB = currentTime
        val summary = collector.collect(second, fake.thing, fake.address, fake.maxRead) {}

        assertEquals(3, summary.files)
        assertTrue(summary.complete)
        assertEquals(3, summary.newFiles)
        assertEquals(fake.files.sumOf { it.bytes.size.toLong() }, summary.newBytes)
        fake.files.forEach { assertContentEquals(it.bytes, finalBytes(fake.thing, it.name)) }
        // Run B's requests queued behind the owed CLOSE, whose CLOSED came 1.5 s later.
        assertTrue(currentTime - startB >= 1_500, "run B waited ${currentTime - startB} ms")
        val tail = fake.requests.drop(fake.requests.indexOf(Opcode.ABORT))
        // The STATUS that asks whether the board has LIST_SINCE goes first. This board does not.
        assertEquals(listOf(Opcode.ABORT, Opcode.CLOSE, Opcode.STATUS, Opcode.LIST), tail.take(4), "requests ${fake.requests}")
        assertTrue(events.any { it is LinkEvent.CloseSent }, events.toString())
        assertTrue(events.any { it is LinkEvent.Drained && it.op == Opcode.CLOSE }, events.toString())
        assertTrue(events.none { it is LinkEvent.ForeignDropped }, "no late frame reached run B, $events")
    }
}
