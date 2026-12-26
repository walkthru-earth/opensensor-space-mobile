package space.opensensor.data.local.database

import androidx.room3.executeSQL
import androidx.room3.useWriterConnection
import androidx.room3.withWriteTransaction
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.coroutines.yield
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.time.Duration.Companion.seconds

/** What the app relies on in Room, on a real file and real threads. Every wait has a limit, so a lost lock fails the test. */
class AppDatabaseConcurrencyTest {
    private val dir = newTempDir()
    private val path = "$dir/${AppDatabase.FILE_NAME}"
    private val open = ArrayList<AppDatabase>()

    @AfterTest
    fun cleanUp() {
        open.forEach { it.close() }
        deleteTempDir(dir)
    }

    private fun database() = fileAppDatabase(path).also { open += it }

    private fun onThreads(block: suspend () -> Unit) = runBlocking { withContext(Dispatchers.IO) { withTimeout(30.seconds) { block() } } }

    private fun bucket(startS: Long, mean: Float) =
        MetricBucket(thing = "thing", metricId = "pm25", resolution = 86_400, startEpochS = startS, rows = 1, validRows = 1, estimatedRows = 0, mean = mean, min = mean, max = mean, sampleIntervalMs = 0)

    private fun epoch(thing: String) = ThingEpoch("sensor", thing, null, 1, true)

    @Test
    fun anOpenListSeesEachWriteAndNeverAHalfReplacedDay() = onThreads {
        val dao = database().metricBucketDao()
        val seen = Channel<List<Float>>(Channel.UNLIMITED)
        withContext(Dispatchers.IO) {
            val list = launch { dao.observeAllDays("pm25").collect { rows -> seen.send(rows.map { it.mean }) } }
            assertEquals(emptyList(), seen.receive())
            for (n in 1..20) {
                dao.replaceDay("thing", 0, listOf(bucket(0, n.toFloat())))
                // A list may skip a value when writes come fast, so wait for this one. An empty list is the half done day.
                while (true) {
                    val means = seen.receive()
                    assertEquals(1, means.size, "a day without its rows")
                    if (means.single() == n.toFloat()) break
                }
            }
            list.cancelAndJoin()
        }
    }

    @Test
    fun aCancelledTransactionLeavesNoRowAndTheNextWriteWorks() = onThreads {
        val db = database()
        val epochs = db.thingEpochDao()
        val inside = CompletableDeferred<Unit>()
        withContext(Dispatchers.IO) {
            val write = launch {
                db.withWriteTransaction {
                    epochs.recordIfAbsent(epoch("cancelled"))
                    inside.complete(Unit)
                    awaitCancellation()
                }
            }
            inside.await()
            // Readers go on beside the open transaction and do not see its row.
            assertEquals(emptyList(), epochs.forDevice("sensor"))
            write.cancelAndJoin()
        }

        epochs.recordIfAbsent(epoch("kept"))
        assertEquals(listOf("kept"), epochs.forDevice("sensor").map { it.thing })
    }

    @Test
    fun aFailedTransactionLeavesNoRowAndTheNextWriteWorks() = onThreads {
        val db = database()
        val epochs = db.thingEpochDao()
        assertFailsWith<IllegalStateException> {
            db.withWriteTransaction {
                epochs.recordIfAbsent(epoch("failed"))
                error("stop")
            }
        }
        epochs.recordIfAbsent(epoch("kept"))
        assertEquals(listOf("kept"), epochs.forDevice("sensor").map { it.thing })
    }

    /** A screen that closes during the first read must not leave the database half open for the next one. */
    @Test
    fun aCancelledFirstReadLeavesTheDatabaseUsable() = onThreads {
        repeat(30) { n ->
            val db = database()
            withContext(Dispatchers.IO) {
                val first = launch { db.knownDeviceDao().allByLastConnected() }
                if (n % 3 == 1) yield()
                if (n % 3 == 2) delay(1)
                first.cancelAndJoin()
            }
            assertEquals(emptyList(), db.knownDeviceDao().allByLastConnected())
            db.close()
            open -= db
            deleteTempDir(path)
        }
    }

    /**
     * `opensensor.db.lck` and the lock inside the process let one connection at a time create or migrate the file.
     * The step from version 6 adds a column, so it fails when it runs twice.
     */
    @Test
    fun severalOpensOfOneOldFileRunItsStepsOnce() = onThreads {
        writeFile(path, fixtureBytes("room2/closed/${AppDatabase.FILE_NAME}"))
        database().run {
            useWriterConnection { it.executeSQL("ALTER TABLE thing_place DROP COLUMN moving"); it.executeSQL("PRAGMA user_version = 6") }
            close()
            open -= this
        }
        withContext(Dispatchers.IO) {
            val devices = List(4) { database() }.map { db -> async { db.knownDeviceDao().allByLastConnected().size } }.awaitAll()
            assertEquals(listOf(1, 1, 1, 1), devices)
        }
        assertEquals(listOf(false), open.first().thingPlaceDao().observeAll().first().map { it.moving })
    }

    @Test
    fun readersAndWritersOnManyThreadsLoseNothing() = onThreads {
        val db = database()
        withContext(Dispatchers.IO) {
            List(200) { n ->
                async {
                    if (n % 2 == 0) db.thingEpochDao().recordIfAbsent(epoch("thing $n")) else db.thingEpochDao().forDevice("sensor")
                }
            }.awaitAll()
        }
        assertEquals(100, db.thingEpochDao().forDevice("sensor").size)
    }
}
