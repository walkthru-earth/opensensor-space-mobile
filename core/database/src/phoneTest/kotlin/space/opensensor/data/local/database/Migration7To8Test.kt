package space.opensensor.data.local.database

import androidx.sqlite.SQLiteConnection
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.execSQL
import kotlinx.coroutines.test.runTest
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFails
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Database files of versions 1 to 8, written as those versions wrote them, opened by the app
 * ([Migration7To8], [Migration8To9]). Every row stays, the sensor module records a person typed or scanned included,
 * since no board and no file can give those back. Only a LAN token that is not ciphertext goes, and every row
 * indexed without error waits for its index again.
 */
class Migration7To8Test {
    private val dir = newTempDir()
    private val path = "$dir/${AppDatabase.FILE_NAME}"

    @AfterTest
    fun cleanUp() = deleteTempDir(dir)

    private suspend fun <T> raw(block: suspend (SQLiteConnection) -> T): T {
        val connection = BundledSQLiteDriver().open(path)
        try {
            return block(connection)
        } finally {
            connection.close()
        }
    }

    /** Each row of [table] as column name to value text, in rowid or key order. */
    private fun SQLiteConnection.rows(table: String): List<Map<String, String?>> = prepare("SELECT * FROM `$table` ORDER BY 1, 2").use { s ->
        val out = ArrayList<Map<String, String?>>()
        while (s.step()) out += (0 until s.getColumnCount()).associate { s.getColumnName(it) to if (s.isNull(it)) null else s.getText(it) }
        out
    }

    private fun SQLiteConnection.version(): Long = prepare("PRAGMA user_version").use { it.step(); it.getLong(0) }

    /** Opens the file as the app does, so every step to the current version runs, and closes it. */
    private suspend fun openOnce() {
        val db = fileAppDatabase(path)
        try {
            db.knownDeviceDao().allByLastConnected()
        } finally {
            db.close()
        }
    }

    private fun SQLiteConnection.device(address: String, token: String?, port: Int?) = execSQL(
        "INSERT INTO known_device (address, name, thing, deviceId, firmware, lastSeenEpochMs, lastConnectedEpochMs, lanToken, lanPort, autoSync, companionAssociationId) " +
            "VALUES ('$address', 'OS-$address', 'thing-a', 'aa0000000001', '1.0', 10, 9, ${token?.let { "'$it'" }}, $port, 1, 7)",
    )

    /** One module replaced and one still fitted. */
    private fun SQLiteConnection.stickers() {
        val columns = "(address, thing, deviceId, vendor, model, serial, batch, startedAtEpochMs, endedAtEpochMs, source)"
        execSQL("INSERT INTO sensor_installation $columns VALUES ('a', 'thing-a', 'dev', 'Plantower', 'PMS5003T', 'old-serial', 'b1', 100, 200, 'barcode')")
        execSQL("INSERT INTO sensor_installation $columns VALUES ('a', 'thing-a', 'dev', 'Plantower', 'PMS5003T', 'new-serial', NULL, 200, NULL, 'manual')")
    }

    private suspend fun writeVersion7() = raw { c ->
        V7_SCHEMA.forEach { c.execSQL(it) }
        c.device("a", PLAINTEXT, 47390)
        c.device("b", CIPHERTEXT, 47391)
        // No token, and a port left from an older one. Neither is a token, so neither changes.
        c.device("c", null, 47392)
        c.device("d", null, null)
        c.stickers()
        c.execSQL("INSERT INTO thing_epoch VALUES ('a', 'thing-old', NULL, 1, 0)")
        c.execSQL("INSERT INTO thing_epoch VALUES ('a', 'thing-a', 'dev', 5, 1)")
        c.execSQL(
            "INSERT INTO archived_file (thing, name, bytes, crc32, sha256, syncedAtEpochMs, sourceDevice, indexedAtEpochMs, rows, rowGroups, bootId, purpose, utcRows, " +
                "firstUtcNs, lastUtcNs, firstMonoUs, lastMonoUs, firstSeq, lastSeq, dictionarySha256, templateSha256, uploadedAtEpochMs) " +
                "VALUES ('thing-a', 'day=01/data.parquet', 10, 4294967295, 'ab', 5, 'dev', 6, 90, 2, 'boot', 'telemetry', 90, 1, 2, 3, 4, 5, 6, 'dict', 'desc', 8)",
        )
        c.execSQL(
            "INSERT INTO archived_file (thing, name, bytes, crc32, sha256, syncedAtEpochMs, sourceDevice, indexedAtEpochMs, indexError) " +
                "VALUES ('thing-a', 'day=02/data.parquet', 11, 2, 'cd', 5, 'dev', 6, 'not parquet')",
        )
        c.execSQL(
            "INSERT INTO metric_bucket (thing, metricId, resolution, startEpochS, rows, validRows, estimatedRows, mean, min, max, sampleIntervalMs) " +
                "VALUES ('thing-a', 'pm25', 3600, 7200, 360, 350, 0, 1.5, 1.0, 2.0, 10000)",
        )
        c.execSQL("INSERT INTO derived_day (thing, epochDay, sourceSignature, sourceFiles, rows, builtAtEpochMs, dailyFile) VALUES ('thing-a', 1, 'sig', 2, 90, 3, 'day=1.parquet')")
        c.execSQL("INSERT INTO pruned_file VALUES ('thing-a', 'day=03/data.parquet', 20, 2, 9)")
        c.execSQL("INSERT INTO list_cursor VALUES ('thing-a', X'2A000000', 7, 3)")
        c.execSQL("INSERT INTO thing_source VALUES ('thing-a', 'opensensor-board', 1, '{}')")
        c.execSQL("INSERT INTO thing_place VALUES ('thing-a', '8828308281fffff', 42, 1)")
        c.execSQL("PRAGMA user_version = 7")
    }

