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
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.withContext

/**
 * SQLite in the worker `sqlite-worker.mjs`, which keeps its files in the browser's private storage and
 * needs no special header of the server.
 *
 * It takes the place of `WebWorkerSQLiteDriver` of androidx.sqlite, which sends a `Long` as a JavaScript
 * number. That rounds every integer above 2^53, and the times in nanoseconds of `archived_file` are above it.
 */
internal class WebSqliteDriver(private val worker: SqliteWorker) : SQLiteDriver {
    override suspend fun open(fileName: String): SQLiteConnection = checkNotNull(open(fileName, onlyExisting = false))

    /** The file as it is, or null when there is none. */
    suspend fun openExisting(fileName: String): SQLiteConnection? = open(fileName, onlyExisting = true)

    private suspend fun open(fileName: String, onlyExisting: Boolean): SQLiteConnection? =
        worker.ask { openRequest(it, fileName, onlyExisting) }.handle.takeIf { it != 0 }?.let { WebSqliteConnection(worker, it) }
}

/** One worker and the requests that wait for it. */
internal class SqliteWorker {
    private val waiting = HashMap<Int, CompletableDeferred<Reply>>()
    private var last = 0
    private var failure: SQLiteException? = null
    private val worker: JsWorker by lazy { startWorker(::onReply, ::onFailure) }

    private fun onReply(reply: Reply) {
        waiting.remove(reply.id)?.complete(reply)
    }

    /** The worker did not start or broke. It answers nothing from then on, so every request fails. */
    private fun onFailure(message: String) {
        val e = SQLiteException("the database worker failed. $message")
        failure = e
        waiting.values.forEach { it.completeExceptionally(e) }
        waiting.clear()
    }

    /**
     * Sends a request and waits for its answer, which [seen] gets also when it is an error. A cancelled caller
     * waits too. Otherwise a `BEGIN` on its way would start a transaction nobody rolls back, and an open
     * connection or statement would never be closed.
     */
    suspend fun ask(seen: (Reply) -> Unit = {}, request: (Int) -> JsAny): Reply {
        failure?.let { throw it }
        val id = ++last
        val answer = CompletableDeferred<Reply>()
        waiting[id] = answer
        worker.postMessage(request(id))
        val reply = withContext(NonCancellable) { answer.await() }
        seen(reply)
        // The text the bundled driver of the phones uses, which `sqliteCodes` and Room read.
        reply.error?.let { throw SQLiteException(if (reply.code == 0) it else "Error code: ${reply.code}, message: $it") }
        return reply
    }

    fun tell(request: (Int) -> JsAny) {
        if (failure == null) worker.postMessage(request(++last))
    }

    /** Stops the worker as a closed tab does, so another one can open the files. */
    fun stop() {
        worker.terminate()
        onFailure("It was stopped.")
    }
}

private class WebSqliteConnection(private val worker: SqliteWorker, private val handle: Int) : SQLiteConnection {
    private var closed = false
    private var transaction = false

    override fun inTransaction(): Boolean = transaction

    override suspend fun prepare(sql: String): SQLiteStatement {
        if (closed) misuse("connection is closed")
        val reply = worker.ask { prepareRequest(it, handle, sql) }
        val columns = List(reply.columns.length) { reply.columns[it].toString() }
        return WebSqliteStatement(worker, reply.handle, reply.parameters, columns) { transaction = it }
    }

    override fun close() {
        if (closed) return
        closed = true
        worker.tell { closeRequest(it, "closeDatabase", handle) }
    }
}

private class WebSqliteStatement(
    private val worker: SqliteWorker,
    private val handle: Int,
    private val parameters: Int,
    private val columns: List<String>,
    private val inTransaction: (Boolean) -> Unit,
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
            // A failed statement can also end a transaction.
            worker.ask(seen = { inTransaction(it.inTransaction) }) { runRequest(it, handle, bound) }.rows.also { rows = it }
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
        worker.tell { closeRequest(it, "closeStatement", handle) }
    }
}

private fun misuse(message: String): Nothing = throw SQLiteException("Error code: $SQLITE_MISUSE, message: $message")

private const val SQLITE_MISUSE = 21
private const val SQLITE_RANGE = 25

private external interface JsWorker : JsAny {
    fun postMessage(message: JsAny)
    fun terminate()
}

/** The one answer to a request. Which fields it has depends on the request. */
internal external interface Reply : JsAny {
    val id: Int
    val error: String?
    val code: Int
    val handle: Int
    val parameters: Int
    val columns: JsArray<JsString>
    val rows: JsArray<JsArray<JsAny?>>
    val inTransaction: Boolean
}

// Webpack finds the worker by this exact form and packs it with SQLite. The file lies beside the compiled Kotlin.
private fun startWorker(onReply: (Reply) -> Unit, onFailure: (String) -> Unit): JsWorker = js(
    """{
    const worker = new Worker(new URL("./sqlite-worker.mjs", import.meta.url), { type: "module" });
    worker.onmessage = (e) => onReply(e.data);
    worker.onerror = (e) => onFailure(String(e.message || "It did not load."));
    return worker;
}""",
)

private fun openRequest(id: Int, file: String, onlyExisting: Boolean): JsAny = js("({ id, cmd: 'open', file, onlyExisting })")
private fun prepareRequest(id: Int, database: Int, sql: String): JsAny = js("({ id, cmd: 'prepare', database, sql })")
private fun runRequest(id: Int, statement: Int, values: JsArray<JsAny?>): JsAny = js("({ id, cmd: 'run', statement, values })")
private fun closeRequest(id: Int, cmd: String, handle: Int): JsAny = js("({ id, cmd, statement: handle, database: handle })")

private fun newBytes(size: Int): JsAny = js("new Uint8Array(size)")
private fun setByte(bytes: JsAny, index: Int, value: Int): Unit = js("{ bytes[index] = value; }")
private fun sizeOf(bytes: JsAny): Int = js("bytes.length")
private fun byteAt(bytes: JsAny, index: Int): Int = js("bytes[index]")
