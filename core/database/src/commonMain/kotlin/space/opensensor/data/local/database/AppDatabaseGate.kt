package space.opensensor.data.local.database

import androidx.room3.useReaderConnection
import androidx.sqlite.SQLiteException
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.IO
import kotlinx.coroutines.withContext
import space.opensensor.data.history.LegacyFileCleanup
import space.opensensor.storage.DatabaseFailure
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseProblem

/**
 * The [DatabaseGate] of [database], whose file is at [path]. Room opens the same instance again after a
 * failure, so every DAO taken from it works once a later try succeeds. [prepare] runs before each try.
 * [freeBytes] is what the volume has left. [alsoFails] names other errors that mean the rows are not ready,
 * and [alsoOpens] tries again what threw one, so an open never claims more than the app can use. It runs
 * while the gate is closed, so it must not go through the gate.
 */
fun databaseGate(
    database: AppDatabase,
    path: String,
    freeBytes: () -> Long,
    log: (String) -> Unit,
    prepare: () -> Unit = {},
    alsoFails: (Throwable) -> Boolean = { false },
    alsoOpens: suspend () -> Unit = {},
): DatabaseGate = DatabaseGate(
    open = { wholeFile ->
        withContext(Dispatchers.IO) { prepare() }
        database.readOnce(wholeFile)
        alsoOpens()
    },
    problemOf = { e -> withContext(Dispatchers.IO) { problemOf(e, path, freeBytes) } },
    failureOf = { failureOf(it, alsoFails) },
    log = log,
)

/** The check of every page found damage, which SQLite reports as a row and not as an error. */
internal class DatabaseDamagedException : IllegalStateException("the database is damaged")

/** A step that waits for other connections gave up, and works on a later try. */
internal class DatabaseBusyException(message: String) : IllegalStateException(message)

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
 * A full disk by SQLite's own code, by the system's no space error ([isDiskFull]), or by a volume with
 * less than [NEARLY_FULL_BYTES] left when nothing found damage. The code is only in the message. A newer
 * file is recognised by its stored version.
 */
internal fun problemOf(e: Throwable, path: String, freeBytes: () -> Long): DatabaseProblem {
    val codes = sqliteCodes(e)
    return when {
        (storedVersion(path) ?: 0) > AppDatabase.VERSION -> DatabaseProblem.NEWER_VERSION
        causes(e).any { it is DatabaseDamagedException } -> DatabaseProblem.OTHER
        SQLITE_FULL in codes || isDiskFull(e) -> DatabaseProblem.STORAGE_FULL
        codes.none { it in DAMAGED } && freeBytes() < NEARLY_FULL_BYTES -> DatabaseProblem.STORAGE_FULL
        else -> DatabaseProblem.OTHER
    }
}

/** Sorts a database error by its SQLite code, or null when [e] is no database error. An unknown code is never damage. */
internal fun failureOf(e: Throwable, alsoFails: (Throwable) -> Boolean = { false }): DatabaseFailure? {
    val codes = sqliteCodes(e)
    return when {
        codes.any { it in BUSY } || causes(e).any { it is DatabaseBusyException } -> DatabaseFailure.BUSY
        codes.any { it in DAMAGED } || causes(e).any { it is DatabaseDamagedException } -> DatabaseFailure.DAMAGE
        causes(e).any { it is SQLiteException || alsoFails(it) } -> DatabaseFailure.OTHER
        else -> null
    }
}

/**
 * True only when the failed write itself says the disk is full, by SQLite's code 13 and no other code, or
 * by the system's no space error. [LegacyFileCleanup] deletes a file before its mark on this sign, so
 * little free space, an unknown error or a mix of codes is never enough.
 */
fun isDiskFull(e: Throwable): Boolean {
    val codes = sqliteCodes(e)
    if (codes.isNotEmpty()) return codes.all { it == SQLITE_FULL }
    return causes(e).any { "ENOSPC" in it.message.orEmpty() || "No space left on device" in it.message.orEmpty() }
}

private fun causes(e: Throwable): Sequence<Throwable> = generateSequence(e) { it.cause }.take(CAUSES)

/** The primary SQLite codes in the messages of [e] and its causes. */
private fun sqliteCodes(e: Throwable): List<Int> =
    causes(e).mapNotNull { SQLITE_CODE.find(it.message.orEmpty())?.groupValues?.get(1)?.toIntOrNull()?.and(PRIMARY_CODE) }.toList()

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

/** SQLITE_BUSY and SQLITE_LOCKED. */
private val BUSY = setOf(5, 6)

/** SQLITE_CORRUPT and SQLITE_NOTADB. */
private val DAMAGED = setOf(11, 26)
private const val NEARLY_FULL_BYTES = 10L * 1024 * 1024
private const val CAUSES = 5
