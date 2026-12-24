package space.opensensor.data.local.database

import androidx.room.useReaderConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseProblem

/**
 * The [DatabaseGate] of [database], whose file is at [path]. Room opens the same instance again after a
 * failure, so every DAO taken from it works once a later try succeeds. [prepare] runs before each try.
 * [freeBytes] is what the volume has left. [emptied] is true when the file has no bytes although this
 * phone had a database, which SQLite would silently open as a new one. [alsoFails] names other errors
 * that mean the rows are not ready.
 */
fun databaseGate(
    database: AppDatabase,
    path: String,
    freeBytes: () -> Long,
    log: (String) -> Unit,
    prepare: () -> Unit = {},
    emptied: () -> Boolean = { false },
    alsoFails: (Throwable) -> Boolean = { false },
): DatabaseGate = DatabaseGate(
    open = { wholeFile ->
        withContext(Dispatchers.IO) {
            prepare()
            if (emptied()) throw DatabaseDamagedException()
        }
        database.readOnce(wholeFile)
    },
    problemOf = { e -> withContext(Dispatchers.IO) { problemOf(e, path, freeBytes) } },
    isDatabaseError = { e -> generateSequence(e) { it.cause }.take(CAUSES).any { it is SQLiteException || alsoFails(it) } },
    log = log,
)

/** The app's own checks found damage, where SQLite gave no error code. */
internal class DatabaseDamagedException : IllegalStateException("the database is damaged")

/** Opens the database and reads the small tables nothing can rebuild. [wholeFile] also checks every page. */
private suspend fun AppDatabase.readOnce(wholeFile: Boolean) = useReaderConnection { connection ->
    for (table in listOf("known_device", "thing_epoch", "thing_place", "sensor_installation")) {
        connection.usePrepared("SELECT * FROM $table") { while (it.step()) Unit }
    }
    if (wholeFile) {
        connection.usePrepared("PRAGMA quick_check(1)") { if (!it.step() || it.getText(0) != "ok") throw DatabaseDamagedException() }
    }
}

/**
 * A full disk by SQLite's own code, or by a volume with less than [NEARLY_FULL_BYTES] left when nothing
 * found damage. The code is only in the message. A newer file is recognised by its stored version.
 */
internal fun problemOf(e: Throwable, path: String, freeBytes: () -> Long): DatabaseProblem {
    val causes = generateSequence(e) { it.cause }.take(CAUSES)
    val codes = causes.mapNotNull { SQLITE_CODE.find(it.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull() }
    return when {
        (storedVersion(path) ?: 0) > AppDatabase.VERSION -> DatabaseProblem.NEWER_VERSION
        causes.any { it is DatabaseDamagedException } -> DatabaseProblem.OTHER
        codes.any { it and PRIMARY_CODE == SQLITE_FULL } -> DatabaseProblem.STORAGE_FULL
        codes.none { it and PRIMARY_CODE in DAMAGED } && freeBytes() < NEARLY_FULL_BYTES -> DatabaseProblem.STORAGE_FULL
        else -> DatabaseProblem.OTHER
    }
}

/** The version in the file at [path], read without changing it, or null when it cannot be read. */
private fun storedVersion(path: String): Int? = try {
    val connection = BundledSQLiteDriver().open(path, SQLITE_OPEN_READONLY)
    try {
        val statement = connection.prepare("PRAGMA user_version")
        try {
            if (statement.step()) statement.getLong(0).toInt() else null
        } finally {
            statement.close()
        }
    } finally {
        connection.close()
    }
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    null
}

private val SQLITE_CODE = Regex("Error code: (\\d+)")
private const val PRIMARY_CODE = 0xFF
private const val SQLITE_FULL = 13

/** SQLITE_CORRUPT and SQLITE_NOTADB. */
private val DAMAGED = setOf(11, 26)
private const val NEARLY_FULL_BYTES = 10L * 1024 * 1024
private const val CAUSES = 5
