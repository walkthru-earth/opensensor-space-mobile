package space.opensensor.storage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Deferred
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import kotlin.concurrent.Volatile
import kotlin.coroutines.CoroutineContext

/** Why the phone's database did not open, as far as a person can act on it. */
enum class DatabaseProblem {
    /** The phone has no room left. */
    STORAGE_FULL,

    /** A newer build of the app wrote it. */
    NEWER_VERSION,

    /** The browser gives this page no storage, as some do in a private window. */
    STORAGE_REFUSED,

    /** A part of the web app did not load. */
    NOT_LOADED,

    /** Anything else, a damaged file included. */
    OTHER,
}

sealed interface DatabaseState {
    /** Nothing has read the database yet, or the first read runs now. */
    data object Opening : DatabaseState

    data object Open : DatabaseState

    /** [retrying] is true while another try runs. */
    data class Failed(val problem: DatabaseProblem, val retrying: Boolean = false) : DatabaseState
}

/** What a database error says about the file. */
enum class DatabaseFailure {
    /** Another connection holds the database for a moment. The file is fine. */
    BUSY,

    /** The file is damaged, or is no database. */
    DAMAGE,

    /** Anything else, such as no room left. */
    OTHER,
}

/**
 * What one real try to open the database found. [problem] is null when it opened. [isDamaged] when that very try proved damage.
 * [era] says which files it was about, as the gate was told.
 */
data class DatabaseAnswer(val problem: DatabaseProblem?, val isDamaged: Boolean, val era: Any?)

/** A read or write that did not run, because the database is not open. */
class DatabaseNotOpenException : IllegalStateException("the database is not open")

/**
 * The one door to the phone's database. Screens, start work and background work ask here first, so a
 * database that cannot open shows one message and never ends the process. It only opens and reads. It
 * never deletes, resets or renames the file, because some of its rows cannot be made again.
 *
 * [open] opens and reads the database, or throws. Its argument is true after a failure, when the whole
 * file is worth checking. [problemOf] explains a failure. [failureOf] sorts a database error, and is
 * null for any other error.
 *
 * A failed read closes the gate. A failed write goes back to its caller and the gate stays open, since
 * the saved rows still read. Only a write that found damage makes the gate check the file, once per
 * open, and that check decides. A busy database never closes the gate and never fails an open.
 *
 * [log] gets class names only, a message could name a file.
 */
