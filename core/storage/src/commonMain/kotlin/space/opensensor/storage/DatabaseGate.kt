package space.opensensor.storage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock

/** Why the phone's database did not open, as far as a person can act on it. */
enum class DatabaseProblem {
    /** The phone has no room left. */
    STORAGE_FULL,

    /** A newer build of the app wrote it. */
    NEWER_VERSION,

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

/**
 * The one door to the phone's database. Screens, start work and background work ask here first, so a
 * database that cannot open shows one message and never ends the process. It only opens and reads. It
 * never deletes, resets or renames the file, because some of its rows cannot be made again.
 *
 * [open] opens and reads the database, or throws. Its argument is true after a failure, when the whole
 * file is worth checking. [problemOf] explains a failure. [isDatabaseError] tells a failed read from
 * any other error in [whileOpen]. [log] gets class names only, a message could name a file.
 */
class DatabaseGate(
    private val open: suspend (wholeFile: Boolean) -> Unit,
    private val problemOf: suspend (Throwable) -> DatabaseProblem = { DatabaseProblem.OTHER },
    private val isDatabaseError: (Throwable) -> Boolean = { true },
    private val log: (String) -> Unit = {},
) {
    private val _state = MutableStateFlow<DatabaseState>(DatabaseState.Opening)
    val state: StateFlow<DatabaseState> = _state.asStateFlow()

    private val opening = Mutex()

    /** Tries once when the database is not open, and answers whether it is open now. */
    suspend fun tryOpen(): Boolean = opening.withLock {
        val before = _state.value
        if (before == DatabaseState.Open) return true
        if (before is DatabaseState.Failed) _state.value = before.copy(retrying = true)
        try {
            open(before is DatabaseState.Failed)
            _state.value = DatabaseState.Open
            true
        } catch (e: CancellationException) {
            _state.value = before
            throw e
        } catch (e: Exception) {
            fail(e)
            false
        }
    }

    /** Waits until the database is open. The first caller opens it, and after a failure only [tryOpen] tries again. */
    suspend fun awaitOpen() {
        if (_state.value == DatabaseState.Opening) tryOpen()
        _state.first { it == DatabaseState.Open }
    }

    /**
     * [source] once the database is open. A read that fails later closes the gate, and [source] starts
     * again after the next open, so a collector without its own error handling never sees the failure.
     */
    fun <T> whileOpen(source: Flow<T>): Flow<T> = flow {
        while (true) {
            awaitOpen()
            var failure: Throwable? = null
            emitAll(source.catch { e -> if (isDatabaseError(e)) failure = e else throw e })
            opening.withLock { fail(failure ?: return@flow) }
        }
    }

    private suspend fun fail(e: Throwable) {
        log("database not open, ${e::class.simpleName}")
        _state.value = DatabaseState.Failed(problemOf(e))
    }
}
