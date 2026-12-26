package space.opensensor.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.ble.openSession
import kotlin.concurrent.atomics.AtomicInt
import kotlin.concurrent.atomics.AtomicLong
import kotlin.concurrent.atomics.ExperimentalAtomicApi
import kotlin.concurrent.atomics.incrementAndFetch
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.time.Duration.Companion.seconds

/**
 * A slow disk under a download (issue #55). A full writer queue holds the next `READ` window. The
 * gate blocks the writer's thread while the test runs on, so it needs two threads and never runs in
 * the browser.
 */
@OptIn(ExperimentalAtomicApi::class)
class WriterBackpressureTest {
    private val store = MemoryArchiveStore()
    private val index = MemoryArchiveIndex()

    /** Wraps the partial writer so each `writeAt` waits for a pass on the writer's own thread. */
    private class GatedStore(private val inner: ArchiveStore) : ArchiveStore by inner {
        /** One element lets one write through. Closed, it lets every write through. */
        val passes = Channel<Unit>(Channel.UNLIMITED)
        val entered = AtomicInt(0)

        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter {
            val writer = inner.openPartial(key, meta)
            return object : PartialWriter by writer {
                override suspend fun writeAt(offset: Long, payload: ByteArray) {
                    entered.incrementAndFetch()
                    // A disk that does not answer until the test lets a write through.
                    runBlocking { withTimeoutOrNull(10.seconds) { passes.receiveCatching() } } ?: error("the gate never opened")
                    writer.writeAt(offset, payload)
                }
            }
        }
    }

    @Test
    fun aBlockedWriterHoldsTheNextReadAndQueuesAtMostItsCapacity() = runTest {
        val fake = FakeArchiveDevice(backgroundScope)
        val session = openSession(fake, backgroundScope)
        val gated = GatedStore(store)
        // The writer needs a real thread here, since a blocked writeAt blocks the thread it runs on.
        val engine = SyncEngine(gated, index, windowRetryBackoffMs = 5, clock = { 1_000L }, io = Dispatchers.Default)
        val chunk = (fake.mtu - 10).toLong()
        val reported = AtomicLong(-1)

        val download = async {
            val f = fake.files[0]
            engine.download(session, fake.thing, fake.address, f.name, f.bytes.size.toLong(), fake.maxRead, onProgress = { reported.store(it.bytesDone) })
        }

        // Progress is throttled to one report per 100 ms of real time, so each step waits past it.
        suspend fun settle(entered: Int) = withContext(Dispatchers.Default) {
            withTimeout(5_000) { while (gated.entered.load() < entered) delay(5) }
            delay(250)
        }

        settle(entered = 1)
        assertEquals(1, fake.readCount, "no new READ while the writer is blocked")
        for (step in 2..4) {
            gated.passes.send(Unit)
            settle(entered = step)
            // Chunk `step` is being written. The reader handed over two more and waits on the next.
            assertEquals(step, gated.entered.load())
            assertEquals((step + ArchiveWriter.CAPACITY) * chunk, reported.load(), "chunks handed to the writer at step $step")
            assertEquals(1, fake.readCount, "no new READ while the writer is blocked")
        }

        gated.passes.close()
        assertIs<FileOutcome.Synced>(download.await())
        val file = fake.files[0]
        assertContentEquals(file.bytes, store.files[ArchiveLayout.finalPath(ArchiveKey(fake.thing, file.name))])
        val windows = (0 until file.bytes.size step fake.maxRead).map { minOf(fake.maxRead, file.bytes.size - it) }
        assertEquals(windows.sumOf { ((it + chunk - 1) / chunk).toInt() }, gated.entered.load(), "one writeAt per CHUNK")
        assertEquals(2, fake.readCount)
    }
}