class DatabaseGate(
    private val open: suspend (wholeFile: Boolean) -> Unit,
    private val problemOf: suspend (Throwable) -> DatabaseProblem = { DatabaseProblem.OTHER },
    private val failureOf: (Throwable) -> DatabaseFailure? = { DatabaseFailure.OTHER },
    private val log: (String) -> Unit = {},
    /** Where an open runs and where a caller's wait is timed. */
    private val context: CoroutineContext = Dispatchers.Default,
    /** Another value once the file may be another one, as when another tab had it. An answer that spans two of them is none. */
    private val era: () -> Any? = { null },
) {
    private val _state = MutableStateFlow<DatabaseState>(DatabaseState.Opening)
    val state: StateFlow<DatabaseState> = _state.asStateFlow()

    /** True when the last failure proved that the file is damaged or no database. An error that may pass is never enough. */
    @Volatile
    var isDamaged: Boolean = false
        private set

    private val opening = Mutex()

    /** Counts the opens, so a read that failed before the last one does not close the gate again. */
    @Volatile
    private var opens = 0

    /** The open whose whole file passed the check. Only used under [opening]. */
    private var checked = 0

    private val scope = CoroutineScope(context + SupervisorJob())
    private val starting = Mutex()

    /** The open that runs now, or the last one. Only used under [starting]. */
    private var running: Deferred<DatabaseAnswer?>? = null

    /** True when a [look] stopped waiting for [running], so its answer is still to be given. Only used under [starting]. */
    private var isOwed = false

    /** One waiter at a time asks again for a busy database, and the others wait behind it. */
    private val asking = Mutex()

    /**
     * Opens the database when it is not open, and answers whether it is open now. Only one open runs at
     * a time, and everyone who asks meanwhile takes its result. A caller waits [CALLER_LIMIT_MS] at most
     * and then gets false, while the open goes on. A busy database changes nothing.
     */
    suspend fun tryOpen(): Boolean = tryOpen(first = false)

    /**
     * Like [tryOpen], and answers what the try found. Null when it found nothing out, since the database was busy, the try takes
     * longer than a caller waits, or the file may have changed meanwhile. [state] then still says what an earlier try found, which is
     * no answer about the file of now. A failure found after the caller stopped waiting goes to the next look, once, while the file
     * is still that one. Else a check that ends between two looks would start over each time.
     */
    suspend fun look(): DatabaseAnswer? {
        if (_state.value == DatabaseState.Open) return DatabaseAnswer(null, isDamaged = false, era())
        owed()?.let { return it }
        return openNow(first = false, isLook = true)
    }

    private suspend fun owed(): DatabaseAnswer? = starting.withLock {
        val late = running?.takeIf { isOwed && it.isCompleted } ?: return@withLock null
        isOwed = false
        late.await()?.takeIf { it.problem != null && it.era == era() }
    }

    /** With [first] nothing starts after a failure, so a reader that came late never tries again by itself. */
    private suspend fun tryOpen(first: Boolean): Boolean {
        if (_state.value == DatabaseState.Open) return true
        openNow(first)
        return _state.value == DatabaseState.Open
    }

    private suspend fun openNow(first: Boolean, isLook: Boolean = false): DatabaseAnswer? = withContext(context) {
        val open = starting.withLock {
            running?.takeIf { it.isActive }
                ?: if (first && _state.value != DatabaseState.Opening) {
                    null
                } else {
                    scope.async { openOnce() }.also {
                        running = it
                        isOwed = false
                    }
                }
        } ?: return@withContext null
        val isOver = withTimeoutOrNull(CALLER_LIMIT_MS) { open.join() } != null
        if (isLook) starting.withLock { if (running === open) isOwed = !isOver }
        if (isOver) open.await() else null
    }

    private suspend fun openOnce(): DatabaseAnswer? = opening.withLock {
        val before = _state.value
        val began = era()
        if (before == DatabaseState.Open) return DatabaseAnswer(null, isDamaged = false, began)
        if (before is DatabaseState.Failed) _state.value = before.copy(retrying = true)
        try {
            open(before is DatabaseState.Failed)
            opens++
            _state.value = DatabaseState.Open
            DatabaseAnswer(null, isDamaged = false, began)
        } catch (e: CancellationException) {
            _state.value = before
            null
        } catch (e: Exception) {
            if (failureOf(e) == DatabaseFailure.BUSY) {
                _state.value = before
                null
            } else {
                DatabaseAnswer(fail(e), isDamaged, began).takeIf { era() == began }
            }
        }
    }

    /**
     * Waits until the database is open. The first caller opens it, and after a failure only [tryOpen]
     * tries again. While the database is busy the pause doubles up to [LONGEST_PAUSE_MS], and an open
     * from elsewhere ends it at once.
     */
    suspend fun awaitOpen() {
        if (_state.value == DatabaseState.Opening) {
            asking.withLock {
                var pause = BUSY_WAIT_MS
                while (_state.value == DatabaseState.Opening && !tryOpen(first = true)) {
                    withTimeoutOrNull(pause) { _state.first { it != DatabaseState.Opening } }
                    pause = minOf(pause * 2, LONGEST_PAUSE_MS)
                }
            }
        }
        _state.first { it == DatabaseState.Open }
    }

    /**
     * [source] once the database is open. A read that fails later closes the gate, and [source] starts
     * again after the next open, so a collector without its own error handling never sees the failure.
     */
    fun <T> whileOpen(source: Flow<T>): Flow<T> = flow {
        var pause = BUSY_WAIT_MS
        while (true) {
            awaitOpen()
            val seen = opens
            var failure: Throwable? = null
            emitAll(source.onEach { pause = BUSY_WAIT_MS }.catch { e -> if (isOurs(e)) failure = e else throw e })
            val e = failure ?: return@flow
            if (failureOf(e) == DatabaseFailure.BUSY) {
                delay(pause)
                pause = minOf(pause * 2, LONGEST_PAUSE_MS)
            } else {
                close(e, seen)
            }
        }
    }

    /**
     * One read. It opens the database first when nothing has, and throws [DatabaseNotOpenException]
     * without touching the file while it cannot open. A failure closes the gate, unless the database was
     * only busy, and still reaches the caller.
     */
    suspend fun <T> read(block: suspend () -> T): T = guarded(block) { e, failure, seen ->
        if (failure != DatabaseFailure.BUSY) close(e, seen)
    }

    /** One write, opened like [read]. A failure reaches the caller, and only damage the check confirms closes the gate. */
    suspend fun <T> write(block: suspend () -> T): T = guarded(block) { _, failure, seen ->
        if (failure == DatabaseFailure.DAMAGE) check(seen)
    }

    /** [block] for a caller with nowhere to send a database error, such as a tap. False when the database could not do it. */
    suspend fun attempt(block: suspend () -> Unit): Boolean = try {
        block()
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        if (!isOurs(e)) throw e
        false
    }

    private suspend fun <T> guarded(block: suspend () -> T, onFailure: suspend (Exception, DatabaseFailure, seen: Int) -> Unit): T {
        if (_state.value == DatabaseState.Opening) tryOpen(first = true)
        if (_state.value != DatabaseState.Open) throw DatabaseNotOpenException()
        val seen = opens
        return try {
            block()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failureOf(e)?.let { onFailure(e, it, seen) }
            throw e
        }
    }

    private fun isOurs(e: Throwable): Boolean = e is DatabaseNotOpenException || failureOf(e) != null

    /** Closes the gate for a failure of the open numbered [seen], unless it is closed or was opened again. */
    private suspend fun close(e: Throwable, seen: Int) = opening.withLock {
        if (_state.value == DatabaseState.Open && opens == seen) fail(e)
    }

    /** Checks the whole file of the open numbered [seen], once, and closes the gate when that fails. */
    private suspend fun check(seen: Int) = opening.withLock {
        if (_state.value != DatabaseState.Open || opens != seen || checked == seen) return@withLock
        try {
            open(true)
            checked = seen
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            if (failureOf(e) != DatabaseFailure.BUSY) fail(e)
        }
    }

    private suspend fun fail(e: Throwable): DatabaseProblem {
        log("database not open, ${e::class.simpleName}")
        val problem = problemOf(e)
        isDamaged = failureOf(e) == DatabaseFailure.DAMAGE
        _state.value = DatabaseState.Failed(problem)
        return problem
    }

    private companion object {
        /** The first pause of a waiting reader before it asks a busy database again. */
        const val BUSY_WAIT_MS = 1_000L

        const val LONGEST_PAUSE_MS = 30_000L

        /** The longest one caller waits for an open, below the ten seconds Android gives a receiver. */
        const val CALLER_LIMIT_MS = 8_000L
    }
}
