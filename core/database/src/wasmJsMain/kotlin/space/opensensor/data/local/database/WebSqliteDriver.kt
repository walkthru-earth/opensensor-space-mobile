@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package space.opensensor.data.local.database

import androidx.sqlite.SQLITE_DATA_BLOB
import androidx.sqlite.SQLITE_DATA_FLOAT
import androidx.sqlite.SQLITE_DATA_INTEGER
import androidx.sqlite.SQLITE_DATA_NULL
import androidx.sqlite.SQLITE_DATA_TEXT
import androidx.sqlite.SQLiteConnection
import androidx.sqlite.SQLiteDriver
import androidx.sqlite.SQLiteException
import androidx.sqlite.SQLiteStatement

/**
 * SQLite in the worker `sqlite-worker.mjs`, which keeps its files in the browser's private storage and
 * needs no special header of the server.
 *
 * It takes the place of `WebWorkerSQLiteDriver` of androidx.sqlite, which sends a `Long` as a JavaScript
 * number. That rounds every integer above 2^53, and the times in nanoseconds of `archived_file` are above it.
 */
internal class WebSqliteDriver(
    val worker: SqliteWorker,
    /** A connection opened its file again. Another tab may have written, and Room asks nothing by itself. */
    val onReopen: () -> Unit = {},
    /** A write failed that may be saved, see [mayBeSaved]. */
    val onMaybeSaved: () -> Unit = {},
) : SQLiteDriver {
    /** While true nothing opens the file here, as if another tab had it. */
    var isHeld: Boolean = false

    /** The worker to open the file on. Asked again behind the wait for it, since that may be long. */
    suspend fun line(): WorkerLine {
        if (!isHeld) worker.line().let { if (!isHeld) return it }
        throw SQLiteException("Error code: 5, message: the database is being deleted")
    }

    override suspend fun open(fileName: String): SQLiteConnection = checkNotNull(open(fileName, onlyExisting = false))

    /** The file as it is, or null when there is none. */
    suspend fun openExisting(fileName: String): SQLiteConnection? = open(fileName, onlyExisting = true)

    private suspend fun open(fileName: String, onlyExisting: Boolean): SQLiteConnection? {
        val line = line()
        val handle = line.openFile(fileName, onlyExisting)
        return if (handle == 0) null else WebSqliteConnection(this, fileName, line, handle)
    }
}

/** The handle of the connection, or 0 when there is no such file. */
private suspend fun WorkerLine.openFile(file: String, onlyExisting: Boolean): Int {
    val wait = if (isFresh) FREE_MS else 0
    return ask { openRequest(it, file, onlyExisting, wait) }.handle
}

/** How long a new worker waits for the files of the one before it. */
private const val FREE_MS = 3_000

/**
 * True when a write failed with its worker gone, after SQLite may already have saved it. The rows are whole either way,
 * the old ones or the new ones. Never send the write again without a look, it could be there twice. [WebDatabase] reads
 * again by itself, so the open lists show which it was.
 */
fun mayBeSaved(e: Throwable): Boolean = generateSequence(e) { it.cause }.take(5).any { it is SQLiteException && MAY_BE_SAVED in it.message.orEmpty() }

private const val MAY_BE_SAVED = "the write may be saved"

/**
 * A connection that lives longer than its worker, since Room keeps its one connection for ever. After the worker was
 * lost the next statement opens the file in a new one.
 *
 * - **A lost transaction stays lost.** SQLite rolls it back, and every statement of it fails until its `ROLLBACK`.
 *   On the new worker each of them would be saved alone.
 * - **A statement belongs to its worker** and fails with it.
 * - **It never makes a file** and takes only the version of this app, as another tab may have changed the file since.
 * - **It sets the connection up as Room did**, with every table marked as changed.
 * - **It keeps the triggers of every table**, from the open on. Room takes a table for watched before it makes the
 *   triggers, so when that fails, a list of that table would hear of no write until a reload.
 */
