package space.opensensor.data.local.database

import androidx.room3.Room
import androidx.room3.RoomDatabase
import androidx.room3.immediateTransaction
import androidx.room3.useReaderConnection
import androidx.room3.useWriterConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteException
import androidx.sqlite.async.step
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.storage.DatabaseFailure
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import space.opensensor.storage.OpfsFiles
import space.opensensor.storage.WebStorageException
import space.opensensor.storage.WebStorageProblem

/**
 * The database of a page, `opensensor.db` in the folder `opensensor-db/` of the browser's private storage. Make one
 * for each page, with the one [files] of its archive.
 *
 * It has no lock of its own. The worker of [files] holds the lock of the page, and the worker of the database runs only
 * while that one does. So one tab has both, and in another one every open is busy, which [gate] tries again.
 *
 * - **The lock comes first.** A read here opens [files] before it starts its worker.
 * - **The lock goes last.** Whatever ends the worker of [files] ends the one of the database before it.
 * - **A page that wakes reads again**, since another tab may have written meanwhile. One that never used the database
 *   leaves it to the other tabs.
 */
class WebDatabase internal constructor(private val files: OpfsFiles, log: (String) -> Unit, start: () -> JsWorker) {
    constructor(files: OpfsFiles, log: (String) -> Unit) : this(files, log, ::startWorker)

    private val worker = SqliteWorker(before = ::openFiles, mayStart = files::isOpen, start = start)
    private val driver = WebSqliteDriver(worker, onReopen = ::tellLists, onMaybeSaved = ::askAgain)
    internal val database: AppDatabase = openAppDatabase(driver)

    /** Counts the times this page removed the file to make a new one. */
    private var made = 0

    /** Which file there is. Another one once another tab may have changed it ([OpfsFiles.opened]) or this page made it anew. */
    val era: DatabaseEra get() = DatabaseEra(files.opened, made)

    val gate: DatabaseGate = databaseGate(database, ::problemOf, log, era = ::era)
    val daos: GatedDaos = GatedDaos(database, gate)

    private val scope = CoroutineScope(Dispatchers.Default + SupervisorJob())
    private val asked = Channel<Unit>(Channel.CONFLATED)

    init {
        files.follow(onEnd = worker::stop, onWake = { if (gate.state.value != DatabaseState.Opening) askAgain() })
        scope.launch { for (ask in asked) readAgain() }
    }

    private suspend fun openFiles() = try {
        files.open()
    } catch (e: WebStorageException) {
        // Room and the gate only know the errors of SQLite.
        throw SQLiteException(
            when (e.problem) {
                WebStorageProblem.IN_USE, WebStorageProblem.CLOSED -> "Error code: 5, message: database is locked"
                WebStorageProblem.FULL -> "Error code: 13, message: database or disk is full"
                WebStorageProblem.REFUSED -> REFUSED
                WebStorageProblem.NOT_LOADED -> NOT_LOADED
                WebStorageProblem.FAILED -> "the browser storage failed"
            },
        )
    }

    /** The open lists read again when Room finds a table marked as changed. */
    private fun tellLists() = database.invalidationTracker.refreshAsync()

    private fun askAgain() {
        asked.trySend(Unit)
    }

    /** One small read, which opens the file again when its worker is gone, and again while another tab has it. */
    private suspend fun readAgain() {
        var pause = 1_000L
        while (true) {
            try {
                gate.tryOpen()
                gate.read { database.useReaderConnection { connection -> connection.usePrepared("SELECT 1 FROM known_device LIMIT 1") { it.step() } } }
                return tellLists()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                val busy = failureOf(e) == DatabaseFailure.BUSY || gate.state.value == DatabaseState.Opening
                if (!busy) return
            }
            // A page that wakes meanwhile does not wait.
            if (withTimeoutOrNull(pause) { asked.receive() } == null) pause = minOf(pause * 2, 30_000L) else pause = 1_000L
        }
    }

