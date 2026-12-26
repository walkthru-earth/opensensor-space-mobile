@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package space.opensensor.data.local.database

import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import space.opensensor.storage.DatabaseFailure
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** SQLite in its worker over the browser's own storage. The test server sends no COOP or COEP header, as GitHub Pages. */
class WebDatabaseTest {
    private val file = ArchivedFile(
        thing = "thing", name = "day=01/data.parquet", bytes = 1, crc32 = 0xFFFFFFFF, sha256 = "a", syncedAtEpochMs = 1, sourceDevice = "s",
        firstUtcNs = 1_790_000_000_123_456_789, lastUtcNs = Long.MAX_VALUE, firstMonoUs = Long.MIN_VALUE,
    )

    /** Runs [block] on a worker that is stopped afterwards, as the browser does with a closed tab. */
    private suspend fun <T> tab(block: suspend (WebSqliteDriver) -> T): T {
        val worker = SqliteWorker()
        try {
            return block(WebSqliteDriver(worker))
        } finally {
            worker.stop()
        }
    }

    /** The browser frees the files of a stopped worker a moment later. */
    private suspend fun <T> whenFree(block: suspend () -> T): T {
        repeat(100) {
            try {
                return block()
            } catch (e: Exception) {
                if (failureOf(e) != DatabaseFailure.BUSY) throw e
                delay(50)
            }
        }
        return block()
    }

    private suspend fun SQLiteConnection.run(sql: String) = prepare(sql).run {
        try {
            step()
        } finally {
            close()
        }
    }

    private suspend fun empty(driver: WebSqliteDriver) = whenFree { driver.open(WEB_DATABASE_PATH) }.run {
        run("PRAGMA writable_schema = ON")
        run("DELETE FROM sqlite_master")
        run("PRAGMA writable_schema = OFF")
        run("PRAGMA user_version = 0")
        run("VACUUM")
        close()
    }

    @Test
    fun thePageHasNoSharedMemorySoNoHeaderHelpsHere() = assertFalse(crossOriginIsolated())

    @Test
    fun rowsOutliveTheWorkerAndNanosecondsStayExact() = runTest {
        tab { driver ->
            empty(driver)
            openAppDatabase(driver).archivedFileDao().upsert(file)
        }
        tab { driver ->
            val rows = whenFree { openAppDatabase(driver).archivedFileDao().observeAll().first() }
            assertEquals(listOf(file.copy(id = 1)), rows)
        }
    }

    /** The tab closes with rows written and no commit. The next one rolls them back from the journal. */
    @Test
    fun aTabThatClosesInsideATransactionLeavesTheRowsBeforeIt() = runTest {
        tab { driver ->
            empty(driver)
            val connection = driver.open(WEB_DATABASE_PATH)
            connection.run("CREATE TABLE t (n INTEGER, filler TEXT)")
            connection.run("INSERT INTO t VALUES (1, 'kept')")
            connection.run("PRAGMA cache_size = 1")
            connection.run("BEGIN IMMEDIATE")
            assertTrue(connection.inTransaction())
            // More than the cache, so pages are already in the file.
            repeat(50) { connection.run("INSERT INTO t VALUES (2, hex(randomblob(4000)))") }
        }
        tab { driver ->
            val connection = whenFree { driver.open(WEB_DATABASE_PATH) }
            val count = connection.prepare("SELECT count(*), min(n), max(n) FROM t")
            assertTrue(count.step())
            assertEquals(listOf(1L, 1L, 1L), (0..2).map(count::getLong))
            count.close()
            empty(driver.also { connection.close() })
        }
    }

    @Test
    fun aSecondTabIsBusyUntilTheFirstCloses() = runTest {
        tab { second ->
            tab { first ->
                empty(first)
                val e = assertFailsWith<SQLiteException> { second.open(WEB_DATABASE_PATH) }
                assertEquals(DatabaseFailure.BUSY, failureOf(e))
            }
            whenFree { second.open(WEB_DATABASE_PATH) }.close()
        }
    }

    @Test
    fun aMissingFileIsNotMadeByAskingForItsVersion() = runTest {
        tab { driver ->
            empty(driver)
            assertNull(driver.openExisting("/none.db"))
            assertNull(driver.openExisting("/none.db"))
        }
    }

