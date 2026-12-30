package space.opensensor.ui.discover

import android.content.Context
import android.content.ContextWrapper
import androidx.room3.Room
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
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
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.archive.RoomArchiveIndex
import space.opensensor.data.archive.RoomHistoryTiers
import space.opensensor.data.archive.RoomThingPlaces
import space.opensensor.data.history.CellTrackReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.local.database.AppDatabase
import space.opensensor.data.local.database.GatedDaos
import space.opensensor.data.local.database.configured
import space.opensensor.data.local.database.databaseGate
import space.opensensor.discover.DiscoverController
import space.opensensor.discover.DiscoverPorts
import space.opensensor.discover.DiscoverPrefs
import space.opensensor.discover.DiscoverSaved
import space.opensensor.discover.followPhone
import space.opensensor.net.BodyLimit
import space.opensensor.net.HttpRangeEngine
import space.opensensor.net.HttpRangeResponse
import space.opensensor.net.HttpTransportException
import space.opensensor.publicfeed.OpenAqAggregatesFeed
import space.opensensor.publicfeed.platformH3Grid
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import java.io.File
import java.util.Collections

/** Discover is the start tab, so its reads of a damaged database used to end the app at every launch. */
class DiscoverWithoutDatabaseTest {
    @get:Rule
    val folder = TemporaryFolder()

    private class PathContext : ContextWrapper(null) {
        override fun getApplicationContext(): Context = this
        override fun getDatabasePath(name: String): File = File(name)
    }

    private object NoFiles : ArchiveStore {
        override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
        override suspend fun discardPartial(key: ArchiveKey) = Unit
        override suspend fun exists(key: ArchiveKey): Boolean = false
        override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader = error("no files")
        override suspend fun commit(key: ArchiveKey) = Unit
        override suspend fun listFinal(thing: String?): List<ArchiveKey> = emptyList()
    }

    private object NoPrefs : DiscoverPrefs {
        override suspend fun load() = DiscoverSaved()
        override suspend fun save(saved: DiscoverSaved) = Unit
    }

    private object Offline : HttpRangeEngine {
        override suspend fun get(url: String, range: String?, ifRange: String?, ifNoneMatch: String?, limit: BodyLimit): HttpRangeResponse =
            throw HttpTransportException("offline")
    }

    @Test
    fun aDamagedDatabaseDoesNotReachTheScreensScope() = runBlocking {
        val file = folder.newFile(AppDatabase.FILE_NAME).apply { writeBytes(ByteArray(8192) { 7 }) }
        val before = file.readBytes()
        val db = AppDatabase.configured(Room.databaseBuilder<AppDatabase>(PathContext(), file.path))
        val gate = databaseGate(db, file.path, { Long.MAX_VALUE }, {})
        // A ViewModel's scope, which has no handler of its own.
        val scope = CoroutineScope(SupervisorJob() + Dispatchers.Default)
        val uncaught = Collections.synchronizedList(ArrayList<Throwable>())
        val handler = Thread.getDefaultUncaughtExceptionHandler()
        Thread.setDefaultUncaughtExceptionHandler { _, e -> uncaught += e }
        try {
            val daos = GatedDaos(db, gate)
            val index = RoomArchiveIndex(daos.archivedFiles)
            val controller = DiscoverController(scope, OpenAqAggregatesFeed(Offline), platformH3Grid(), NoPrefs, "Africa/Cairo", now = { 0L })
            val ports = DiscoverPorts(
                publicSensors = flowOf(true),
                places = RoomThingPlaces(daos.thingPlaces),
                knownNames = daos.knownDevices.observeAll().map { emptyMap() },
                linked = flowOf(emptySet()),
                tiers = RoomHistoryTiers(daos.metricBuckets),
                uploaded = index.observeUploadedThings(),
                tracks = CellTrackReader(NoFiles, index, Dispatchers.IO),
                nowNs = { 0L },
                metrics = { flowOf(emptyList()) },
            )
            followPhone(controller, scope, ports, gate)
            withTimeout(10_000) {
                assertEquals(DatabaseState.Failed(DatabaseProblem.OTHER), gate.state.first { it is DatabaseState.Failed })
                // The public map follows its switch all the same.
                controller.state.first { it.publicSensors == true }
            }
        } finally {
            // A reader still in SQLite when the database closes would crash the process.
            scope.coroutineContext.job.cancelAndJoin()
            Thread.setDefaultUncaughtExceptionHandler(handler)
            db.close()
        }
        assertTrue("nothing may end the process, got $uncaught", uncaught.isEmpty())
        assertArrayEquals(before, file.readBytes())
    }
}