    private suspend fun problemOf(e: Throwable): DatabaseProblem {
        val messages = causes(e).map { it.message.orEmpty() }.toList()
        return when {
            messages.any { REFUSED in it } -> DatabaseProblem.STORAGE_REFUSED
            messages.any { NOT_LOADED in it } -> DatabaseProblem.NOT_LOADED
            // The browser says when it is full, and does not count exactly before.
            else -> problemOf(e, driver.storedVersion(WEB_DATABASE_PATH)) { Long.MAX_VALUE }
        }
    }

    /**
     * Removes every row of [thing] in one transaction, whatever the table. SQLite leaves deleted rows readable in the free part of
     * its pages, older ones of the same sensor too, until [compact]. It fails and removes nothing when [OpfsFiles.opened] is no longer
     * [only], since the rows can then be about what another tab added.
     */
    internal suspend fun removeThing(thing: String, only: Int) = gate.write {
        database.useWriterConnection { connection ->
            connection.immediateTransaction {
                // The transaction belongs to one worker, which ends before the lock goes. So this answer holds until its end.
                check(files.opened == only) { "another tab may have had the files" }
                for ((table, column) in TABLES) {
                    usePrepared("DELETE FROM `$table` WHERE `$column` = ?") {
                        it.bindText(1, thing)
                        it.step()
                    }
                }
            }
        }
    }

    /**
     * Writes the file anew without what is free in it. That needs about as much room in the storage as its rows once more, and as much
     * memory. A phone may end the whole page for that. No row is lost when it fails or ends in the middle.
     */
    internal suspend fun compact() = gate.write {
        database.useWriterConnection { connection -> connection.usePrepared("VACUUM") { it.step() } }
    }

    /**
     * Ends the worker, runs [remove], which removes the file, and makes a new one. Meanwhile every read is busy, and afterwards
     * the open lists read the new file.
     */
    internal suspend fun startAgain(remove: suspend () -> Unit) {
        driver.isHeld = true
        try {
            worker.stop()
            made++
            remove()
            makeFile()
        } finally {
            driver.isHeld = false
        }
        if (gate.state.value is DatabaseState.Failed) gate.tryOpen()
        askAgain()
    }

    /** Room keeps its one connection for ever, and that one makes no file. So another Room makes it, unless it is there. */
    private suspend fun makeFile() {
        val maker = openAppDatabase(WebSqliteDriver(worker))
        try {
            maker.useReaderConnection { connection -> connection.usePrepared("SELECT 1 FROM known_device LIMIT 1") { it.step() } }
        } finally {
            maker.close()
        }
    }

    /** Ends a worker that says nothing while the database opens. The open is then busy, and the next one starts a new worker. */
    fun endWorker() = worker.stop()

    /**
     * Ends the workers of the database and of [files] for good, as a closed tab does. After a change Room reads once more in a scope of
     * its own, which nothing here can cancel. So the files refuse from now on, or that read would take the lock back and keep it.
     */
    fun close() {
        scope.cancel()
        files.closeForGood()
        worker.stop()
    }
}

/** One file of the database. [opened] is [OpfsFiles.opened], and [made] counts the times the page removed the file itself. */
data class DatabaseEra(val opened: Int, val made: Int)

/** With a rollback journal. The write-ahead log of the phones gives a single connection nothing. */
internal fun openAppDatabase(driver: SQLiteDriver): AppDatabase = AppDatabase.configured(
    Room.databaseBuilder<AppDatabase>(WEB_DATABASE_PATH).setJournalMode(RoomDatabase.JournalMode.TRUNCATE),
    driver,
)

/** The path inside the storage of SQLite, where every name starts with a slash. */
internal const val WEB_DATABASE_PATH: String = "/${AppDatabase.FILE_NAME}"

private const val REFUSED = "the browser gives this page no storage"

/** The version in the file at [path], read without changing it, or null when it cannot be read. */
internal suspend fun WebSqliteDriver.storedVersion(path: String): Int? = try {
    openExisting(path)?.use { connection ->
        connection.prepare("PRAGMA user_version").use { if (it.step()) it.getLong(0).toInt() else null }
    }
} catch (e: SQLiteException) {
    null
}