private class WebSqliteConnection(private val driver: WebSqliteDriver, private val file: String, private var line: WorkerLine, private var handle: Int) : SQLiteConnection {
    private var closed = false
    private var transaction = false

    /** What Room set up on this connection and is not in the file, each once and in the order it last ran. */
    private val setup = LinkedHashSet<String>()

    override fun inTransaction(): Boolean = transaction

    override suspend fun prepare(sql: String): SQLiteStatement {
        if (closed) misuse("connection is closed")
        if (sql.startsWith(DROP_TRIGGER)) return NoStatement
        if (line.lost != null) {
            if (transaction) {
                if (!isWholeRollback(sql)) throw line.lostException()
                transaction = false
                return NoStatement
            }
            reopen()
        }
        return prepareOn(line, handle, sql)
    }

    private suspend fun prepareOn(on: WorkerLine, database: Int, sql: String): WebSqliteStatement {
        val reply = on.ask { prepareRequest(it, database, sql) }
        val columns = List(reply.columns.length) { reply.columns[it].toString() }
        val writes = reply.writes
        return WebSqliteStatement(on, reply.handle, reply.parameters, columns) { bound ->
            // SQLite saves at the end of a transaction, or with each write outside of one.
            val saves = if (transaction) isCommit(sql) else writes
            val rows = on.ask(
                // A failed statement can also end a transaction.
                seen = { if (on === line) transaction = it.inTransaction },
                ifLost = { if (saves) maybeSaved() else on.lostException() },
                request = bound,
            ).rows
            if (isSetup(sql)) {
                setup.remove(sql)
                setup.add(sql)
            }
            if (sql.startsWith(CREATE_CHANGES)) on.ask { executeRequest(it, database, watchAllTables()) }
            rows
        }
    }

    private fun maybeSaved(): SQLiteException {
        driver.onMaybeSaved()
        return SQLiteException("$MAY_BE_SAVED, its worker ended before the answer")
    }

    private suspend fun reopen() {
        if (file == MEMORY) throw line.lostException()
        val next = driver.line()
        val opened = next.openFile(file, onlyExisting = true)
        if (opened == 0) throw SQLiteException("the database file is gone")
        try {
            val version = prepareOn(next, opened, "PRAGMA user_version").use { it.step(); it.getLong(0) }
            if (version != AppDatabase.VERSION.toLong()) throw SQLiteException("the database file has version $version")
            val watched = setup.any { it.startsWith(CREATE_CHANGES) }
            val all = if (watched) setup + watchAllTables() + "UPDATE $CHANGES SET invalidated = 1" else setup
            if (all.isNotEmpty()) next.ask { executeRequest(it, opened, all.joinToString(";")) }
        } catch (e: Throwable) {
            next.tell { closeRequest(it, "closeDatabase", opened) }
            throw e
        }
        line = next
        handle = opened
        driver.onReopen()
    }

    override fun close() {
        if (closed) return
        closed = true
        line.tell { closeRequest(it, "closeDatabase", handle) }
    }
}

private const val MEMORY = ":memory:"

/** The table in which the triggers of Room note what changed, and the names those start with. */
private const val CHANGES = "room_table_modification_log"
private const val CREATE_CHANGES = "CREATE TEMP TABLE IF NOT EXISTS $CHANGES"
private const val TRIGGERS = "room_table_modification_trigger_"
private const val DROP_TRIGGER = "DROP TRIGGER IF EXISTS `$TRIGGERS"

/**
 * The tables in the order of `@Database`, which is their number in Room, each with the column that names the sensor of a row.
 * `WebDatabaseTest` compares both with the database.
 */
