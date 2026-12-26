@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.storage

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.await
import kotlin.js.Promise

/**
 * Asks the browser not to delete this site's files on its own, and returns whether it agreed. Without it a browser may
 * delete them when space runs low, and Safari after 7 days of use without a visit. The person can always delete them.
 *
 * Firefox asks the person, so call it from a button. Chrome and Safari decide by themselves and may say no at first
 * and yes later. False where the browser has no such call.
 */
suspend fun askToKeepStorage(): Boolean = answer(::persist)

/** Whether the browser already agreed, without asking. */
suspend fun isStorageKept(): Boolean = answer(::persisted)

private suspend fun answer(ask: () -> Promise<JsBoolean>): Boolean = try {
    ask().await<JsBoolean>().toBoolean()
} catch (e: CancellationException) {
    throw e
} catch (_: Throwable) {
    false
}

/**
 * The space of this site in [OpfsFiles]. The browser gives an estimate only, so a write can still find the storage full.
 * It takes no lock and opens no worker, except [usage], which lists the files.
 *
 * @param paths the folders of [files] that hold each class.
 */
class WebStorageBudget(private val files: OpfsFiles, private val paths: Map<String, StorageClass>) : StorageBudget {
    override suspend fun freeBytes(cls: StorageClass): Long = try {
        freeEstimate().await<JsNumber>().toDouble().toLong()
    } catch (e: CancellationException) {
        throw e
    } catch (_: Throwable) {
        throw StorageException("the browser gives no estimate of its storage")
    }

    /** A browser has no such call. */
    override suspend fun reserve(cls: StorageClass, bytes: Long) = Unit

    override suspend fun usage(): Map<StorageClass, Long> {
        val sums = HashMap<StorageClass, Long>()
        for ((path, cls) in paths) sums[cls] = (sums[cls] ?: 0) + files.list(path).values.sum()
        return sums
    }
}

private fun persist(): Promise<JsBoolean> = js("navigator.storage.persist()")

private fun persisted(): Promise<JsBoolean> = js("navigator.storage.persisted()")

private fun freeEstimate(): Promise<JsNumber> = js("navigator.storage.estimate().then(({ quota, usage }) => Math.max(0, quota - usage))")
