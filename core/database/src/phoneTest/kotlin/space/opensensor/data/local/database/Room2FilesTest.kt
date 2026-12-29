package space.opensensor.data.local.database

import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The database files of an app that still had Room 2 (`fixtures/room2`) open with every row. */
class Room2FilesTest {
    private val dir = newTempDir()
    private val path = "$dir/${AppDatabase.FILE_NAME}"

    @AfterTest
    fun cleanUp() = deleteTempDir(dir)

    private fun copy(folder: String, vararg parts: String) {
        for (part in parts) writeFile(path + part, fixtureBytes("room2/$folder/${AppDatabase.FILE_NAME}$part"))
    }

    private suspend fun <T> withDatabase(block: suspend (AppDatabase) -> T): T {
        val db = fileAppDatabase(path)
        try {
            return block(db)
        } finally {
            db.close()
        }
    }

    private fun raw(sql: String): String {
        val connection = BundledSQLiteDriver().open(path)
        try {
            return connection.prepare(sql).use { it.step(); it.getText(0) }
        } finally {
            connection.close()
        }
    }

    @Test
    fun aClosedFileOpensWithEveryRow() = runTest {
        copy("closed", "")

        assertEquals(Room2Rows.expected(Room2Rows.FIRST), withDatabase { Room2Rows.read(it) })
    }

    /** An update stops the app without a close, so its last rows are only in the write-ahead log. */
    @Test
    fun aFileOfAStoppedAppOpensWithTheRowsOfItsLog() = runTest {
        copy("stopped", "", "-wal", "-shm")

        assertEquals(Room2Rows.expected(Room2Rows.FIRST, Room2Rows.SECOND), withDatabase { Room2Rows.read(it) })
    }

    /** Shows that the test above reads the log, and not rows the main file held anyway. */
    @Test
    fun theMainFileAloneHoldsOnlyTheFirstSession() = runTest {
        copy("stopped", "")

        assertEquals(Room2Rows.expected(Room2Rows.FIRST), withDatabase { Room2Rows.read(it) })
    }

    @Test
    fun theFileTakesNewRowsAndKeepsThemWithTheOldOnes() = runTest {
        copy("closed", "")
        withDatabase { Room2Rows.write(it, Room2Rows.SECOND) }

        assertEquals(Room2Rows.expected(Room2Rows.FIRST, Room2Rows.SECOND), withDatabase { Room2Rows.read(it) })
    }

    /** The gate every reader of both apps waits for. */
    @Test
    fun theGateOpens() = runTest {
        copy("stopped", "", "-wal", "-shm")

        withDatabase { db ->
            assertTrue(databaseGate(db, path, { Long.MAX_VALUE }, log = {}).tryOpen())
        }
    }

    /** The files hold the invented rows and no other one, in any table. */
    @Test
    fun noTableHoldsARowThatIsNotInvented() = runTest {
        suspend fun check(expected: Map<String, List<Any?>>) {
            val own = raw("SELECT group_concat(name) FROM sqlite_master WHERE type = 'table' AND name NOT LIKE 'sqlite_%' AND name != 'room_master_table'").split(",")
            val tables = expected - "tokens"
            assertEquals(tables.keys, own.toSet())
            for ((table, rows) in tables) assertEquals("${rows.size}", raw("SELECT count(*) FROM $table"), table)
        }
        copy("closed", "")
        check(Room2Rows.expected(Room2Rows.FIRST))
        copy("stopped", "", "-wal", "-shm")
        check(Room2Rows.expected(Room2Rows.FIRST, Room2Rows.SECOND))
    }

    /** The same tables and identity hash, so the step to version 9 is the only change. That Room 2 opens the file again is not tested here. */
    @Test
    fun openingChangesNoTableAndNoIdentityHash() = runTest {
        val tables = "SELECT group_concat(sql, char(10)) FROM (SELECT sql FROM sqlite_master WHERE sql IS NOT NULL ORDER BY name)"
        val facts = listOf(tables, "SELECT identity_hash FROM room_master_table WHERE id = 42", "PRAGMA journal_mode", "PRAGMA integrity_check")
        copy("closed", "")
        val before = facts.map(::raw)

        withDatabase { Room2Rows.write(it, Room2Rows.SECOND) }

        assertEquals(before, facts.map(::raw))
        assertEquals("${AppDatabase.VERSION}", raw("PRAGMA user_version"))
        assertEquals("ok", before.last())
    }
}
