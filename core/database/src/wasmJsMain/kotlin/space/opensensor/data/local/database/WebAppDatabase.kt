package space.opensensor.data.local.database

import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteException

/** The driver of the page. Its worker is the only one that can hold the files, so there is one. */
private val pageDriver = WebSqliteDriver(SqliteWorker())

internal actual fun platformDriver(): SQLiteDriver = pageDriver

/**
 * The database of the browser, `opensensor.db` in the folder `opensensor-db/` of its private storage. One tab
 * can have it open. In another one every open fails as busy, which [databaseGate] tries again.
 */
fun openAppDatabase(): AppDatabase = openAppDatabase(pageDriver)

/** With a rollback journal. The write-ahead log of the phones gives a single connection nothing. */
internal fun openAppDatabase(driver: SQLiteDriver): AppDatabase = AppDatabase.configured(
    Room.databaseBuilder<AppDatabase>(WEB_DATABASE_PATH).setJournalMode(RoomDatabase.JournalMode.TRUNCATE),
    driver,
)

/** The path inside the storage of SQLite, where every name starts with a slash. */
const val WEB_DATABASE_PATH: String = "/${AppDatabase.FILE_NAME}"

internal actual suspend fun storedVersion(path: String): Int? = storedVersion(pageDriver, path)

internal suspend fun storedVersion(driver: WebSqliteDriver, path: String): Int? = try {
    driver.openExisting(path)?.let { connection ->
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
    }
} catch (e: SQLiteException) {
    null
}
