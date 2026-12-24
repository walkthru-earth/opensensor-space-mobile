package space.opensensor.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertFalse
import org.junit.Assert.assertTrue
import org.junit.Assert.fail
import org.junit.Before
import org.junit.Test
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.PartialMeta
import space.opensensor.data.archive.FileArchiveStore
import space.opensensor.data.archive.RoomArchiveIndex
import space.opensensor.data.archive.SyncEngineModule
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.coroutines.WallClock
import space.opensensor.data.local.database.ArchivedFile
import space.opensensor.data.local.database.DerivedArchivedFileQueries
import space.opensensor.demo.DemoSensor
import space.opensensor.storage.AlreadyCommitted
import space.opensensor.storage.testkit.FakeStorageBudget
import java.io.File
import java.nio.file.Files
import java.util.concurrent.ConcurrentHashMap
import java.util.zip.CRC32

/**
 * The shared engine over Android's adapters (`FileArchive`, Room, the History indexer). The adapter-free
 * cases live in `:core:sync` commonTest (`SyncEngineTest`).
 */
class ConcurrentArchiveTest {
    private lateinit var tmp: File
    private lateinit var archive: FileArchive
    private lateinit var engine: SyncEngine
    private val dao = InMemoryDao()
    private val transports = ArrayList<DemoSensor>()
    private val name = "legacy-parquet/retained.parquet"
    private val bytes = requireNotNull(javaClass.classLoader!!.getResourceAsStream("parquet/device/v1-none-90rows-dated.parquet")).use { it.readBytes() }

    @Before
    fun setUp() {
        tmp = Files.createTempDirectory("opensensor-concurrent-archive").toFile()
        archive = FileArchive(tmp)
        engine = androidSyncEngine(archive, dao)
    }