    @Test
    fun everyRowOfEveryTableStaysAndOnlyThePlaintextTokenGoes() = runTest {
        writeVersion7()
        val before = raw { c -> TABLES.associateWith { c.rows(it) } }
        for ((table, rows) in before) assertTrue(rows.isNotEmpty(), "$table has a row to keep")

        openOnce()

        val after = raw { c -> TABLES.associateWith { c.rows(it) } }
        val expected = before.mapValues { (table, rows) ->
            rows.map { row ->
                when {
                    table == "known_device" && row["lanToken"] == PLAINTEXT -> row + mapOf("lanToken" to null, "lanPort" to null)
                    // Its span and its digests stay, so its days do too until the footer was read again.
                    table == "archived_file" && row["indexError"] == null -> row + ("indexedAtEpochMs" to null)
                    else -> row
                }
            }
        }
        for (table in TABLES) assertEquals(expected.getValue(table), after.getValue(table), table)
        assertEquals(CIPHERTEXT, after.getValue("known_device").single { it["address"] == "b" }["lanToken"])
        assertEquals(CURRENT, raw { it.version() })
    }

    @Test
    fun noByteOfThePlaintextTokenIsLeftInTheFile() = runTest {
        writeVersion7()
        assertTrue(fileBytes(path).decodeToString().contains(PLAINTEXT))

        openOnce()

        val left = fileBytes(path).decodeToString()
        assertFalse(left.contains(PLAINTEXT), "the freed bytes are overwritten")
        assertTrue(left.contains(CIPHERTEXT))
    }

    /** The bundled SQLite may start with this setting on, so the byte test above cannot show that the step sets it. */
    @Test
    fun theStepTurnsOnOverwritingOfFreedBytes() = runTest {
        writeVersion7()

        val setting = raw { c ->
            c.execSQL("PRAGMA secure_delete = OFF")
            Migration7To8.migrate(c)
            c.prepare("PRAGMA secure_delete").use { it.step(); it.getLong(0) }
        }

        assertEquals(1L, setting)
    }

    @Test
    fun aSecondStartChangesNothing() = runTest {
        writeVersion7()
        openOnce()
        val first = raw { c -> TABLES.associateWith { c.rows(it) } }

        openOnce()

        assertEquals(first, raw { c -> TABLES.associateWith { c.rows(it) } })
    }

    /** The file as version [version] left it, from the version 1 tables and the steps after them. */
    private suspend fun writeVersion(version: Int) = raw { c ->
        ThingSourceMigrationTest.V2_SCHEMA.filter { version >= 2 || "list_cursor" !in it }.forEach { c.execSQL(it) }
        c.device("a", PLAINTEXT, 47390)
        c.device("b", CIPHERTEXT, 47391)
        c.stickers()
        if (version >= 3) Migration2To3.migrate(c)
        if (version >= 4) c.execSQL("CREATE TABLE IF NOT EXISTS `thing_place` (`thing_uuid` TEXT NOT NULL, `cell` TEXT NOT NULL, `updated_epoch_ms` INTEGER NOT NULL, PRIMARY KEY(`thing_uuid`))")
        if (version >= 5) Migration4To5.migrate(c)
        if (version >= 6) {
            c.execSQL("ALTER TABLE `archived_file` ADD COLUMN `uploadedAtEpochMs` INTEGER")
            c.execSQL("CREATE INDEX IF NOT EXISTS `index_archived_file_thing_sha256` ON `archived_file` (`thing`, `sha256`)")
        }
        if (version >= 7) c.execSQL("ALTER TABLE `thing_place` ADD COLUMN `moving` INTEGER NOT NULL DEFAULT 0")
        if (version >= 8) Migration7To8.migrate(c)
        c.execSQL("PRAGMA user_version = $version")
    }

