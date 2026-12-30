package space.opensensor.storage

/**
 * A storage write that did not reach the disk as asked. Messages name the step, never the path:
 * archive paths carry thing ids (AGENTS.md).
 *
 * @property outOfSpace true only when it failed because the storage is full, as [cause] tells by default.
 */
open class StorageException(
    message: String,
    cause: Throwable? = null,
    val outOfSpace: Boolean = cause != null && isOutOfSpace(cause),
) : Exception(message, cause)

/**
 * A no-replace commit found its destination already there. The existing file is untouched and the
 * source is left in place for the caller to discard. In the sync engine this is the waiter's path:
 * another writer verified and committed the same file first.
 */
class AlreadyCommitted : StorageException("destination already exists, nothing was replaced")

/**
 * True when [error] or one of its causes is a full storage, by [StorageException.outOfSpace] or by the message of a
 * plain platform error (POSIX `ENOSPC`, "No space left on device"). Any other [StorageException] is not.
 */
fun isOutOfSpace(error: Throwable): Boolean {
    var t: Throwable? = error
    var depth = 0
    while (t != null && depth++ < 8) {
        if (t is StorageException && t.outOfSpace) return true
        val m = t.message.orEmpty()
        if ("ENOSPC" in m || m.contains("No space left", ignoreCase = true)) return true
        t = t.cause
    }
    return false
}
