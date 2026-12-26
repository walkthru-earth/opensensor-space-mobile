package space.opensensor.data.sync

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.OpfsArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.storage.MemoryStorageTree
import space.opensensor.storage.OpfsFiles
import space.opensensor.storage.StorageRoots
import kotlin.random.Random
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertTrue
import kotlin.time.Duration
import kotlin.time.TimeSource

/** The engine of both phones over the browser's storage, as a USB sync uses it. */
class OpfsSyncTest {
    private val folder = "test-${Random.nextLong()}"
    private val opened = ArrayList<OpfsFiles>()
    private val index = MemoryArchiveIndex()

    private fun tab() = OpfsFiles("/fixtures/opfs-worker.js", folder).also { opened += it }

    private fun engine(files: OpfsFiles) = SyncEngine(OpfsArchiveStore(files), index)

    private fun parquetLike(size: Int, seed: Int): ByteArray {
        val magic = ParquetVerify.MAGIC
        return magic + Random(seed).nextBytes(size - 2 * magic.size) + magic
    }

    private fun name(i: Int) = "year=2026/month=10/day=${(i / 48 + 1).toString().padStart(2, '0')}/data_${(i % 48).toString().padStart(4, '0')}.parquet"

    private suspend fun SyncEngine.store(name: String, bytes: ByteArray, crc32: Long = ParquetVerify.crc32(bytes)) =
        storeWhole(THING, "usb", name, bytes.size.toLong(), {}, { WholeRead.Bytes(bytes, crc32) }) {}

    @AfterTest
    fun endWorkers() = opened.forEach { it.close() }

    @Test
    fun onlyACheckedFileIsStoredAndNoneIsReplaced() = runTest {
        val engine = engine(tab())
        val good = parquetLike(15_000, 1)
        assertIs<FileOutcome.Mismatch>(engine.store(name(0), good, crc32 = 1))
        assertIs<FileOutcome.Mismatch>(engine.store(name(0), ByteArray(15_000)), "no PAR1")
        val store = OpfsArchiveStore(opened.single())
        assertEquals(emptyList(), store.listFinal())
        assertIs<FileOutcome.Synced>(engine.store(name(0), good))
        assertTrue(assertIs<FileOutcome.Synced>(engine.store(name(0), good)).alreadyArchived)
        assertIs<FileOutcome.Mismatch>(engine.store(name(0), parquetLike(15_000, 2)))
        assertContentEquals(good, store.reader(ArchiveKey(THING, name(0))).use { it.read(0, good.size) })
        assertEquals(1, index.puts)
    }

    @Test
    fun aSecondTabStoresNothingAndSaysItIsTheStorage() = runTest {
        tab().open()
        val outcome = assertIs<FileOutcome.Failed>(engine(tab()).store(name(0), parquetLike(15_000, 1)))
        assertTrue(outcome.storage)
        assertEquals("storage WebStorageException: browser storage: open in another tab", outcome.message)
        assertEquals(0, index.puts)
    }

    /** The tab sleeps after its check, and another one leaves other bytes under that name. */
    @Test
    fun aTakeoverBetweenTheCheckAndTheCommitFailsTheFileAndTheNextSyncStoresIt() = runTest {
        val a = tab()
        val store = OpfsArchiveStore(a)
        val slept = object : ArchiveStore by store {
            override suspend fun commit(key: ArchiveKey) {
                a.close()
                val b = tab()
                OpfsArchiveStore(b).openPartial(key, PartialMeta(9_000, 7)).writeAt(0, ByteArray(4_000))
                b.exists("x")
                b.close()
                store.commit(key)
            }
        }
        val good = parquetLike(15_000, 1)
        assertTrue(assertIs<FileOutcome.Failed>(SyncEngine(slept, index).store(name(0), good)).storage)
        assertEquals(0, index.puts)
        val next = OpfsArchiveStore(tab())
        assertEquals(emptyList(), next.listFinal())
        assertIs<FileOutcome.Synced>(SyncEngine(next, index).store(name(0), good))
        assertContentEquals(good, next.reader(ArchiveKey(THING, name(0))).use { it.read(0, good.size) })
    }

    @Test
    fun theSweepHasTheLimitOfTheJanitor() = assertEquals(StorageJanitor.STALE_PARTIAL_AGE_MS, OpfsFiles.STALE_PARTIAL_MS)

    /** A tab that dies between the commit and the record leaves a whole file, which the shared janitor records. */
    @Test
    fun aFileWithoutARecordIsAdoptedByTheNextTab() = runTest {
        val first = tab()
        engine(first).store(name(0), parquetLike(15_000, 1))
        val record = index.records.single()
        index.remove(record.key)
        first.close()
        val store = OpfsArchiveStore(tab())
        val report = StorageJanitor(StorageRoots(emptyMap()), MemoryStorageTree(), store, index, Dispatchers.Default, keepDays = {}).run()
        assertEquals(1, report.adopted)
        assertEquals(record.sha256, index.records.single().sha256)
    }

    /** Not a limit, only the numbers of docs/web.md. */
    @Test
    fun speedOfAFirstSync() = runTest {
        val files = tab()
        files.open()
        val engine = engine(files)
        val small = List(300) { parquetLike(15_000, it) }
        val large = parquetLike(1024 * 1024, 999)
        val write = timed { small.forEachIndexed { i, bytes -> assertIs<FileOutcome.Synced>(engine.store(name(i), bytes)) } }
        val writeLarge = timed { assertIs<FileOutcome.Synced>(engine.store(name(300), large)) }
        files.close()

        val store = OpfsArchiveStore(tab())
        val open = timed { opened.last().open() }
        lateinit var keys: List<ArchiveKey>
        val list = timed { keys = store.listFinal() }
        assertEquals(301, keys.size)
        val read = timed { for (key in keys) if (key.name != name(300)) assertEquals(15_000, store.reader(key).use { it.size }) }
        val readLarge = timed { assertEquals(1024L * 1024, store.reader(ArchiveKey(THING, name(300))).use { it.size }) }
        println("opfs speed, store 300 x 15 KB $write, store 1 MiB $writeLarge, open $open, list $list, read 300 $read, read 1 MiB $readLarge")
    }

    private inline fun timed(block: () -> Unit): Duration {
        val start = TimeSource.Monotonic.markNow()
        block()
        return start.elapsedNow()
    }

    private companion object {
        const val THING = "53315f5f-cb85-4d8d-b623-d56266084189"
    }
}
