@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package space.opensensor.data.local.database

import androidx.room3.useReaderConnection
import androidx.room3.withWriteTransaction
import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.awaitCancellation
import kotlinx.coroutines.cancelAndJoin
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.yield
import space.opensensor.storage.DatabaseFailure
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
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

    private val other = file.copy(name = "day=02/data.parquet", sha256 = "b")

    private val kept = mutableListOf<SqliteWorker>()

    /** Stopped after the test also when it fails, or its files stay busy for the next one. */
    private fun kept(worker: SqliteWorker) = worker.also { kept += it }

    @AfterTest
    fun stopWorkers() = kept.forEach { it.stop() }

    /** A tab whose worker has [fault], see `faults.mjs`. */
    private suspend fun <T> faulty(fault: String, silenceMs: Int = 60_000, block: suspend (WebSqliteDriver, SqliteWorker) -> T): T {
        val worker = SqliteWorker(silenceMs, loadMs = silenceMs) { faultyWorker(fault) }
        try {
            return block(WebSqliteDriver(worker), worker)
        } finally {
            worker.stop()
        }
    }

    private suspend fun rows(db: AppDatabase) = db.archivedFileDao().observeAll().first().map { it.name }

    /** Leaves a database with [file] in it and no tab. */
    private suspend fun oneSavedRow() = tab { driver ->
        empty(driver)
        openAppDatabase(driver).archivedFileDao().upsert(file)
    }

    private suspend fun savedRows() = tab { driver -> whenFree { rows(openAppDatabase(driver)) } }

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

    /** The default of the package deletes the whole folder when one file does not open at the start. */
    @Test
    fun aFileThatDoesNotOpenAtTheStartLosesNoRow() = runTest {
        oneSavedRow()
        var failed = 0
        // The probe of the package and each file, opened first to look at its header and then by the pool.
        for (nth in 1..13) {
            faulty("handle $nth") { driver, _ ->
                val e = assertFailsWith<SQLiteException>("handle $nth") { driver.open(WEB_DATABASE_PATH) }
                assertFalse(mayBeSaved(e))
                failed++
                assertEquals(listOf(file.name), rows(openAppDatabase(driver)), "the next try in the same worker, handle $nth")
            }
            assertEquals(listOf(file.name), savedRows(), "the next tab, handle $nth")
        }
        assertEquals(13, failed)
    }

    @Test
    fun aBusyOpenLosesNoRow() = runTest {
        oneSavedRow()
        tab { first ->
            val db = whenFree { openAppDatabase(first).also { rows(it) } }
            tab { second -> assertEquals(DatabaseFailure.BUSY, failureOf(assertFailsWith<SQLiteException> { second.open(WEB_DATABASE_PATH) })) }
            db.archivedFileDao().upsert(other)
            assertEquals(listOf(file.name, other.name), rows(db).sorted())
        }
        assertEquals(listOf(file.name, other.name), savedRows().sorted())
    }

    /** The pool empties a file with a damaged header, and the app would go on with a new and empty database. */
    @Test
    fun aFileThatLostItsNameIsRefusedAndNotEmptied() = runTest {
        oneSavedRow()
        for (fault in listOf("no name", "other name", "delete flag")) {
            faulty(fault) { driver, _ ->
                val e = assertFailsWith<SQLiteException>(fault) { driver.open(WEB_DATABASE_PATH) }
                assertEquals(DatabaseFailure.DAMAGE, failureOf(e), fault)
                assertNull(driver.storedVersion(WEB_DATABASE_PATH), "asking for the version empties nothing either")
            }
            faulty("repair") { driver, _ -> assertEquals(listOf(file.name), rows(openAppDatabase(driver)), fault) }
        }
    }

    @Test
    fun aFirstStartCutShortStillGetsAllItsFiles() = runTest {
        faulty("wipe") { driver, _ -> assertFailsWith<SQLiteException> { driver.open(WEB_DATABASE_PATH) } }
        tab { driver ->
            val db = openAppDatabase(driver)
            db.archivedFileDao().upsert(file)
            assertEquals(listOf(file.name), rows(db))
        }
    }

    @Test
    fun aFullStorageIsSaidAsOnThePhonesAndTheRowsStay() = runTest {
        for (fault in listOf("full", "short")) {
            oneSavedRow()
            faulty(fault) { driver, _ ->
                val db = whenFree { openAppDatabase(driver).also { rows(it) } }
                val e = assertFails { db.archivedFileDao().upsert(other.copy(indexError = "x".repeat(2_000_000))) }
                assertTrue(isDiskFull(e), "$fault ${e.message}")
                assertFalse(mayBeSaved(e))
                assertEquals(listOf(file.name), rows(db), fault)
                db.archivedFileDao().upsert(other)
                assertEquals(listOf(file.name, other.name), rows(db).sorted(), "a small write still fits, $fault")
            }
        }
    }

    /** Room keeps its one connection for ever, so the connection itself has to come back. */
    @Test
    fun theGateOpensAgainAfterTheWorkerIsLost() = runTest {
        oneSavedRow()
        val worker = kept(SqliteWorker())
        val db = openAppDatabase(WebSqliteDriver(worker))
        val gate = databaseGate(db, { DatabaseProblem.OTHER }, {})
        assertTrue(gate.tryOpen())
        val seen = Channel<List<String>>(Channel.UNLIMITED)
        val list = launch { db.archivedFileDao().observeAll().collect { files -> seen.send(files.map { it.name }) } }
        assertEquals(listOf(file.name), seen.receive())

        worker.stop()

        assertEquals(listOf(file.name), gate.read { db.archivedFileDao().things().let { rows(db) } })
        db.archivedFileDao().upsert(other)
        assertEquals(listOf(file.name, other.name), seen.receive().sorted(), "an open list still hears of a write")
        list.cancelAndJoin()
    }

    @Test
    fun aWorkerThatDoesNotStartIsReplacedByTheNextOpen() = runTest {
        oneSavedRow()
        var starts = 0
        val worker = kept(SqliteWorker { if (starts++ == 0) missingWorker() else faultyWorker("none") })
        val db = openAppDatabase(WebSqliteDriver(worker))
        assertFails { rows(db) }
        assertEquals(listOf(file.name), rows(db))
        assertEquals(2, starts)
    }

    /** On the new worker each statement left of the transaction would be saved alone. */
    @Test
    fun nothingOfALostTransactionIsSaved() = runTest {
        oneSavedRow()
        val worker = kept(SqliteWorker())
        val db = openAppDatabase(WebSqliteDriver(worker))
        val e = assertFails {
            db.withWriteTransaction {
                db.archivedFileDao().upsert(other)
                worker.stop()
                // A caller that goes on after an error does not get further.
                assertFails { db.archivedFileDao().upsert(other.copy(name = "after the loss")) }
                assertFails { db.archivedFileDao().upsert(other.copy(name = "and again")) }
            }
        }
        assertFalse(mayBeSaved(e), "nothing was, and that is certain")
        assertEquals(listOf(file.name), rows(db))
    }

    /** The worker saves the row and never answers. The caller must not hear that nothing was saved. */
    @Test
    fun aCommitWithNoAnswerEndsAndIsNotCalledFailed() = runTest {
        oneSavedRow()
        var starts = 0
        val worker = kept(SqliteWorker(silenceMs = 1_000) { faultyWorker(if (starts++ == 0) "silent commit" else "none") })
        val db = openAppDatabase(WebSqliteDriver(worker))
        val e = assertFails { db.archivedFileDao().upsert(other) }
        assertTrue(mayBeSaved(e), e.message)
        assertFalse(isDiskFull(e))
        assertEquals(listOf(file.name, other.name), rows(db).sorted(), "it was saved, and the next read shows it")
    }

    @Test
    fun aWorkerThatNeverAnswersIsGivenUp() = runTest {
        oneSavedRow()
        faulty("silent", silenceMs = 300) { driver, _ ->
            val e = assertFailsWith<SQLiteException> { driver.open(WEB_DATABASE_PATH) }
            assertFalse(mayBeSaved(e))
            assertEquals(DatabaseFailure.OTHER, failureOf(e), "silence is no damage")
        }
        assertEquals(listOf(file.name), savedRows())
    }

    /** Only a missing file is a matter of the line. "Check your internet" helps nobody whose browser has no memory left. */
    @Test
    fun aCrashOrNoMemoryIsNoFailedDownload() = runTest {
        suspend fun messageOf(silenceMs: Int = 60_000, loadMs: Int = 60_000, start: () -> JsWorker): String {
            val worker = kept(SqliteWorker(silenceMs, loadMs, start = start))
            return assertFailsWith<SQLiteException> { WebSqliteDriver(worker).open(WEB_DATABASE_PATH) }.message.orEmpty().also { worker.stop() }
        }
        assertTrue(NOT_LOADED in messageOf { missingWorker() })
        assertTrue(NOT_LOADED in messageOf { faultyWorker("no download") })
        assertTrue(NOT_LOADED in messageOf(loadMs = 300) { faultyWorker("silent") }, "nothing arrived in time")
        for (fault in listOf("crash", "no memory", "no memory for the code")) assertFalse(NOT_LOADED in messageOf { faultyWorker(fault) }, fault)
        assertFalse(NOT_LOADED in messageOf(silenceMs = 1_000) { faultyWorker("silent open") }, "silent after the program arrived")
    }

    /** On a slow line the download of SQLite takes longer than any statement may. */
    @Test
    fun aSlowDownloadIsWaitedFor() = runTest {
        oneSavedRow()
        val worker = kept(SqliteWorker(silenceMs = 400) { faultyWorker("slow start") })
        assertEquals(listOf(file.name), rows(openAppDatabase(WebSqliteDriver(worker))))
    }

    @Test
    fun callersThatComeTogetherShareOneWorker() = runTest {
        var starts = 0
        val worker = kept(SqliteWorker(before = { yield() }) { starts++; faultyWorker("none") })
        assertEquals(1, List(3) { async { worker.line() } }.awaitAll().toSet().size)
        assertEquals(1, starts)
    }

    /** The lock can go between the answer that it is ours and the start. */
    @Test
    fun aWorkerStartsOnlyWhileTheLockIsOurs() = runTest {
        var asked = 0
        val askedAtStart = ArrayList<Int>()
        val worker = kept(SqliteWorker(before = { asked++; yield() }, mayStart = { asked == 3 }) { askedAtStart += asked; faultyWorker("none") })
        worker.line()
        assertEquals(listOf(3), askedAtStart)
    }

    /** The new worker counts its statements from one again, so the old number names another statement there. */
    @Test
    fun aStatementOfALostWorkerRunsNothing() = runTest {
        oneSavedRow()
        val worker = kept(SqliteWorker())
        val connection = whenFree { WebSqliteDriver(worker).open(WEB_DATABASE_PATH) }
        val old = List(4) { connection.prepare("SELECT 1") }
        worker.stop()
        val version = connection.prepare("PRAGMA user_version")
        assertTrue(version.step())
        repeat(3) { connection.prepare("DELETE FROM archived_file") }
        old.forEach { assertFailsWith<SQLiteException> { it.step() } }
        assertEquals(1, connection.prepare("SELECT 1 FROM archived_file").run { if (step()) 1 else 0 })
    }

    /** Runs [each] before every statement goes to [driver]. */
    private class Watched(private val driver: SQLiteDriver, private val each: (String) -> Unit) : SQLiteDriver {
        override suspend fun open(fileName: String): SQLiteConnection {
            val connection = driver.open(fileName)
            return object : SQLiteConnection by connection {
                override suspend fun prepare(sql: String) = connection.also { each(sql) }.prepare(sql)
            }
        }
    }

    @Test
    fun theTriggersAreTheOnesOfRoom() = runTest {
        val ran = ArrayList<String>()
        val db = openAppDatabase(Watched(WebSqliteDriver(kept(SqliteWorker()))) { ran += it })
        val tables = watchTables().mapNotNull { Regex("ON `(\\w+)`").find(it)?.groupValues?.get(1) }.distinct()
        whenFree { db.invalidationTracker.createFlow(*tables.toTypedArray()).first() }
        assertEquals(watchTables(), ran.filter { "room_table_modification_log" in it && (it.startsWith("INSERT") || it.startsWith("CREATE TEMP TRIGGER")) }.takeLast(watchTables().size))
    }

    /** Read from the database, so a new table that is missing in the list fails here. */
    @Test
    fun everyTableIsWatchedAndNamesItsSensor() = runTest {
        val db = inMemoryAppDatabase()
        val tables = LinkedHashMap<String, String>()
        db.useReaderConnection { connection ->
            val names = connection.usePrepared("SELECT name FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name NOT LIKE 'room_%'") { buildList { while (it.step()) add(it.getText(0)) } }
            for (name in names) {
                val columns = connection.usePrepared("SELECT name FROM pragma_table_info('$name')") { buildList { while (it.step()) add(it.getText(0)) } }
                tables[name] = columns.singleOrNull { it == "thing" || it == "thing_uuid" }.orEmpty()
            }
        }
        db.close()
        assertEquals(tables.toList().sortedBy { it.first }, TABLES.toList().sortedBy { it.first })
    }

    /** Room takes the table for watched before the trigger is there, and never makes it again. */
    @Test
    fun aListWhoseWorkerWasLostAtItsStartHearsOfWrites() = runTest {
        oneSavedRow()
        var starts = 0
        val worker = kept(SqliteWorker { faultyWorker(if (starts++ == 0) "lost trigger" else "none") })
        val db = openAppDatabase(WebSqliteDriver(worker))
        val gate = databaseGate(db, { DatabaseProblem.OTHER }, {})
        val seen = Channel<List<String>>(Channel.UNLIMITED)
        val list = launch { gate.whileOpen(db.archivedFileDao().observeAll()).collect { files -> seen.send(files.map { it.name }) } }
        gate.state.first { it is DatabaseState.Failed }
        assertTrue(gate.tryOpen())
        assertEquals(listOf(file.name), seen.receive())
        db.archivedFileDao().upsert(other)
        assertEquals(listOf(file.name, other.name), seen.receive().sorted())
        assertEquals(2, starts)
        list.cancelAndJoin()
    }

    /** Another tab with a newer app had the file while this one had no worker. */
    @Test
    fun aConnectionDoesNotComeBackToANewerFile() = runTest {
        oneSavedRow()
        val worker = kept(SqliteWorker())
        val db = openAppDatabase(WebSqliteDriver(worker))
        assertEquals(listOf(file.name), rows(db))
        worker.stop()
        tab { newer -> whenFree { newer.open(WEB_DATABASE_PATH) }.run("PRAGMA user_version = 99") }
        assertFails { db.archivedFileDao().upsert(other) }
        worker.stop()
        tab { newer -> whenFree { newer.open(WEB_DATABASE_PATH) }.run("PRAGMA user_version = ${AppDatabase.VERSION}") }
        assertEquals(listOf(file.name), savedRows())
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

internal fun faultyWorker(fault: String): JsWorker = js("""new Worker(new URL("./faulty-sqlite-worker.mjs", import.meta.url), { type: "module", name: fault })""")

/** A worker whose file the server does not have, as after an update of the page. */
internal fun missingWorker(): JsWorker = js("""new Worker("/no-such-worker.mjs", { type: "module" })""")

private fun crossOriginIsolated(): Boolean = js("globalThis.crossOriginIsolated === true")
