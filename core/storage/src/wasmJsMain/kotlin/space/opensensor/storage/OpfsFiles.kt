@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.storage

import kotlinx.coroutines.await
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlin.js.Promise
import kotlin.time.Clock

/** Why the browser's storage did not do what was asked, for a screen to say in its own words. */
enum class WebStorageProblem {
    /** Another tab has the archive open. It can be asked again, and opens once that tab is closed. */
    IN_USE,

    /** The browser gives this page no such storage, as some do in a private window. */
    REFUSED,

    /** No space is left for this site. */
    FULL,

    /** The worker file did not load. */
    NOT_LOADED,

    /** The page was put to sleep or its worker ended. What was not committed is a partial. The next call opens again. */
    CLOSED,

    /** Any other error, such as files the browser removed meanwhile, or a fault while it opened. The next call tries again. */
    FAILED,
}

/** A call on [OpfsFiles] that failed. The message holds the browser's name of the error and never a path. */
class WebStorageException(val problem: WebStorageProblem, detail: String) : StorageException("browser storage: $detail", outOfSpace = problem == WebStorageProblem.FULL)

/**
 * Files that stay in this browser, in its Origin Private File System. A page may write there only from a worker, so each
 * call is a message to `opfs-worker.js`, which does it. Paths are relative to [folder], with `/`.
 *
 * - **Opens on the first call.** Until then there is no worker and no lock, so a page that never reads the archive
 *   keeps no other tab out.
 * - **One tab at a time.** The worker holds the Web Lock named [folder]. In a second tab every call fails with
 *   [WebStorageProblem.IN_USE] until the first one is closed, reloaded or dead, and the next call then succeeds.
 * - **A page that sleeps lets go.** When the browser freezes the page or keeps it for the Back button, the worker ends
 *   and gives the lock back. Calls in flight and writers fail with [WebStorageProblem.CLOSED], and so does every call until
 *   the page wakes, or one of them would take the lock again on the way to sleep. Later calls open again.
 * - **The lock is the one of the whole page.** What else may run in one tab only ends in [follow], before the lock goes.
 * - **A commit belongs to the worker that read the partial.** Another one may find other bytes there, see [commit].
 * - **Old partials go.** Opening removes a partial untouched for [STALE_PARTIAL_MS], and a note without its partial.
 * - **A deletion that was cut short is finished.** [removeEverything] is noted first, and the next open ends what it began.
 * - **No call hangs.** A worker that says nothing for [silenceMs] counts as gone.
 *
 * The browser may delete all of it, see [askToKeepStorage].
 *
 * @param workerUrl the address of `opfs-worker.js`, on the origin of the page.
 * @param databaseFolder the folder beside [folder] that goes with it in [removeEverything].
 */