    @Test
    fun everyTypeComesBackAsItWent() = runTest {
        tab { driver ->
            val connection = driver.open(":memory:")
            val statement = connection.prepare("SELECT ?, ?, ?, ?, ?, ?")
            statement.bindLong(1, Long.MIN_VALUE)
            statement.bindDouble(2, 2.0)
            statement.bindText(3, "μg/m³ حساس")
            statement.bindBlob(4, byteArrayOf(-128, 0, 127))
            statement.bindNull(5)
            assertTrue(statement.step())
            assertEquals(
                listOf(SQLITE_DATA_INTEGER, SQLITE_DATA_FLOAT, SQLITE_DATA_TEXT, SQLITE_DATA_BLOB, SQLITE_DATA_NULL, SQLITE_DATA_NULL),
                (0..5).map(statement::getColumnType),
            )
            assertEquals(Long.MIN_VALUE, statement.getLong(0))
            assertEquals(2.0, statement.getDouble(1))
            assertEquals("μg/m³ حساس", statement.getText(2))
            assertContentEquals(byteArrayOf(-128, 0, 127), statement.getBlob(3))
            assertFalse(statement.step())
            assertFailsWith<SQLiteException> { statement.getLong(0) }
            statement.reset()
            statement.bindLong(1, 5)
            assertTrue(statement.step())
            assertEquals(5, statement.getLong(0))
            assertEquals("μg/m³ حساس", statement.getText(2), "a reset keeps what was bound")
        }
    }

    @Test
    fun anErrorCarriesTheCodeOfSqlite() = runTest {
        tab { driver ->
            val connection = driver.open(":memory:")
            assertTrue("Error code: 1," in assertFailsWith<SQLiteException> { connection.prepare("SELECT nothing FROM nowhere") }.message.orEmpty())
            connection.run("CREATE TABLE t (n INTEGER PRIMARY KEY)")
            connection.run("INSERT INTO t VALUES (1)")
            val twice = assertFailsWith<SQLiteException> { connection.run("INSERT INTO t VALUES (1)") }.message.orEmpty()
            assertTrue("UNIQUE constraint failed" in twice, twice)
        }
    }

    @Test
    fun aCancelledTransactionLeavesNoRowAndTheNextWriteWorks() = runTest {
        val db = inMemoryAppDatabase()
        val inside = CompletableDeferred<Unit>()
        val write = launch {
            db.withWriteTransaction {
                db.archivedFileDao().upsert(file)
                inside.complete(Unit)
                awaitCancellation()
            }
        }
        inside.await()
        write.cancelAndJoin()
        db.archivedFileDao().upsert(file.copy(name = "kept"))
        assertEquals(listOf("kept"), db.archivedFileDao().observeAll().first().map { it.name })
        db.close()
    }

    /** The caller leaves while `BEGIN` is on its way, and still learns that a transaction is open. */
    @Test
    fun aCancelledStatementStillReportsItsTransaction() = runTest {
        tab { driver ->
            val connection = driver.open(":memory:")
            val begin = launch { connection.run("BEGIN") }
            testScheduler.runCurrent()
            begin.cancelAndJoin()
            assertTrue(connection.inTransaction())
            connection.run("CREATE TABLE t (n INTEGER PRIMARY KEY ON CONFLICT ROLLBACK)")
            connection.run("INSERT INTO t VALUES (1)")
            assertFailsWith<SQLiteException> { connection.run("INSERT INTO t VALUES (1)") }
            assertFalse(connection.inTransaction(), "the failed insert ended it")
        }
    }

    @Test
    fun anOpenListSeesALaterWrite() = runTest {
        val db = inMemoryAppDatabase()
        val seen = Channel<Int>(Channel.UNLIMITED)
        val list = launch { db.archivedFileDao().observeAll().collect { seen.send(it.size) } }
        assertEquals(0, seen.receive())
        db.archivedFileDao().upsert(file)
        assertEquals(1, seen.receive())
        list.cancelAndJoin()
        db.close()
    }

    /** iOS and the browser update a known sensor with `@Upsert`, which reads the text of the conflict. */
    @Test
    fun anUpsertUpdatesTheRow() = runTest {
        val db = inMemoryAppDatabase()
        val device = KnownDevice("a", "Sensor", null, null, null, 1, null)
        db.knownDeviceDao().upsert(device)
        db.knownDeviceDao().upsert(device.copy(name = "Kitchen"))
        assertEquals(listOf("Kitchen"), db.knownDeviceDao().allByLastConnected().map { it.name })
        db.close()
    }
}

private fun crossOriginIsolated(): Boolean = js("globalThis.crossOriginIsolated === true")