    @Test
    fun everyOlderVersionKeepsItsSensorsAndModuleRecords() = runTest {
        for (version in 1..8) {
            deleteTempDir(path)
            writeVersion(version)
            val stickers = raw { it.rows("sensor_installation") }

            openOnce()

            raw { c ->
                assertEquals(2, stickers.size)
                assertEquals(stickers, c.rows("sensor_installation"), "module records from version $version")
                assertEquals(listOf(null, CIPHERTEXT), c.rows("known_device").map { it["lanToken"] }, "tokens from version $version")
                assertEquals(CURRENT, c.version())
            }
        }
    }

    /** The step to version 7 runs first. The one to 8 then fails, which takes the first one back too. */
    @Test
    fun aStepThatFailsLeavesTheFileAsItWasAndTheNextStartFinishes() = runTest {
        writeVersion(6)
        raw { it.execSQL("CREATE TRIGGER stop BEFORE UPDATE ON known_device BEGIN SELECT RAISE(ABORT, 'stopped here'); END") }
        suspend fun everything() = raw { c -> (TABLES + "sqlite_master").associateWith { c.rows(it) } }
        val before = everything()

        assertFails { openOnce() }

        assertEquals(6L, raw { it.version() })
        assertEquals(before, everything())

        // The same file opens without the trigger, so nothing else had stopped it.
        raw { it.execSQL("DROP TRIGGER stop") }
        openOnce()
        assertEquals(CURRENT, raw { it.version() })
        assertEquals(before["sensor_installation"], everything()["sensor_installation"])
    }

    /** No fallback wipes the tables, so a version with no step to the current one fails and keeps its rows. */
    @Test
    fun aVersionWithNoStepFailsAndKeepsItsRows() = runTest {
        writeVersion7()
        val before = raw { c -> c.execSQL("PRAGMA user_version = 999"); c.rows("sensor_installation") }

        assertFails { openOnce() }

        assertEquals(before, raw { it.rows("sensor_installation") })
        assertEquals(999L, raw { it.version() })
    }