class OpfsFiles(
    private val workerUrl: String,
    private val folder: String = FOLDER,
    private val databaseFolder: String = DATABASE_FOLDER,
    private val silenceMs: Int = 30_000,
    private val clock: () -> Long = { Clock.System.now().toEpochMilliseconds() },
) {
    /** What lies beside a final before it is one. [size] and [text] are null when there is no such file. */
    class Partial(val size: Long?, val text: String?)

    private val opening = Mutex()
    private var line: WorkerLine? = null
    private var asked = false
    private var isOver = false

    /** The worker that has the lock and answered. */
    private var owner: WorkerLine? = null

    /** Counts the times this page got the lock. While it stays the same and [isOpen], no other tab touched the files. */
    var opened: Int = 0
        private set
    private var onEnd: () -> Unit = {}
    private var onWake: () -> Unit = {}

    /** Made before any worker, so it knows of the sleep before the worker ends and something asks for a new one. */
    private val page = pageState { onWake() }

    /** True while this page has the lock. Something else that needs the lock starts in the same step as this answer. */
    val isOpen: Boolean get() = owner?.let { it.lost() == null } == true

    /** [onEnd] runs each time a worker ends, before it does and so before the lock is free. [onWake] runs when the page wakes. */
    fun follow(onEnd: () -> Unit, onWake: () -> Unit) {
        this.onEnd = onEnd
        this.onWake = onWake
    }

    /** The worker that last started or read each partial. A worker holds the lock all its life, so nobody else wrote since. */
    private val partials = HashMap<String, WorkerLine>()

    /** Opens the storage now, for a screen that wants to know. Throws a [WebStorageException] that says why not. */
    suspend fun open() {
        connected()
    }

    /** Ends the worker and gives the lock back. Calls in flight fail, and the next one opens again. */
    fun close() {
        line?.end(CLOSED)
    }

    /** [close], and every later call fails with [WebStorageProblem.CLOSED]. Also while it still opens. */
    fun closeForGood() {
        isOver = true
        close()
    }

    suspend fun peek(path: String, meta: String): Partial {
        val answer = connected().value(peekMessage(path, meta))!!
        return Partial(sizeOf(answer)?.toLong(), textOf(answer))
    }

    /** Opens the partial at [path], emptied unless [keep], with [text] in the file [meta] beside it. */
    suspend fun start(path: String, meta: String, text: String, keep: Boolean): OpfsWriter {
        val line = connected()
        partials[path] = line
        return OpfsWriter(line, asInt(line.value(startMessage(path, meta, text, keep))!!))
    }

    /** The bytes of the file at [path], or null when nothing is there. [toCommit] lets [commit] move just these bytes. */
    suspend fun read(path: String, toCommit: Boolean = false): ByteArray? {
        val line = connected()
        if (toCommit) partials[path] = line
        val buffer = line.value(message("read", path)) ?: return null
        val view = bytesOf(buffer)
        return ByteArray(lengthOf(buffer)).also { view.copyBytesInto(it, 0, it.size) }
    }

    /**
     * Moves the partial at [path] to [to] in one step and removes [meta]. False when [to] exists, and then nothing changed.
     *
     * Only the worker that last read or started the partial does it, and never a new one. In between another tab may have
     * left other bytes there. Without that worker it fails with [WebStorageProblem.CLOSED] and the partial stays, to be
     * read and checked again.
     */
    suspend fun commit(path: String, to: String, meta: String): Boolean {
        val line = partials[path] ?: throw WebStorageException(WebStorageProblem.CLOSED, CLOSED)
        return asBoolean(line.value(commitMessage(path, to, meta))!!).also { moved -> if (moved) partials.remove(path) }
    }

    suspend fun exists(path: String): Boolean = asBoolean(connected().value(message("exists", path))!!)

    /** Removes the files at [paths]. No error when one is already gone. */
    suspend fun remove(vararg paths: String) {
        partials.keys.removeAll(paths.toSet())
        connected().value(removeMessage(paths.joinToString("\n")))
    }

    /**
     * Removes the folders at [paths] with all they hold. The [deletion] is noted first and stays in [deletions], and the caller
     * calls [endDeletion] once the rest of it is done. False when it is surely not noted, and then nothing was removed and nothing
     * goes later. After an error it may be noted. [only] is as for [removeEverything].
     */
    suspend fun removeFolders(deletion: String, vararg paths: String, only: Int? = null): Boolean {
        val line = connected()
        if (only != null && only != opened) return false
        partials.keys.removeAll { path -> paths.any { path.startsWith("$it/") } }
        return asBoolean(line.value(removeFoldersMessage(deletion, paths.joinToString("\n")))!!)
    }

    /** The names that [endDeletion] did not end yet. Fails while the browser does not store them safely. */
    suspend fun deletions(): List<String> = connected().value(deletionsMessage())!!.unsafeCast<JsArray<JsString>>().toList().map { it.toString() }

    /** Strikes [deletions] out and notes [instead] in the same step. After an error they may still be noted. */
    suspend fun endDeletion(vararg deletions: String, instead: String? = null) {
        connected().value(endDeletionMessage(deletions.joinToString("\n"), instead.orEmpty()))
    }

    /**
     * Removes the folder of the archive and the one of the database, whose worker must have ended. False when it surely did not
     * begin, and then nothing was removed and nothing goes later. After a failure this worker ends, so that nobody reads what is left. The next open ends the
     * deletion first, in this tab or another one.
     *
     * With [only] it begins only while [opened] is still that. The answer to the check and the removal belong to one worker, which holds
     * the lock from before the check to the end.
     */
    suspend fun removeEverything(only: Int? = null): Boolean {
        val line = connected()
        if (only != null && only != opened) return false
        partials.clear()
        var answered = false
        try {
            return asBoolean(line.value(removeEverythingMessage(databaseFolder))!!).also { answered = true }
        } finally {
            if (!answered) line.end(CLOSED)
        }
    }

    /** Path and size of every file below [path]. */
    suspend fun list(path: String): Map<String, Long> {
        val found = connected().value(message("list", path))!!.unsafeCast<JsArray<JsString>>()
        return found.toList().associate { it.toString().run { substringAfter(' ') to substringBefore(' ').toLong() } }
    }

    private suspend fun connected(): WorkerLine = opening.withLock {
        line?.takeIf { it.lost() == null }?.let { return it }
        if (isOver || page.asleep()) throw WebStorageException(WebStorageProblem.CLOSED, CLOSED)
        val next = try {
            openLine(workerUrl, silenceMs) { onEnd() }
        } catch (e: Throwable) {
            throw WebStorageException(WebStorageProblem.NOT_LOADED, "no worker")
        }
        // Kept from the start, so [close] ends a worker that still opens.
        line = next
        var ready = false
        try {
            // Only the first try waits, for the worker of a page that was just reloaded or closed.
            val before = (clock() - STALE_PARTIAL_MS).toDouble()
            val state = asString(next.value(openMessage(folder, databaseFolder, if (asked) 0 else RELOAD_MS, PARTIALS, NOTE, before))!!)
            asked = true
            if (state == "in-use") throw WebStorageException(WebStorageProblem.IN_USE, "open in another tab")
            if (state != "ready") throw WebStorageException(WebStorageProblem.REFUSED, "not available")
            ready = true
            owner = next
            opened++
        } finally {
            if (!ready) next.end(CLOSED)
        }
        next
    }

    companion object {
        /** The folder of the archive in this site's storage, and the name of its lock. */
        const val FOLDER: String = "opensensor"

        /** Where `sqlite-worker.mjs` keeps the database. */
        const val DATABASE_FOLDER: String = "opensensor-db"

        /** The file name of the worker, beside the scripts of the page. */
        const val WORKER: String = "opfs-worker.js"

        /** The folder of the partials below [FOLDER], as `ArchiveLayout.PARTIAL`, and what the name of a note adds. */
        const val PARTIALS: String = "archive-partial"
        const val NOTE: String = ".meta"

        /** The age at which `StorageJanitor` removes a partial on the phones. */
        const val STALE_PARTIAL_MS: Long = 30L * 24 * 60 * 60_000

        private const val RELOAD_MS = 3_000
    }
}