internal val TABLES: Map<String, String> = linkedMapOf(
    "known_device" to "thing",
    "archived_file" to "thing",
    "metric_bucket" to "thing",
    "derived_day" to "thing",
    "thing_epoch" to "thing",
    "sensor_installation" to "thing",
    "pruned_file" to "thing",
    "list_cursor" to "thing",
    "thing_source" to "thing_uuid",
    "thing_place" to "thing_uuid",
)

/** What Room runs to watch a table, here for all of them (`WebDatabaseTest` compares it with Room). */
internal fun watchTables(): List<String> = TABLES.keys.flatMapIndexed { id, table ->
    listOf("INSERT OR IGNORE INTO $CHANGES VALUES($id, 0)") + listOf("INSERT", "UPDATE", "DELETE").map { change ->
        "CREATE TEMP TRIGGER IF NOT EXISTS `$TRIGGERS${table}_$change` AFTER $change ON `$table` BEGIN " +
            "UPDATE $CHANGES SET invalidated = 1 WHERE table_id = $id AND invalidated = 0; END"
    }
}

private fun watchAllTables(): String = watchTables().joinToString(";")

private fun isSetup(sql: String): Boolean = if (sql.startsWith("PRAGMA ")) "=" in sql && !sql.startsWith("PRAGMA user_version") else sql.startsWith(CREATE_CHANGES)

private fun isCommit(sql: String): Boolean = sql.startsWith("END", ignoreCase = true) || sql.startsWith("COMMIT", ignoreCase = true)

private fun isWholeRollback(sql: String): Boolean = sql.startsWith("ROLLBACK", ignoreCase = true) && !sql.contains(" TO ", ignoreCase = true)

/** A statement with nothing left to do, such as the `ROLLBACK` of a transaction that ended with its worker. */
private object NoStatement : SQLiteStatement {
    override suspend fun step(): Boolean = false
    override fun getColumnCount(): Int = 0
    override fun reset() = Unit
    override fun clearBindings() = Unit
    override fun close() = Unit
    override fun bindBlob(index: Int, value: ByteArray) = misuse("no parameter")
    override fun bindDouble(index: Int, value: Double) = misuse("no parameter")
    override fun bindLong(index: Int, value: Long) = misuse("no parameter")
    override fun bindText(index: Int, value: String) = misuse("no parameter")
    override fun bindNull(index: Int) = misuse("no parameter")
    override fun getBlob(index: Int): ByteArray = misuse("no row")
    override fun getDouble(index: Int): Double = misuse("no row")
    override fun getLong(index: Int): Long = misuse("no row")
    override fun getText(index: Int): String = misuse("no row")
    override fun isNull(index: Int): Boolean = misuse("no row")
    override fun getColumnName(index: Int): String = misuse("no column")
    override fun getColumnType(index: Int): Int = misuse("no column")
}

