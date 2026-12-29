package space.opensensor.data.local.database

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.OpfsArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.archive.RoomArchiveIndex
import space.opensensor.data.archive.toRecord
import space.opensensor.data.history.HistoryOrchestrator
import space.opensensor.storage.MemoryFiles
import space.opensensor.storage.OpfsFiles
import space.opensensor.storage.StorageException
import space.opensensor.storage.WebStorageException
import space.opensensor.storage.WebStorageProblem
import kotlin.coroutines.AbstractCoroutineContextElement
import kotlin.coroutines.CoroutineContext

/** How a deletion of a [WebArchiveDeleter] ended. */
enum class DeleteResult {
    /** All of it is gone. */
    DONE,

    /**
     * The files and rows are gone from the app and never come back. But the name of the sensor and some of its averages can still
     * be read in the file of the database by somebody who searches this computer for them. That file was not written anew yet, or
     * the browser had no room or memory for it. [WebArchiveDeleter.clearTraces] and the next deletion try it. Nothing else waits for it.
     */
    TRACES_LEFT,

    /** An import, another write or another deletion runs. Nothing changed. */
    BUSY,

    /** Another tab has the files. This call changed nothing. */
    IN_USE,

    /**
     * The files did not open, so this call changed nothing. Nobody can tell whether an earlier deletion is still noted. If one is, it
     * goes on once they open.
     */
    NOT_OPEN,

    /**
     * It was cut short, or the browser does not say whether it stored the start or the end of it. Some of it may be gone.
     * [WebArchiveDeleter.finish] ends it, and so does the next write or the next page. When it was cut before it was noted, nothing is
     * gone and nothing goes later.
     */
    UNFINISHED,

    /** The recordings are not the ones the person was asked about, such as after an import. Nothing changed, and nothing goes later. */
    CHANGED,

    /** It surely did not begin. Nothing changed, and nothing goes later. */
    FAILED,
}

/** Which recordings these are, the SHA-256 of each by its key. */
fun recordings(records: List<ArchiveRecord>): Map<ArchiveKey, String> = records.associate { it.key to it.sha256 }

/**
 * Deletes one sensor or everything from the browser, for a person who asked for it. Make one for each page. Only the web app has
 * it. The phones have no way to remove a whole sensor, and their archive ports none to remove a file.
 *
 * - **Writes and deletions keep apart.** The page gets its [store] and [index] here, and both refuse to add anything outside
 *   [whileWriting]. A deletion meanwhile is [DeleteResult.BUSY]. It waits for a pass of [history], which begins again by itself.
 * - **A deletion that was cut short is finished.** It is noted in the browser's storage first and until its end. [OpfsFiles] finishes a
 *   deletion of everything when it opens. [finish] finishes the one of a sensor, and [whileWriting] does it too.
 * - **No "removed" mark stays**, so the same files can be added again.
 * - **What is gone cannot be read any more**, from the free part of the database either, unless the answer is
 *   [DeleteResult.TRACES_LEFT].
 *
 * @param derivedRoot where the day files lie in memory, `DerivedStore.root`.
 * @param history is asked for only when something is deleted, since it is made with [store] and [index].
 */
