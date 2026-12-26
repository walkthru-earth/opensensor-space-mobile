package space.opensensor.data.sync

import android.content.Context
import android.content.ContextWrapper
import androidx.room3.Room
import androidx.room3.useWriterConnection
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.After
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Before
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import space.opensensor.archive.FileExportSpace
import space.opensensor.data.archive.FileArchiveStore
import space.opensensor.data.archive.RoomArchiveIndex
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.history.DerivedDayFiles
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistoryRepository
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.local.database.AppDatabase
import space.opensensor.data.local.database.GatedDaos
import space.opensensor.data.local.database.configured
import space.opensensor.data.local.database.databaseGate
import space.opensensor.demo.DemoSensor
import space.opensensor.family.air.AirFamily
import space.opensensor.files.FilesController
import space.opensensor.history.HistoryController
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseState
import space.opensensor.storage.JvmStorageTree
import space.opensensor.storage.StorageRole
import space.opensensor.storage.StorageRoots
import java.io.File
import java.util.Collections

/** The shared sync, Files and History over a real database file that has no room for one more row, and over one that lost its bytes. */
class SyncOnFullDiskTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class PathContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = File(name)
    }

    private val thing = "thing-a"
    private val bytes = thingParquetFixture(requireNotNull(javaClass.classLoader!!.getResourceAsStream("parquet/device/v1-none-90rows-dated.parquet")).use { it.readBytes() }, thing)
    private val file by lazy { File(folder.root, AppDatabase.FILE_NAME) }
    private val archive by lazy { FileArchive(folder.root) }
    private val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
    private val uncaught = Collections.synchronizedList(ArrayList<Throwable>())
    private val handler = Thread.getDefaultUncaughtExceptionHandler()
    private lateinit var db: AppDatabase
    private lateinit var gate: DatabaseGate
    private lateinit var daos: GatedDaos
    private val sensor = DemoSensor(address = "fake-0", chunkDelayMs = 0, liveIntervalMs = 3_600_000)

    @Before
    fun setUp() {
        AirFamily.install()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        open()
    }

    private fun open() {
        db = AppDatabase.configured(Room.databaseBuilder<AppDatabase>(PathContext(), file.path))
        // The volume says full too, so only the kind of failure keeps the message away.
        gate = databaseGate(db, file.path, { 0L }, {})
        daos = GatedDaos(db, gate)
    }

    @After
    fun tearDown() {
        // A reader still in SQLite when the database closes would crash the process.
        runBlocking { scope.coroutineContext.job.cancelAndJoin() }
        sensor.close()
        db.close()
        Thread.setDefaultUncaughtExceptionHandler(handler)
        assertTrue("nothing may end the process, got $uncaught", uncaught.isEmpty())
    }

    private suspend fun limitPages(count: Long) = db.useWriterConnection { it.usePrepared("PRAGMA max_page_count = $count") { row -> row.step() } }

    /** [from] is stored with the row, and a long one needs new pages. */
    private suspend fun download(session: DeviceSession, name: String, from: String = "fake-0") =
        androidSyncEngine(archive, daos.archivedFiles).download(session, thing, from, name, bytes.size.toLong(), sensor.maxRead) {}

    @Test
    fun aSyncWithNoRoomSaysSoAndHistoryAndFilesStayUsable() = runBlocking {
        withTimeout(30_000) {
            val first = "legacy-parquet/first.parquet"
            val second = "legacy-parquet/second.parquet"
            sensor.files.clear()
            sensor.files += DemoSensor.DemoFile(first, bytes)
            sensor.files += DemoSensor.DemoFile(second, bytes)
            val session = DeviceSession.over(sensor, scope).also { it.link.open() }
            assertTrue(download(session, first) is FileOutcome.Synced)

            val store = FileArchiveStore(archive, Dispatchers.IO)
            val index = RoomArchiveIndex(daos.archivedFiles)
            val files = FilesController(scope, store, index, FileExportSpace(File(folder.root, "export")), flowOf(thing))
            val repository = HistoryRepository(archive, daos.archivedFiles, daos.metricBuckets, DerivedDayFiles.NONE, gate)
            val history = HistoryController(
                scope, repository.reader, repository.tiers, index, MetricCatalog.shared, FileTemplates.SERVED,
                currentThing = flowOf(thing), things = flowOf(listOf(thing)), trackWindow = repository.tracks::observeWindow,
            )
            files.state.first { it.shown.size == 1 }
            history.state.first { !it.initializing }

            limitPages(1)
            val outcome = download(session, second, from = "s".repeat(50_000))
            assertTrue("the sync reports its storage failure, got $outcome", outcome is FileOutcome.Failed && outcome.storage)
            assertEquals(DatabaseState.Open, gate.state.value)
            assertEquals(listOf(first), files.state.value.shown.map { it.name })
            assertArrayEquals(bytes, archive.fileFor(thing, first).readBytes())
            // A screen opened now reads as well, and a removal, which frees room, reaches the lists.
            val later = FilesController(scope, store, index, FileExportSpace(File(folder.root, "export")), flowOf(thing))
            later.state.first { it.shown.size == 1 }
            daos.archivedFiles.delete(thing, first)
            files.state.first { it.shown.isEmpty() }
            history.state.first { it.files.total == 0 }

            limitPages(1L shl 30)
            assertTrue(download(session, second, from = "s".repeat(50_000)) is FileOutcome.Synced)
            files.state.first { it.shown.size == 1 }
            assertEquals(DatabaseState.Open, gate.state.value)
        }
    }

    @Test
    fun theRecordingsAreListedAgainAfterTheDatabaseFileWasEmptied() = runBlocking {
        val name = "legacy-parquet/first.parquet"
        assertTrue(gate.tryOpen())
        db.close()
        folder.root.listFiles().orEmpty().filter { it.name.startsWith(AppDatabase.FILE_NAME + "-") }.forEach { it.delete() }
        file.writeBytes(ByteArray(0))
        archive.fileFor(thing, name).apply { parentFile!!.mkdirs() }.writeBytes(bytes)
        open()

        assertTrue(gate.tryOpen())
        val index = RoomArchiveIndex(daos.archivedFiles)
        val roots = StorageRoots(mapOf(StorageRole.Archive to archive.root.path))
        assertEquals(1, StorageJanitor(roots, JvmStorageTree(), FileArchiveStore(archive, Dispatchers.IO), index, Dispatchers.IO, keepDays = {}).run().adopted)
        assertEquals(listOf(name to StorageJanitor.ADOPTED_SOURCE), index.observeAll().first().map { it.name to it.sourceDevice })
        assertTrue(daos.knownDevices.allByLastConnected().isEmpty())
    }
}