private class WebSqliteStatement(
    private val line: WorkerLine,
    private val handle: Int,
    private val parameters: Int,
    private val columns: List<String>,
    /** Sends the request and answers with every row. */
    private val execute: suspend ((Int) -> JsAny) -> JsArray<JsArray<JsAny?>>,
) : SQLiteStatement {
    private var values = arrayOfNulls<JsAny>(parameters)
    private var rows: JsArray<JsArray<JsAny?>>? = null
    private var row = -1
    private var closed = false

    private fun bind(index: Int, value: JsAny?) {
        if (closed) misuse("statement is closed")
        if (index !in 1..parameters) throw SQLiteException("Error code: $SQLITE_RANGE, message: column index out of range")
        values[index - 1] = value
    }

    override fun bindBlob(index: Int, value: ByteArray) = bind(index, newBytes(value.size).also { for (i in value.indices) setByte(it, i, value[i].toInt()) })
    override fun bindDouble(index: Int, value: Double) = bind(index, value.toJsNumber())
    override fun bindLong(index: Int, value: Long) = bind(index, value.toJsBigInt())
    override fun bindText(index: Int, value: String) = bind(index, value.toJsString())
    override fun bindNull(index: Int) = bind(index, null)

    private fun cell(index: Int): JsAny? {
        if (closed) misuse("statement is closed")
        val all = rows
        if (all == null || row !in 0 until all.length) misuse("no row")
        if (index !in columns.indices) throw SQLiteException("Error code: $SQLITE_RANGE, message: column index out of range")
        return all[row]!![index]
    }

    // The conversions SQLite makes itself on the phones.
    override fun getLong(index: Int): Long = when (val c = cell(index)) {
        is JsBigInt -> c.toLong()
        is JsNumber -> c.toDouble().toLong()
        is JsString -> c.toString().toLongOrNull() ?: 0
        else -> 0
    }

    override fun getDouble(index: Int): Double = when (val c = cell(index)) {
        is JsNumber -> c.toDouble()
        is JsBigInt -> c.toLong().toDouble()
        is JsString -> c.toString().toDoubleOrNull() ?: 0.0
        else -> 0.0
    }

    override fun getText(index: Int): String = when (val c = cell(index)) {
        null -> ""
        is JsBigInt -> c.toLong().toString()
        else -> c.toString()
    }

    override fun getBlob(index: Int): ByteArray {
        val c = cell(index)
        return when {
            c == null -> ByteArray(0)
            c is JsString -> c.toString().encodeToByteArray()
            else -> ByteArray(sizeOf(c)) { byteAt(c, it).toByte() }
        }
    }

    override fun isNull(index: Int): Boolean = cell(index) == null
    override fun getColumnCount(): Int = columns.size
    override fun getColumnName(index: Int): String = columns[index]

    override fun getColumnType(index: Int): Int = when (cell(index)) {
        null -> SQLITE_DATA_NULL
        is JsBigInt -> SQLITE_DATA_INTEGER
        is JsNumber -> SQLITE_DATA_FLOAT
        is JsString -> SQLITE_DATA_TEXT
        else -> SQLITE_DATA_BLOB
    }

    /** The first step runs the statement to its end in the worker. The next ones only move on in its rows. */
    override suspend fun step(): Boolean {
        if (closed) misuse("statement is closed")
        val all = rows ?: run {
            val bound = JsArray<JsAny?>().also { array -> values.forEachIndexed { i, value -> array[i] = value } }
            execute { runRequest(it, handle, bound) }.also { rows = it }
        }
        if (row < all.length) row++
        return row < all.length
    }

    override fun reset() {
        rows = null
        row = -1
    }

    override fun clearBindings() {
        values = arrayOfNulls(parameters)
    }

    override fun close() {
        if (closed) return
        closed = true
        line.tell { closeRequest(it, "closeStatement", handle) }
    }
}

private fun misuse(message: String): Nothing = throw SQLiteException("Error code: $SQLITE_MISUSE, message: $message")

private const val SQLITE_MISUSE = 21
private const val SQLITE_RANGE = 25

private fun openRequest(id: Int, file: String, onlyExisting: Boolean, wait: Int): JsAny = js("({ id, cmd: 'open', file, onlyExisting, wait })")
private fun prepareRequest(id: Int, database: Int, sql: String): JsAny = js("({ id, cmd: 'prepare', database, sql })")
private fun executeRequest(id: Int, database: Int, sql: String): JsAny = js("({ id, cmd: 'execute', database, sql })")
private fun runRequest(id: Int, statement: Int, values: JsArray<JsAny?>): JsAny = js("({ id, cmd: 'run', statement, values })")
private fun closeRequest(id: Int, cmd: String, handle: Int): JsAny = js("({ id, cmd, statement: handle, database: handle })")

private fun newBytes(size: Int): JsAny = js("new Uint8Array(size)")
private fun setByte(bytes: JsAny, index: Int, value: Int): Unit = js("{ bytes[index] = value; }")
private fun sizeOf(bytes: JsAny): Int = js("bytes.length")
private fun byteAt(bytes: JsAny, index: Int): Int = js("bytes[index]")