    @After
    fun tearDown() {
        scope.cancel()
        transports.forEach { it.close() }
        tmp.deleteRecursively()
    }

    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)

    private suspend fun device(payload: ByteArray = bytes): Pair<DemoSensor, DeviceSession> {
        val fake = DemoSensor(address = "fake-${transports.size}", chunkDelayMs = 1, liveIntervalMs = 3_600_000)
        transports += fake
        fake.files.clear()
        fake.files += DemoSensor.DemoFile(name, payload)
        return fake to DeviceSession.over(fake, scope).also { it.link.open() }
    }

    private suspend fun download(device: Pair<DemoSensor, DeviceSession>, thing: String, progress: (FileProgress) -> Unit = {}): FileOutcome =
        engine.download(device.second, thing, device.first.address, name, device.first.files.single().bytes.size.toLong(), device.first.maxRead, onProgress = progress)

    @Test
    fun `thing identities cannot select the archive root or its parent`() {
        for (thing in listOf(".", "..")) {
            try {
                archive.fileFor(thing, name)
                fail("thing must remain a child namespace")
            } catch (_: IllegalArgumentException) {
                assertFalse(archive.fileFor("thing-a", name).exists())
            }
        }
    }

    @Test
    fun `different things transfer the same relative filename at the same time`() = runBlocking {
        withTimeout(10_000) {
            val aBytes = thingParquetFixture(bytes, "thing-a")
            val bBytes = thingParquetFixture(bytes, "thing-b")
            val a = device(aBytes)
            val b = device(bBytes)
            val bothStarted = java.util.concurrent.CountDownLatch(2)
            fun started(progress: FileProgress) {
                if (progress.bytesDone == 0L) {
                    bothStarted.countDown()
                    assertTrue("distinct archive identities must open concurrently", bothStarted.await(5, java.util.concurrent.TimeUnit.SECONDS))
                }
            }
            val first = async(kotlinx.coroutines.Dispatchers.Default) { download(a, "thing-a", ::started) }
            val second = async(kotlinx.coroutines.Dispatchers.Default) { download(b, "thing-b", ::started) }
            val outcomes = listOf(first.await(), second.await())
            assertTrue(outcomes.all { it is FileOutcome.Synced })
            assertEquals(0, outcomes.filterIsInstance<FileOutcome.Synced>().count { it.alreadyArchived })
            assertArrayEquals(aBytes, archive.fileFor("thing-a", name).readBytes())
            assertArrayEquals(bBytes, archive.fileFor("thing-b", name).readBytes())
            assertEquals(2, dao.rows.size)
            assertTrue(dao.rows.values.all { it.isIndexed })
        }
    }

    @Test
    fun `same thing and filename has one writer and the waiter rechecks verified bytes`() = runBlocking {
        withTimeout(10_000) {
            val a = device()
            val b = device()
            val first = async { download(a, "thing-a") }
            val second = async { download(b, "thing-a") }
            val outcomes = listOf(first.await(), second.await())
            assertTrue(outcomes.all { it is FileOutcome.Synced })
            assertEquals(1, outcomes.filterIsInstance<FileOutcome.Synced>().count { it.alreadyArchived })
            val windows = (bytes.size + a.first.maxRead - 1) / a.first.maxRead
            assertEquals(windows, a.first.readCount + b.first.readCount)
            assertEquals(1, dao.rows.size)
            assertEquals(1, dao.upserts)
            assertArrayEquals(bytes, archive.fileFor("thing-a", name).readBytes())
            assertFalse(archive.partialRoot.walkTopDown().any { it.isFile })
        }
    }

    @Test
    fun `changed producer bytes never replace an existing verified archive`() = runBlocking {
        val a = device()
        assertTrue(download(a, "thing-a") is FileOutcome.Synced)
        val changed = bytes.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }
        val b = device(changed)
        assertTrue(download(b, "thing-a") is FileOutcome.Mismatch)
        assertEquals(0, b.first.readCount)
        assertArrayEquals(bytes, archive.fileFor("thing-a", name).readBytes())
        assertEquals(1, dao.upserts)
    }

    @Test
    fun `corrupted local archive is preserved and surfaced instead of silently overwritten`() = runBlocking {
        val a = device()
        assertTrue(download(a, "thing-a") is FileOutcome.Synced)
        val corrupted = bytes.copyOf().also { it[100] = (it[100].toInt() xor 1).toByte() }
        archive.fileFor("thing-a", name).writeBytes(corrupted)
        val b = device()
        assertTrue(download(b, "thing-a") is FileOutcome.Mismatch)
        assertArrayEquals(corrupted, archive.fileFor("thing-a", name).readBytes())
        assertEquals(0, b.first.readCount)
    }

    @Test
    fun `corrupted resumable prefix is retried from zero in the same download`() = runBlocking {
        val crc32 = CRC32().also { it.update(bytes) }.value
        val prefix = bytes.size / 2
        archive.openPartial(ArchiveKey("thing-a", name), PartialMeta(bytes.size.toLong(), crc32)).first.use { writer ->
            writer.writeAt(0, bytes.copyOfRange(0, prefix).also { it[100] = (it[100].toInt() xor 1).toByte() })
        }

        val source = device()
        val result = download(source, "thing-a")

        assertTrue(result is FileOutcome.Synced)
        assertArrayEquals(bytes, archive.fileFor("thing-a", name).readBytes())
        assertFalse(archive.partialRoot.walkTopDown().any { it.isFile })
        val fullWindows = (bytes.size + source.first.maxRead - 1) / source.first.maxRead
        assertTrue("a clean re-read must follow the corrupt resume", source.first.readCount > fullWindows)
        assertEquals(1, dao.upserts)
    }

    @Test
    fun `recorded hash conflict preserves bytes and provenance`() = runBlocking {
        assertTrue(download(device(), "thing-a") is FileOutcome.Synced)
        val key = "thing-a" to name
        val original = requireNotNull(dao.rows[key])
        dao.rows[key] = original.copy(sha256 = "invalid-recorded-fingerprint")
        val b = device()
        assertTrue(download(b, "thing-a") is FileOutcome.Mismatch)
        assertEquals(0, b.first.readCount)
        assertEquals(original.sourceDevice, dao.rows[key]!!.sourceDevice)
        assertArrayEquals(bytes, archive.fileFor("thing-a", name).readBytes())
    }

    @Test
    fun `commit refuses to replace an archive even if a competing writer bypasses the lease`() = runBlocking {
        assertTrue(download(device(), "thing-a") is FileOutcome.Synced)
        archive.openPartial(ArchiveKey("thing-a", name), PartialMeta(bytes.size.toLong(), 0L)).first.use { it.writeAt(0L, bytes) }
        try {
            archive.commit(ArchiveKey("thing-a", name))
            fail("existing archive must not be replaced")
        } catch (_: AlreadyCommitted) {
            assertArrayEquals(bytes, archive.fileFor("thing-a", name).readBytes())
            assertTrue(archive.partialLengths("thing-a").containsKey(name))
        }
    }

    @Test
    fun aDirectoryAtTheFinalPathFailsOnlyThatFileAndKeepsTheVerifiedPartial() = runBlocking {
        assertTrue(archive.fileFor("thing-a", name).mkdirs())

        val outcome = download(device(), "thing-a")

        assertTrue(outcome is FileOutcome.Failed && outcome.storage)
        assertTrue(archive.fileFor("thing-a", name).isDirectory)
        assertTrue(archive.partialLengths("thing-a").containsKey(name))
        assertTrue(dao.rows.isEmpty())
    }

    @Test
    fun `the app collector records a listed thing as an opensensor board`() = runBlocking {
        val recorded = ArrayList<ThingSource>()
        val sources = object : ThingSources {
            override suspend fun get(thing: String) = recorded.firstOrNull { it.thing == thing }
            override suspend fun all() = recorded.toList()
            override suspend fun recordIfAbsent(source: ThingSource) = recorded.add(source)
        }
        val collector = SyncEngineModule.provideArchiveCollector(
            FileArchiveStore(archive, Dispatchers.Unconfined),
            RoomArchiveIndex(dao),
            engine,
            FakeStorageBudget(),
            dao,
            ListCursors.None,
            sources,
            { error("a listing alone derives nothing") },
            WallClock.System,
        )

        withTimeout(10_000) { collector.list(device().second, "thing-a", onlyName = name) }

        assertEquals(listOf(ThingSource("thing-a", "opensensor-board", 1)), recorded)
    }

    private class InMemoryDao : DerivedArchivedFileQueries {
        val rows = ConcurrentHashMap<Pair<String, String>, ArchivedFile>()
        var upserts = 0
            private set
        private fun snapshot() = rows.values.toList()
        override fun observeAll(): Flow<List<ArchivedFile>> = flowOf(snapshot())
        override fun observeForThing(thing: String): Flow<List<ArchivedFile>> = flowOf(snapshot().filter { it.thing == thing })
        override suspend fun forThing(thing: String) = snapshot().filter { it.thing == thing }
        override suspend fun get(thing: String, name: String) = rows[thing to name]
        override suspend fun withSha256(thing: String, sha256: String) = rows.values.filter { it.thing == thing && it.sha256 == sha256 }.sortedBy { it.name }
        override suspend fun markUploaded(thing: String, name: String, sha256: String, atEpochMs: Long): Int {
            val row = get(thing, name)?.takeIf { it.sha256 == sha256 && it.uploadedAtEpochMs == null } ?: return 0
            upsert(row.copy(uploadedAtEpochMs = atEpochMs))
            return 1
        }
        override fun observeCount(): Flow<Int> = flowOf(rows.size)
        override suspend fun unindexed(limit: Int) = snapshot().filter { !it.isIndexed }.take(limit)
        override suspend fun withUtcBetween(thing: String, fromNs: Long, toNs: Long) = snapshot().filter {
            it.thing == thing && it.isIndexed && it.hasUtc && (it.lastUtcNs ?: return@filter false) >= fromNs && (it.firstUtcNs ?: return@filter false) < toNs
        }
        override suspend fun indexedForThing(thing: String) = snapshot().filter { it.thing == thing && it.isIndexed }
        override suspend fun things() = snapshot().map { it.thing }.distinct()
        override suspend fun upsert(file: ArchivedFile) {
            synchronized(rows) { upserts++; rows[file.thing to file.name] = file }
        }
        override suspend fun insertIfAbsent(file: ArchivedFile): Long =
            synchronized(rows) { if (rows.putIfAbsent(file.thing to file.name, file) == null) rows.size.toLong() else -1L }
        override suspend fun deleteAll(thing: String, names: List<String>): Int = names.onEach { delete(thing, it) }.size
        override suspend fun delete(thing: String, name: String) { rows.remove(thing to name) }
    }
}