class WebArchiveDeleter(
    private val files: OpfsFiles,
    private val database: WebDatabase,
    private val derivedRoot: String,
    private val history: () -> HistoryOrchestrator,
    private val log: (String) -> Unit = {},
) {
    val store: ArchiveStore = GuardedStore(OpfsArchiveStore(files))
    val index: ArchiveIndex = GuardedIndex(RoomArchiveIndex(database.daos.archivedFiles))

    /** Held by a deletion, and for a moment by a write that begins. */
    private val turn = Mutex()
    private var writes = 0

    /** Everything was removed, but the new database is not there yet. */
    private var needsDatabase = false

    /**
     * Runs [block], which may add recordings, such as an import or the `StorageJanitor`. It waits for a deletion that runs, and
     * finishes one that was cut short. [DeleteResult.TRACES_LEFT] stops no write. Throws a [StorageException] and does not run
     * [block] when the files are not open or that fails, since what [block] adds would go with the rest of the deletion.
     */
    suspend fun <T> whileWriting(block: suspend () -> T): T {
        if (isWriting()) return block()
        turn.withLock {
            files.open()
            if (!finishNow().isGone) throw StorageException("a deletion is not finished")
            writes++
        }
        try {
            return withContext(Writing()) { block() }
        } finally {
            writes--
        }
    }

    /**
     * Ends a deletion that was cut short. [DeleteResult.DONE] also when there is nothing to end. Call it once the files are open,
     * before a list is shown. After [DeleteResult.TRACES_LEFT] call [clearTraces] once the list is there.
     */
    suspend fun finish(): DeleteResult = alone { finishNow() }

    /**
     * Clears what [DeleteResult.TRACES_LEFT] left, [DeleteResult.DONE] also when there is nothing to clear. It can take seconds and much
     * memory, and imports and lists wait for it. So call it when the page has shown its list, never before. A phone may end the page for
     * that memory, so after [MAX_TRIES] tries only the next deletion tries again. A full storage does not count as a try.
     */
    suspend fun clearTraces(): DeleteResult = alone {
        open() ?: attempt {
            val (traces, things) = files.deletions().partition(::isTraces)
            val tries = traces.maxOfOrNull { it.drop(TRACES.length).toIntOrNull() ?: 0 }
            when {
                needsDatabase || things.isNotEmpty() -> DeleteResult.UNFINISHED
                tries == null -> DeleteResult.DONE
                tries >= MAX_TRIES || !database.gate.tryOpen() -> DeleteResult.TRACES_LEFT
                else -> withContext(NonCancellable) {
                    files.endDeletion(*traces.toTypedArray(), instead = "$TRACES${tries + 1}")
                    compact(tries + 1)
                }
            }
        }
    }

    /**
     * Deletes the recordings of [thing], every row about it and what was derived from them. With [asked], its recordings as
     * [recordings] of the list a person saw, it is [DeleteResult.CHANGED] and deletes nothing once they are other ones.
     */
    suspend fun deleteThing(thing: String, asked: Map<ArchiveKey, String>? = null): DeleteResult {
        require(ArchiveLayout.isSafeThing(thing)) { "no name of a sensor" }
        return alone {
            open() ?: history().derivePass {
                val opened = files.opened
                // Without its rows the deletion could not end, and a damaged database would leave them for good.
                refusal(thing, asked) ?: withContext(NonCancellable) { removeThing(thing, compact = true, only = opened) }
            }
        }
    }

    /**
     * Deletes the recordings and the database. The page goes on with the same objects, and its open lists turn empty.
     * With [only] it is [DeleteResult.FAILED] once they may be other ones, since another tab had them or this page made a new database.
     * With [asked] it needs an open database, and is [DeleteResult.CHANGED] once the recordings are other ones, as for [deleteThing].
     */
    suspend fun deleteEverything(only: DatabaseEra? = null, asked: Map<ArchiveKey, String>? = null): DeleteResult = alone {
        open() ?: history().derivePass {
            val opened = only?.opened ?: files.opened
            if (asked != null) refusal(null, asked)?.let { return@derivePass it }
            // Refused before the worker of the database ends, and once more by [OpfsFiles.removeEverything] in the step that removes.
            if (only != null && only != database.era) return@derivePass DeleteResult.FAILED
            withContext(NonCancellable) {
                val needed = needsDatabase
                var began = true
                val result = attempt {
                    database.startAgain {
                        needsDatabase = true
                        began = files.removeEverything(opened)
                        if (!began) needsDatabase = needed
                    }
                    needsDatabase = false
                    MemoryFiles.shared.delete(derivedRoot)
                    DeleteResult.DONE
                }
                // Nothing was removed, whatever became of the worker after that.
                if (began) result else DeleteResult.FAILED
            }
        }
    }

    /**
     * Why nothing is deleted, or null when the database is open and holds just what was [asked] about. No recording comes after this answer,
     * since [turn] is held, and another tab can add one only when this page gave its lock back. Then the step that removes refuses.
     */
    private suspend fun refusal(thing: String?, asked: Map<ArchiveKey, String>?): DeleteResult? {
        if (!database.gate.tryOpen()) return notRead(thing)
        if (asked == null) return null
        val now = try {
            (if (thing == null) index.things() else listOf(thing)).flatMap { database.daos.archivedFiles.forThing(it) }.map { it.toRecord() }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("recordings not read, ${e::class.simpleName}")
            return notRead(thing)
        }
        return if (recordings(now) == asked) null else DeleteResult.CHANGED
    }

    /** An earlier deletion may have begun. */
    private suspend fun notRead(thing: String?): DeleteResult = attempt {
        val began = if (thing == null) needsDatabase || !files.deletions().all(::isTraces) else thing in files.deletions()
        if (began) DeleteResult.UNFINISHED else DeleteResult.FAILED
    }

    private suspend fun alone(block: suspend () -> DeleteResult): DeleteResult {
        if (!turn.tryLock()) return DeleteResult.BUSY
        try {
            return if (writes > 0) DeleteResult.BUSY else block()
        } finally {
            turn.unlock()
        }
    }

    /** Opens the files, or says why nothing can be deleted now. */
    private suspend fun open(): DeleteResult? = try {
        files.open()
        null
    } catch (e: WebStorageException) {
        when {
            e.problem == WebStorageProblem.IN_USE -> DeleteResult.IN_USE
            needsDatabase -> DeleteResult.UNFINISHED
            else -> DeleteResult.NOT_OPEN
        }
    }

    private suspend fun finishNow(): DeleteResult {
        open()?.let { return it }
        return attempt {
            if (needsDatabase) {
                database.startAgain {}
                needsDatabase = false
                MemoryFiles.shared.delete(derivedRoot)
            }
            // Taken before the names are read. Once another tab had the files it may have ended these deletions and added recordings.
            val opened = files.opened
            val (traces, things) = files.deletions().partition(::isTraces)
            for (thing in things) {
                val result = history().derivePass { withContext(NonCancellable) { removeThing(thing, compact = false, only = opened) } }
                if (!result.isGone) return DeleteResult.UNFINISHED
            }
            if (traces.isEmpty() && things.isEmpty()) DeleteResult.DONE else DeleteResult.TRACES_LEFT
        }
    }

    /**
     * The files go first, which also makes room for the database to be written anew. Files and rows go only while [OpfsFiles.opened]
     * is still [only].
     */
    private suspend fun removeThing(thing: String, compact: Boolean, only: Int): DeleteResult = attempt {
        if (!files.removeFolders(thing, ArchiveLayout.thingDir(thing), ArchiveLayout.partialThingDir(thing), only = only)) return DeleteResult.FAILED
        MemoryFiles.shared.delete("$derivedRoot/$thing")
        database.removeThing(thing, only)
        // The deletion ends here and its name goes from the note, since the next step can end the page. Only that step is still noted.
        val tries = if (compact) 1 else 0
        files.endDeletion(thing, *files.deletions().filter(::isTraces).toTypedArray(), instead = "$TRACES$tries")
        if (compact) compact(tries) else DeleteResult.TRACES_LEFT
    }

    /** Writes the database anew. This try is noted already as the last one of [tries]. */
    private suspend fun compact(tries: Int): DeleteResult {
        val noted = "$TRACES$tries"
        try {
            database.compact()
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("database not written anew, ${e::class.simpleName}")
            if (isDiskFull(e)) attempt { DeleteResult.TRACES_LEFT.also { files.endDeletion(noted, instead = "$TRACES${tries - 1}") } }
            return DeleteResult.TRACES_LEFT
        }
        files.endDeletion(noted)
        return DeleteResult.DONE
    }

    private val DeleteResult.isGone get() = this == DeleteResult.DONE || this == DeleteResult.TRACES_LEFT

    private inline fun attempt(block: () -> DeleteResult): DeleteResult = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("deletion cut short, ${e::class.simpleName}")
        DeleteResult.UNFINISHED
    }

    private class Writing : AbstractCoroutineContextElement(Writing) {
        companion object : CoroutineContext.Key<Writing>
    }

    private suspend fun isWriting() = currentCoroutineContext()[Writing] != null

    private suspend fun checkWriting() = check(isWriting()) { "a write outside whileWriting" }

    private inner class GuardedStore(private val store: ArchiveStore) : ArchiveStore by store {
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter {
            checkWriting()
            return store.openPartial(key, meta)
        }

        override suspend fun commit(key: ArchiveKey) {
            checkWriting()
            store.commit(key)
        }
    }

    private inner class GuardedIndex(private val index: ArchiveIndex) : ArchiveIndex by index {
        override suspend fun put(record: ArchiveRecord) {
            checkWriting()
            index.put(record)
        }

        override suspend fun putIfAbsent(record: ArchiveRecord): Boolean {
            checkWriting()
            return index.putIfAbsent(record)
        }
    }

    private companion object {
        /** Noted while the file of the database still has to be written anew, with the number of tries. No sensor has such a name. */
        const val TRACES = "~"
        const val MAX_TRIES = 3

        fun isTraces(name: String) = name.startsWith(TRACES)
    }
}
