package space.opensensor.data.local.database

import androidx.room3.RoomDatabase
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseProblem

/** The database of [builder] with the bundled driver, the same SQLite build and file format on Android and iOS. */
fun AppDatabase.Companion.configured(builder: RoomDatabase.Builder<AppDatabase>): AppDatabase = configured(builder, BundledSQLiteDriver())

/** The gate of [database], whose file is at [path]. [freeBytes] is what the volume has left. The rest is as in the shared one. */
fun databaseGate(
    database: AppDatabase,
    path: String,
    freeBytes: () -> Long,
    log: (String) -> Unit,
    prepare: () -> Unit = {},
    alsoFails: (Throwable) -> Boolean = { false },
    alsoOpens: suspend () -> Unit = {},
): DatabaseGate = databaseGate(database, { problemOf(it, path, freeBytes) }, log, prepare, alsoFails, alsoOpens)

internal suspend fun problemOf(e: Throwable, path: String, freeBytes: () -> Long): DatabaseProblem = problemOf(e, storedVersion(path), freeBytes)

/** The version in the file at [path], read without changing it, or null when it cannot be read. */
private suspend fun storedVersion(path: String): Int? = try {
    val connection = BundledSQLiteDriver().open(path, SQLITE_OPEN_READONLY)
    try {
        connection.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0).toInt() else null }
    } finally {
        connection.close()
    }
} catch (e: Exception) {
    null
}
