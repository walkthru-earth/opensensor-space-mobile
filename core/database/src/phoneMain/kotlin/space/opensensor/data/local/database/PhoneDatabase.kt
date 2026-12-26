package space.opensensor.data.local.database

import androidx.sqlite.SQLiteDriver
import androidx.sqlite.driver.bundled.BundledSQLiteDriver
import androidx.sqlite.driver.bundled.SQLITE_OPEN_READONLY

/** The bundled driver, the same SQLite build and file format on Android and iOS. */
internal actual fun platformDriver(): SQLiteDriver = BundledSQLiteDriver()

internal actual suspend fun storedVersion(path: String): Int? = try {
    val connection = BundledSQLiteDriver().open(path, SQLITE_OPEN_READONLY)
    try {
        connection.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0).toInt() else null }
    } finally {
        connection.close()
    }
} catch (e: Exception) {
    null
}
