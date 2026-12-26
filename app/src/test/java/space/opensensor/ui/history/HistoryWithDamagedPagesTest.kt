package space.opensensor.ui.history

import android.content.Context
import android.content.ContextWrapper
import androidx.room3.Room
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.job
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withTimeout
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertTrue
import org.junit.Rule
import org.junit.Test
import org.junit.rules.TemporaryFolder
import space.opensensor.data.history.DerivedDayFiles
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistoryRepository
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.local.database.AppDatabase
import space.opensensor.data.local.database.ArchivedFile
import space.opensensor.data.local.database.GatedDaos
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.data.local.database.configured
import space.opensensor.data.local.database.databaseGate
import space.opensensor.data.local.di.DatabaseModule
import space.opensensor.data.sync.FileArchive
import space.opensensor.history.HistoryController
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import java.io.File
import java.util.Collections

/** The small tables open and the rows History reads are damaged, so the failure comes after the open. */
class HistoryWithDamagedPagesTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class PathContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = File(name)
    }

    private val address = "AA:BB:CC:DD:EE:FF"
    private val thing = "53315f5f-cb85-4d8d-b623-d56266084189"

    private fun open(file: File) = AppDatabase.configured(Room.databaseBuilder<AppDatabase>(PathContext(), file.path))

    /** Overwrites the first page of [table] and of each of its indexes. */
    private fun damage(file: File, table: String) {
        val connection = BundledSQLiteDriver().open(file.path)
        val pages = ArrayList<Long>()
        val size = connection.prepare("PRAGMA page_size").use { it.step(); it.getLong(0).toInt() }
        connection.prepare("SELECT rootpage FROM sqlite_master WHERE tbl_name = '$table' AND rootpage > 0").use { while (it.step()) pages += it.getLong(0) }
        connection.close()
        val bytes = file.readBytes()
        for (page in pages) bytes.fill(7, ((page - 1) * size).toInt(), (page * size).toInt())
        file.writeBytes(bytes)
    }

    @Test
    fun aDamagedArchiveTableBringsTheMessage() = historyKeepsTheAppAlive("archived_file")

    @Test
    fun aDamagedHistoryTableBringsTheMessage() = historyKeepsTheAppAlive("metric_bucket")

    private fun historyKeepsTheAppAlive(table: String) = runBlocking {
        val file = File(folder.root, AppDatabase.FILE_NAME)
        open(file).apply {
            val daos = GatedDaos(this, DatabaseGate(open = {}))
            daos.knownDevices.upsert(KnownDevice(address = address, name = "Roof", thing = thing, deviceId = null, firmware = null, lastSeenEpochMs = 1L, lastConnectedEpochMs = 1L))
            daos.archivedFiles.upsert(ArchivedFile(thing = thing, name = "a.parquet", bytes = 1, crc32 = 1, sha256 = "a", syncedAtEpochMs = 1, sourceDevice = address))
            close()
        }
        damage(file, table)
        val damaged = file.readBytes()

        val db = open(file)
        val gate = databaseGate(db, file.path, { Long.MAX_VALUE }, {})
        // A ViewModel's scope, which has no handler of its own.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val uncaught = Collections.synchronizedList(ArrayList<Throwable>())
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            assertTrue("the small tables still open", gate.tryOpen())
            val module = DatabaseModule()
            val daos = module.provideGatedDaos(db, gate)
            val known = daos.knownDevices
            val history = HistoryRepository(FileArchive(folder.root), module.provideArchivedFileDao(daos), module.provideMetricBucketDao(daos), DerivedDayFiles.NONE, gate)
            HistoryController(
                scope = scope,
                reader = history.reader,
                tiers = history.tiers,
                index = history.index,
                catalog = MetricCatalog.shared,
                templates = FileTemplates.SERVED,
                currentThing = known.observeAll().map { list -> list.firstOrNull { it.address == address }?.thing },
                things = module.provideThingEpochDao(daos).observeForDevice(address).map { epochs -> epochs.map { it.thing } },
                trackWindow = history.tracks::observeWindow,
            )
            delay(1_000)
            assertTrue("nothing may end the process, got $uncaught", uncaught.isEmpty())
            withTimeout(10_000) { gate.state.first { it is DatabaseState.Failed } }
            assertEquals(DatabaseState.Failed(DatabaseProblem.OTHER), gate.state.value)
            assertArrayEquals(damaged, file.readBytes())
        } finally {
            // A reader still in SQLite when the database closes would crash the process.
            scope.coroutineContext.job.cancelAndJoin()
            Thread.setDefaultUncaughtExceptionHandler(handler)
            db.close()
        }
    }
}