    private companion object {
        const val CURRENT = 9L
        val PLAINTEXT = "ab".repeat(32)
        const val CIPHERTEXT = "enc1:aXY=:Y2lwaGVydGV4dA=="
        val TABLES = listOf(
            "known_device", "archived_file", "metric_bucket", "derived_day", "thing_epoch",
            "sensor_installation", "pruned_file", "list_cursor", "thing_source", "thing_place",
        )

        /** The version 7 tables, from `schemas/.../7.json`, as Room created them. */
        val V7_SCHEMA = listOf(
            "CREATE TABLE IF NOT EXISTS `known_device` (`address` TEXT NOT NULL, `name` TEXT, `thing` TEXT, `deviceId` TEXT, `firmware` TEXT, `lastSeenEpochMs` INTEGER NOT NULL, `lastConnectedEpochMs` INTEGER, `lanToken` TEXT, `lanPort` INTEGER, `autoSync` INTEGER NOT NULL, `companionAssociationId` INTEGER, PRIMARY KEY(`address`))",
            "CREATE TABLE IF NOT EXISTS `archived_file` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `thing` TEXT NOT NULL, `name` TEXT NOT NULL, `bytes` INTEGER NOT NULL, `crc32` INTEGER NOT NULL, `sha256` TEXT NOT NULL, `syncedAtEpochMs` INTEGER NOT NULL, `sourceDevice` TEXT NOT NULL, `indexedAtEpochMs` INTEGER, `indexError` TEXT, `rows` INTEGER, `rowGroups` INTEGER, `bootId` TEXT, `purpose` TEXT, `utcRows` INTEGER, `firstUtcNs` INTEGER, `lastUtcNs` INTEGER, `firstMonoUs` INTEGER, `lastMonoUs` INTEGER, `firstSeq` INTEGER, `lastSeq` INTEGER, `estFirstUtcNs` INTEGER, `estLastUtcNs` INTEGER, `estAnchorFile` TEXT, `dictionarySha256` TEXT, `templateSha256` TEXT, `uploadedAtEpochMs` INTEGER)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_archived_file_thing_name` ON `archived_file` (`thing`, `name`)",
            "CREATE INDEX IF NOT EXISTS `index_archived_file_thing_sha256` ON `archived_file` (`thing`, `sha256`)",
            "CREATE INDEX IF NOT EXISTS `index_archived_file_templateSha256` ON `archived_file` (`templateSha256`)",
            "CREATE INDEX IF NOT EXISTS `index_archived_file_dictionarySha256` ON `archived_file` (`dictionarySha256`)",
            "CREATE TABLE IF NOT EXISTS `metric_bucket` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `thing` TEXT NOT NULL, `metricId` TEXT NOT NULL, `resolution` INTEGER NOT NULL, `startEpochS` INTEGER NOT NULL, `rows` INTEGER NOT NULL, `validRows` INTEGER NOT NULL, `estimatedRows` INTEGER NOT NULL, `mean` REAL NOT NULL, `min` REAL NOT NULL, `max` REAL NOT NULL, `sampleIntervalMs` INTEGER NOT NULL)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_metric_bucket_thing_metricId_resolution_startEpochS` ON `metric_bucket` (`thing`, `metricId`, `resolution`, `startEpochS`)",
            "CREATE TABLE IF NOT EXISTS `derived_day` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `thing` TEXT NOT NULL, `epochDay` INTEGER NOT NULL, `sourceSignature` TEXT NOT NULL, `sourceFiles` INTEGER NOT NULL, `rows` INTEGER NOT NULL, `builtAtEpochMs` INTEGER NOT NULL, `dailyFile` TEXT)",
            "CREATE UNIQUE INDEX IF NOT EXISTS `index_derived_day_thing_epochDay` ON `derived_day` (`thing`, `epochDay`)",
            "CREATE TABLE IF NOT EXISTS `thing_epoch` (`address` TEXT NOT NULL, `thing` TEXT NOT NULL, `deviceId` TEXT, `firstSeenEpochMs` INTEGER NOT NULL, `observedFromAuthenticatedBle` INTEGER NOT NULL, PRIMARY KEY(`address`, `thing`))",
            "CREATE TABLE IF NOT EXISTS `sensor_installation` (`id` INTEGER PRIMARY KEY AUTOINCREMENT NOT NULL, `address` TEXT NOT NULL, `thing` TEXT NOT NULL, `deviceId` TEXT, `vendor` TEXT NOT NULL, `model` TEXT NOT NULL, `serial` TEXT, `batch` TEXT, `startedAtEpochMs` INTEGER NOT NULL, `endedAtEpochMs` INTEGER, `source` TEXT NOT NULL)",
            "CREATE INDEX IF NOT EXISTS `index_sensor_installation_address` ON `sensor_installation` (`address`)",
            "CREATE INDEX IF NOT EXISTS `index_sensor_installation_thing` ON `sensor_installation` (`thing`)",
            "CREATE TABLE IF NOT EXISTS `pruned_file` (`thing` TEXT NOT NULL, `name` TEXT NOT NULL, `bytes` INTEGER NOT NULL, `crc32` INTEGER NOT NULL, `prunedAtEpochMs` INTEGER NOT NULL, PRIMARY KEY(`thing`, `name`))",
            "CREATE TABLE IF NOT EXISTS `list_cursor` (`thing` TEXT NOT NULL, `cursor` BLOB NOT NULL, `wholeAtEpochMs` INTEGER NOT NULL, `sinceWhole` INTEGER NOT NULL, PRIMARY KEY(`thing`))",
            "CREATE TABLE IF NOT EXISTS `thing_source` (`thing_uuid` TEXT NOT NULL, `kind` TEXT NOT NULL, `kind_version` INTEGER NOT NULL, `config_json` TEXT NOT NULL, PRIMARY KEY(`thing_uuid`))",
            "CREATE TABLE IF NOT EXISTS `thing_place` (`thing_uuid` TEXT NOT NULL, `cell` TEXT NOT NULL, `updated_epoch_ms` INTEGER NOT NULL, `moving` INTEGER NOT NULL DEFAULT 0, PRIMARY KEY(`thing_uuid`))",
            "CREATE TABLE IF NOT EXISTS room_master_table (id INTEGER PRIMARY KEY,identity_hash TEXT)",
            "INSERT OR REPLACE INTO room_master_table (id,identity_hash) VALUES(42, '29600e421f21a1ca0657d5217b84383b')",
        )
    }
}
