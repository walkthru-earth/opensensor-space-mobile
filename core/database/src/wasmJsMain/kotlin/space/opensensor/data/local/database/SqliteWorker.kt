@file:OptIn(kotlin.js.ExperimentalWasmJsInterop::class)

package space.opensensor.data.local.database

import androidx.sqlite.SQLiteException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext

/**
 * The worker `sqlite-worker.mjs`, started when it is first needed and again after it was lost.
 *
 * @param silenceMs how long a request may wait while the worker says nothing. Then the worker counts as lost.
 * @param loadMs the same until SQLite is here, since the browser may still download it on a slow line.
 * @param before runs before each start and throws when none may start now.
 * @param mayStart is asked in the same step as the start, so what [before] made sure of still holds.
 * @param start makes the worker.
 */
internal class SqliteWorker(
    private val silenceMs: Int = 60_000,
    private val loadMs: Int = 300_000,
    private val before: suspend () -> Unit = {},
    private val mayStart: () -> Boolean = { true },
    private val start: () -> JsWorker = ::startWorker,
) {
    private val starting = Mutex()
    private var line: WorkerLine? = null

    /** The worker that runs, or a new one when there is none or the last one was lost. */
    suspend fun line(): WorkerLine = starting.withLock {
        line?.takeIf { it.lost == null }?.let { return it }
        do before() while (!mayStart())
        WorkerLine(start(), silenceMs, loadMs).also { line = it }
    }

    /** Stops the worker as a closed tab does, so another one can open the files. */
    fun stop() {
        line?.end(STOPPED)
    }
}

/** A stop is no fault. As busy it closes no gate, and whoever waits asks again. */
private const val STOPPED = "Error code: 5, message: the database worker was stopped"

/** In the message when the worker or SQLite did not arrive from the server. `sqlite-worker.mjs` says it too. */
internal const val NOT_LOADED = "the database program did not load"

/**
 * One worker from its start to its end, and the requests that wait for it. Once lost it never answers again. It is
 * terminated before any request fails, so nothing happens to the files after a caller was told.
 */
internal class WorkerLine(private val worker: JsWorker, silenceMs: Int, loadMs: Int) {
    private val waiting = HashMap<Int, CompletableDeferred<Reply?>>()
    private var last = 0
    private val silence = watch(worker, silenceMs, loadMs, ::onReply, ::end)

    /** Why it was lost, as the text of the error, or null while it works. */
    var lost: String? = null
        private set

    /** The first open waits for the files, since the worker before this one may still hold them. */
    var isFresh: Boolean = true
        private set

    private fun onReply(reply: Reply) {
        isFresh = false
        waiting.remove(reply.id)?.complete(reply)
    }

    fun end(reason: String) {
        if (lost != null) return
        lost = reason
        silence.stop()
        worker.terminate()
        waiting.values.forEach { it.complete(null) }
        waiting.clear()
    }

    /**
     * Sends a request and waits for its answer, which [seen] gets also when it is an error. A cancelled caller
     * waits too. Otherwise a `BEGIN` on its way would start a transaction nobody rolls back, and an open
     * connection or statement would never be closed. The wait ends at the latest when the worker counts as lost,
     * and fails with [ifLost].
     */
    suspend fun ask(seen: (Reply) -> Unit = {}, ifLost: () -> SQLiteException = ::lostException, request: (Int) -> JsAny): Reply {
        if (lost != null) throw lostException()
        val id = ++last
        val answer = CompletableDeferred<Reply?>()
        waiting[id] = answer
        worker.postMessage(request(id))
        silence.expect(id)
        val reply = withContext(NonCancellable) { answer.await() } ?: throw ifLost()
        seen(reply)
        // The text the bundled driver of the phones uses, which `sqliteCodes` and Room read.
        reply.error?.let { throw SQLiteException(if (reply.code == 0) it else "Error code: ${reply.code}, message: $it") }
        return reply
    }

    fun tell(request: (Int) -> JsAny) {
        if (lost == null) worker.postMessage(request(++last))
    }

    fun lostException() = SQLiteException(checkNotNull(lost))
}

internal external interface JsWorker : JsAny {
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
    val writes: Boolean
    val columns: JsArray<JsString>
    val rows: JsArray<JsArray<JsAny?>>
    val inTransaction: Boolean
}

private external interface Silence : JsAny {
    fun expect(id: Int)
    fun stop()
}

// Webpack finds the worker by this exact form and packs it with SQLite. The file lies beside the compiled Kotlin.
internal fun startWorker(): JsWorker = js("""new Worker(new URL("./sqlite-worker.mjs", import.meta.url), { type: "module" })""")

/**
 * Listens to a worker. A timer that is late because the computer slept runs before the answer that waits behind it, so
 * silence is only believed the second time.
 *
 * A file that did not arrive is an error without a text, and a worker that crashed has one. A worker the browser ended for
 * its memory says nothing at all. Before SQLite is here that looks like a slow line, and it is called one.
 */
private fun watch(worker: JsWorker, silence: Int, load: Int, onReply: (Reply) -> Unit, onLost: (String) -> Unit): Silence = js(
    """{
    const waiting = new Set();
    let timer = 0, quiet = 0, limit = load, loaded = false;
    const listen = () => {
        clearTimeout(timer);
        if (waiting.size) timer = setTimeout(() => { if (++quiet > 1) onLost(loaded ? "the database worker does not answer" : "$NOT_LOADED"); else listen(); }, limit / 2);
    };
    worker.onmessage = ({ data }) => {
        waiting.delete(data.id);
        quiet = 0;
        if (data.id === 0) { loaded = true; limit = silence; }
        listen();
        if (data.id !== 0) onReply(data);
    };
    worker.onerror = (e) => { e.preventDefault(); onLost(e.message ? "the database worker failed" : "$NOT_LOADED"); };
    return {
        expect: (id) => { if (waiting.add(id).size === 1) { quiet = 0; listen(); } },
        stop: () => { waiting.clear(); clearTimeout(timer); },
    };
}""",
)