/** One partial being written. It fails with [WebStorageProblem.CLOSED] once its worker is gone, and never continues on another. */
class OpfsWriter internal constructor(private val line: WorkerLine, private val id: Int) {
    suspend fun write(offset: Long, bytes: ByteArray) {
        line.value(writeMessage(id, offset.toDouble(), bytes.toJsBuffer()))
    }

    /** Returns once the bytes are flushed to the storage. */
    suspend fun sync() {
        line.value(writerMessage("sync", id))
    }

    /** Does not wait. The worker closes the file before it answers any later call. */
    fun close() {
        line.ask(writerMessage("close", id))
    }
}

private const val CLOSED = "Closed"
private const val NOT_LOADED = "NotLoaded"

/** The answer to [message], or its error as a [WebStorageException]. */
private suspend fun WorkerLine.value(message: JsAny): JsAny? {
    val answer: Answer = ask(message).await()
    val error = answer.error ?: return answer.value
    val problem = when (error) {
        CLOSED -> WebStorageProblem.CLOSED
        NOT_LOADED -> WebStorageProblem.NOT_LOADED
        "QuotaExceededError" -> WebStorageProblem.FULL
        else -> WebStorageProblem.FAILED
    }
    throw WebStorageException(problem, error)
}

/** A worker and the calls that wait for it. [ask] never fails, a lost worker is an [Answer.error] too. */
internal external interface WorkerLine : JsAny {
    fun ask(message: JsAny): Promise<Answer>

    /** Ends the worker. Every open call and every later one gets [reason]. */
    fun end(reason: String)

    /** The reason it ended, null while it works. */
    fun lost(): String?
}

internal external interface Answer : JsAny {
    val value: JsAny?
    val error: String?
}

