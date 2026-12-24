package space.opensensor.data.local.database

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseNotOpenException
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/** A database that cannot open is explained, keeps every byte, and opens on a later try of the same instance. */
class AppDatabaseGateTest {
    private val dir = newTempDir()
    private val path = "$dir/${AppDatabase.FILE_NAME}"
    private val open = ArrayList<AppDatabase>()

    @AfterTest
    fun cleanUp() {
        open.forEach { it.close() }
        deleteTempDir(dir)
    }

    private fun gate(freeBytes: Long = Long.MAX_VALUE): Pair<AppDatabase, DatabaseGate> {
        val db = fileAppDatabase(path).also { open += it }
        return db to databaseGate(db, path, { freeBytes }, log = {})
    }

    private suspend fun writeSensors(count: Int) = fileAppDatabase(path).run {
        repeat(count) { knownDeviceDao().upsert(KnownDevice(address = "sensor $it", name = "n".repeat(300), thing = null, deviceId = null, firmware = null, lastSeenEpochMs = 1L, lastConnectedEpochMs = null)) }
        close()
    }

    private fun sql(statement: String) = BundledSQLiteDriver().open(path).run {
        execSQL(statement)
        close()
    }

    private fun assertFailed(problem: DatabaseProblem, gate: DatabaseGate) = assertEquals<DatabaseState>(DatabaseState.Failed(problem), gate.state.value)

    @Test
    fun aNewerVersionIsNamedAndTheSameInstanceOpensLater() = runTest {
        writeSensors(1)
        sql("PRAGMA user_version = ${AppDatabase.VERSION + 1}")
        val before = fileBytes(path)
        val (db, gate) = gate(freeBytes = 0)

        assertFalse(gate.tryOpen())
        assertFalse(gate.tryOpen())
        assertFailed(DatabaseProblem.NEWER_VERSION, gate)
        assertContentEquals(before, fileBytes(path))

        sql("PRAGMA user_version = ${AppDatabase.VERSION}")
        assertTrue(gate.tryOpen())
        assertEquals(1, db.knownDeviceDao().observeAll().first().size)
    }

    @Test
    fun aFileThatIsNoDatabaseStaysAsItIs() = runTest {
        writeFile(path, ByteArray(8192) { 7 })
        val before = fileBytes(path)
        val (_, gate) = gate()
        assertFalse(gate.tryOpen())
        assertFalse(gate.tryOpen())
        assertFailed(DatabaseProblem.OTHER, gate)
        assertContentEquals(before, fileBytes(path))
    }

    @Test
    fun aDamagedPageClosesTheGateInsteadOfThrowing() = runTest {
        writeSensors(200)
        val bytes = fileBytes(path)
        // Every page after the schema, so the version still reads.
        val damaged = bytes.copyOf().also { it.fill(7, fromIndex = bytes.size / 2) }
        writeFile(path, damaged)
        val (_, gate) = gate()
        assertFalse(gate.tryOpen())
        assertFailed(DatabaseProblem.OTHER, gate)
        assertContentEquals(damaged, fileBytes(path))

        writeFile(path, bytes)
        assertTrue(gate.tryOpen())
    }

    @Test
    fun almostNoFreeSpaceIsAFullPhone() {
        val e = IllegalStateException("open failed")
        assertEquals(DatabaseProblem.STORAGE_FULL, problemOf(e, path) { 1024 })
        assertEquals(DatabaseProblem.OTHER, problemOf(e, path) { 1L shl 30 })
        assertEquals(DatabaseProblem.STORAGE_FULL, problemOf(IllegalStateException("Error code: 13, message: database or disk is full"), path) { 1L shl 30 })
        assertEquals(DatabaseProblem.OTHER, problemOf(IllegalStateException("Error code: 26, message: file is not a database"), path) { 0 })
    }

    /** Overwrites the first page of [table] and of each of its indexes. */
    private fun damage(table: String) {
        val pages = ArrayList<Long>()
        val connection = BundledSQLiteDriver().open(path)
        val size = connection.prepare("PRAGMA page_size").use { it.step(); it.getLong(0).toInt() }
        connection.prepare("SELECT rootpage FROM sqlite_master WHERE tbl_name = '$table' AND rootpage > 0").use { while (it.step()) pages += it.getLong(0) }
        connection.close()
        val bytes = fileBytes(path)
        for (page in pages) bytes.fill(7, ((page - 1) * size).toInt(), (page * size).toInt())
        writeFile(path, bytes)
    }

    @Test
    fun aSecondTryFindsDamageOutsideTheSmallTablesAndNeverCallsItAFullPhone() = runTest {
        writeSensors(1)
        damage("archived_file")
        val (db, gate) = gate(freeBytes = 1024)
        assertTrue(gate.tryOpen(), "the small tables still open")
        val read = backgroundScope.launch { gate.whileOpen(db.archivedFileDao().observeAll()).collect {} }
        gate.state.first { it is DatabaseState.Failed }
        assertFalse(gate.tryOpen(), "the whole file is checked after a failure")
        assertFailed(DatabaseProblem.OTHER, gate)
        read.cancel()
    }

    @Test
    fun aSuspendReadOfDamagedRowsClosesTheGate() = runTest {
        writeSensors(1)
        damage("archived_file")
        val (db, gate) = gate()
        val daos = GatedDaos(db, gate)
        assertEquals("sensor 0", daos.knownDevices.get("sensor 0")?.address)
        assertFails { daos.archivedFiles.forThing("thing") }
        assertFailed(DatabaseProblem.OTHER, gate)
        assertFailsWith<DatabaseNotOpenException> { daos.knownDevices.get("sensor 0") }
    }

    @Test
    fun anEmptiedFileIsDamageAndStaysEmpty() = runTest {
        writeFile(path, ByteArray(0))
        val db = fileAppDatabase(path).also { open += it }
        val gate = databaseGate(db, path, { 1024 }, log = {}, emptied = { fileBytes(path).isEmpty() })
        assertFalse(gate.tryOpen())
        assertFailsWith<DatabaseNotOpenException> { GatedDaos(db, gate).knownDevices.allByLastConnected() }
        assertFalse(gate.tryOpen())
        assertFailed(DatabaseProblem.OTHER, gate)
        assertEquals(0, fileBytes(path).size)
    }
}