/**
 * `freeze` and `pagehide` come before a page sleeps. A timer that is late because the computer slept runs before the
 * answer that waits behind it, so silence is only believed the second time.
 */
private fun openLine(url: String, silence: Int, onEnd: () -> Unit): WorkerLine = js(
    """{
    const worker = new Worker(url);
    const waiting = new Map();
    let last = 0, lost = null, timer = 0, quiet = 0;
    const sleep = () => end("Closed");
    const listen = () => {
        clearTimeout(timer);
        if (waiting.size) timer = setTimeout(() => { if (++quiet > 1) end("Closed"); else listen(); }, silence / 2);
    };
    const end = (reason) => {
        if (lost) return;
        lost = reason;
        onEnd();
        worker.terminate();
        clearTimeout(timer);
        window.removeEventListener("pagehide", sleep);
        document.removeEventListener("freeze", sleep);
        for (const answer of waiting.values()) answer({ error: reason });
        waiting.clear();
    };
    window.addEventListener("pagehide", sleep);
    document.addEventListener("freeze", sleep);
    worker.onerror = (event) => { event.preventDefault(); end("NotLoaded"); };
    worker.onmessage = ({ data }) => {
        if (data.gone) return end("Closed");
        const answer = waiting.get(data.id);
        waiting.delete(data.id);
        quiet = 0;
        listen();
        if (answer) answer(data);
    };
    return {
        ask: (message) => new Promise((resolve) => {
            if (lost) return resolve({ error: lost });
            message.id = ++last;
            waiting.set(message.id, resolve);
            if (waiting.size === 1) { quiet = 0; listen(); }
            worker.postMessage(message, message.bytes ? [message.bytes] : []);
        }),
        end,
        lost: () => lost,
    };
    }""",
)

private external interface PageState : JsAny {
    fun asleep(): Boolean
}

private fun pageState(onWake: () -> Unit): PageState = js(
    """{
    let asleep = false;
    const sleep = () => { asleep = true; };
    const wake = () => { if (asleep) { asleep = false; onWake(); } };
    window.addEventListener("pagehide", sleep);
    document.addEventListener("freeze", sleep);
    window.addEventListener("pageshow", wake);
    document.addEventListener("resume", wake);
    return { asleep: () => asleep };
    }""",
)

private fun openMessage(name: String, database: String, wait: Int, partials: String, note: String, before: Double): JsAny =
    js("({ op: 'open', name, database, wait, partials, note, before })")

private fun message(op: String, path: String): JsAny = js("({ op, path })")

private fun peekMessage(path: String, meta: String): JsAny = js("({ op: 'peek', path, meta })")

private fun startMessage(path: String, meta: String, text: String, keep: Boolean): JsAny = js("({ op: 'start', path, meta, text, keep })")

private fun commitMessage(path: String, to: String, meta: String): JsAny = js("({ op: 'commit', path, to, meta })")

private fun removeMessage(paths: String): JsAny = js("({ op: 'remove', paths: paths.split('\\n') })")

private fun deletionsMessage(): JsAny = js("({ op: 'deletions' })")

private fun endDeletionMessage(names: String, instead: String): JsAny =
    js("({ op: 'endDeletion', names: names.split('\\n'), instead: instead ? [instead] : [] })")

private fun removeFoldersMessage(name: String, paths: String): JsAny = js("({ op: 'removeFolders', name, paths: paths.split('\\n') })")

private fun removeEverythingMessage(database: String): JsAny = js("({ op: 'removeEverything', database })")

private fun writeMessage(writer: Int, offset: Double, bytes: JsAny): JsAny = js("({ op: 'write', writer, offset, bytes })")

private fun writerMessage(op: String, writer: Int): JsAny = js("({ op, writer })")

private fun sizeOf(partial: JsAny): Double? = js("partial.size")

private fun textOf(partial: JsAny): String? = js("partial.text")

private fun asString(value: JsAny): String = js("value")

private fun asBoolean(value: JsAny): Boolean = js("value")

private fun asInt(value: JsAny): Int = js("value")

private fun bytesOf(buffer: JsAny): JsAny = js("new Uint8Array(buffer)")

private fun lengthOf(buffer: JsAny): Int = js("buffer.byteLength")
