package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ArchiveWriters
import space.opensensor.archive.PrunedFile
import space.opensensor.archive.PrunedFiles
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.storage.StorageClass
import space.opensensor.storage.StorageRole
import space.opensensor.storage.StorageRoots
import space.opensensor.storage.StorageTree
import kotlin.time.Clock

/** UTC epoch days `[fromEpochDay, toEpochDay]`, both ends included. */
data class UtcDayRange(val fromEpochDay: Long, val toEpochDay: Long) {
    init {
        require(fromEpochDay <= toEpochDay) { "range ends before it starts" }
    }

    /** Start of the first day, inclusive, in nanoseconds. Saturates for days past the Long range. */
    val fromNs: Long get() = dayStartNs(fromEpochDay)

    /** Start of the day after the last one, exclusive, in nanoseconds. Saturates like [fromNs]. */
    val untilNs: Long get() = if (toEpochDay == Long.MAX_VALUE) Long.MAX_VALUE else dayStartNs(toEpochDay + 1)

    /**
     * True when [record] has a real or estimated span overlapping the range. A file the timeline cannot
     * place (no UTC rows and no estimate, or never indexed) is outside every range.
     */
    fun covers(record: ArchiveRecord): Boolean {
        val first = record.timelineFirstNs ?: return false
        val last = record.timelineLastNs ?: return false
        return last >= fromNs && first < untilNs
    }

    private companion object {
        /** The last epoch day whose start still fits a Long of nanoseconds, in 2262. */
        const val MAX_DAY = Long.MAX_VALUE / ThingDays.DAY_NS

        fun dayStartNs(day: Long): Long = when {
            day > MAX_DAY -> Long.MAX_VALUE
            day < -MAX_DAY -> Long.MIN_VALUE
            else -> day * ThingDays.DAY_NS
        }
    }
}

/**
 * Removes device files in the old layout ([UtcColumns.isLegacyLayout]) from the phone archive, from
 * Settings › Storage. Phone only. Nothing is sent to a device and its card is never touched. Each
 * removed file leaves a [PrunedFile] in [ArchiveWriters.pruned] of [writers], so a later sync
 * skips it while the device still lists it at the same size. Clearing them lets the next sync download
 * those files again.
 *
 * [plan] is the dry run, it reads each footer and changes nothing. [remove] works through a plan one
 * file at a time under the writer lease of that file in [writers], so a sync of the same file waits,
 * and once it runs the engine finds the tombstone before `OPEN` and skips the file. It checks the file
 * is still old, then under the thing gate re-reads the live record, writes the [PrunedFile], removes
 * the index record and deletes the final file. Repair, sync and the janitor take the same gate, so
 * none of them writes the record back in between. A crash between the record and
 * the file leaves a final file without a record, which the startup janitor adopts again, so the
 * archive never holds a record for a missing file. A delete that fails puts the record back and
 * drops the [PrunedFile].
 *
 * On a phone with no space left the mark may not fit ([isDiskFull]). Then the file goes first and its
 * mark follows into the space it left, at once or at the end of the run. The same checks pass before,
 * so only a file the person chose is ever deleted. One that stays without its mark is counted apart
 * ([Report.mayReturn]). When the phone stops in between, the startup janitor drops the record of the
 * missing file, and a later sync downloads the file again when the sensor still has it.
 *
 * Cancellation is honoured between files only. Each file's steps, from the record removal to the
 * re-adopt check, finish under [NonCancellable], and [afterRemoval] runs for the files already removed
 * even when the caller is cancelled.
 *
 * Logs carry counts and exception class names only, never paths or thing ids.
 */
class LegacyFileCleanup(
    private val store: ArchiveStore,
    private val index: ArchiveIndex,
    private val roots: StorageRoots,
    private val tree: StorageTree,
    /** The archive's one set of writer gates, shared with sync, repair and the janitor. */
    private val writers: ArchiveWriters,
    private val io: CoroutineDispatcher,
    /** Rebuilds the derived days of the removed files, per thing. */
    private val afterRemoval: suspend (Map<String, Set<Long>>) -> Unit = {},
    private val log: (String) -> Unit = {},
    private val nowEpochMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** Whether a failed write of the index or of a mark says itself that the disk is full. In doubt false, which keeps the file. */
    private val isDiskFull: (Throwable) -> Boolean = { false },
) {
    private val pruned: PrunedFiles get() = writers.pruned

    /** Old layout files the dry run found. [skipped] counts files whose footer could not be read, which are kept. */
    data class Plan(val keys: List<ArchiveKey>, val bytes: Long, val things: Int, val skipped: Int) {
        val files: Int get() = keys.size
    }

    data class Report(
        val removed: Int = 0,
        val bytes: Long = 0,
        /** Files left in place, no longer old, changed or gone since the plan, or unreadable. */
        val kept: Int = 0,
        /** Files whose record removal or delete threw. The file stays, with its record put back when that worked. */
        val failed: Int = 0,
        /** True when [afterRemoval] threw. The files are gone, History catches up on its next rebuild. */
        val rebuildFailed: Boolean = false,
        /** Files that went on a full phone without their mark, so a later sync may download them again. Not in [removed]. */
        val mayReturn: Int = 0,
    )

    private sealed interface Outcome {
        class Removed(val record: ArchiveRecord) : Outcome

        data object Kept : Outcome

        data object Failed : Outcome
    }

    /** Every old layout file with rows in [range]. */
    suspend fun plan(range: UtcDayRange): Plan = planOf(range::covers)

    /** Every old layout file in the whole archive, those without a date included. Its own call, so a missing range never means it. */
    suspend fun planEveryDate(): Plan = planOf { true }

    private suspend fun planOf(covered: (ArchiveRecord) -> Boolean): Plan {
        val keys = ArrayList<ArchiveKey>()
        var bytes = 0L
        var skipped = 0
        val things = HashSet<String>()
        val unreadable = UnreadableLog()
        for (record in index.observeAll().first()) {
            if (!covered(record)) continue
            when (isLegacy(record.key, unreadable)) {
                true -> {
                    keys += record.key
                    bytes += record.bytes
                    things += record.thing
                }
                false -> Unit
                null -> skipped++
            }
        }
        log("old file cleanup: found ${keys.size} files in ${things.size} things, skipped $skipped")
        return Plan(keys, bytes, things.size, skipped)
    }

    /**
     * The UTC days the phone archive spans, from the first to the last day any file has rows on. Null
     * when no file can be placed in time. Settings limits its date picker to these days.
     */
    suspend fun archiveDays(): UtcDayRange? {
        var first = Long.MAX_VALUE
        var last = Long.MIN_VALUE
        for (record in index.observeAll().first()) {
            val f = record.timelineFirstNs ?: continue
            val l = record.timelineLastNs ?: continue
            if (f < first) first = f
            if (l > last) last = l
        }
        return if (first <= last) UtcDayRange(ThingDays.dayOf(first), ThingDays.dayOf(last)) else null
    }

    /** Removes the files of [plan] that are still old. */
    suspend fun remove(plan: Plan): Report {
        var report = Report()
        val removed = ArrayList<ArchiveRecord>()
        val unsettled = ArrayList<ArchiveRecord>()
        val unreadable = UnreadableLog()
        try {
            for (key in plan.keys) {
                currentCoroutineContext().ensureActive()
                report = when (val outcome = writers.withWriter(key) { removeOne(key, unreadable, removed, unsettled) }) {
                    is Outcome.Removed -> report.copy(removed = report.removed + 1, bytes = report.bytes + outcome.record.bytes)
                    Outcome.Kept -> report.copy(kept = report.kept + 1)
                    Outcome.Failed -> report.copy(failed = report.failed + 1)
                }
            }
        } finally {
            // The whole run may have left room for the marks that found none. A file a sync brought back meanwhile keeps its row.
            withContext(NonCancellable) {
                for (record in unsettled) {
                    val settled = writers.withWriter(record.key) { writers.withThing(record.thing) { store.exists(record.key) || settle(record) } }
                    if (!settled) report = report.copy(removed = report.removed - 1, bytes = report.bytes - record.bytes, mayReturn = report.mayReturn + 1)
                }
            }
            // The files already removed get their days rebuilt, also when the caller was cancelled.
            if (removed.isNotEmpty() && !withContext(NonCancellable) { rebuild(removed) }) report = report.copy(rebuildFailed = true)
        }
        log(
            "old file cleanup: removed ${report.removed}, kept ${report.kept}, failed ${report.failed}, " +
                "rebuild failed ${report.rebuildFailed}, without a mark ${report.mayReturn}",
        )
        return report
    }

    /** Runs [afterRemoval] for the things and days of [removed]. False when it threw. */
    private suspend fun rebuild(removed: List<ArchiveRecord>): Boolean {
        val days = HashMap<String, Set<Long>>()
        for (r in removed) days[r.thing] = days[r.thing].orEmpty()
        days.putAll(ThingDays.of(removed))
        return try {
            afterRemoval(days)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("old file cleanup: rebuild failed: ${e::class.simpleName}")
            false
        }
    }

    /**
     * One file, under its lease. The checks may be cancelled, the removal itself runs to its end under the
     * gate and adds the record to [removed] there, so a cancellation that discards the result still
     * rebuilds its days.
     */
    private suspend fun removeOne(
        key: ArchiveKey,
        unreadable: UnreadableLog,
        removed: MutableList<ArchiveRecord>,
        unsettled: MutableList<ArchiveRecord>,
    ): Outcome {
        val checked = index.get(key) ?: return Outcome.Kept
        if (isLegacy(key, unreadable) != true) return Outcome.Kept
        val path = finalPath(key) ?: return Outcome.Kept
        return withContext(NonCancellable) { writers.withThing(key.thing) { drop(key, checked, path, removed, unsettled) } }
    }

    /** Under the gate. The live record must still be the [checked] file, else the file is kept. */
    private suspend fun drop(
        key: ArchiveKey,
        checked: ArchiveRecord,
        path: String,
        removed: MutableList<ArchiveRecord>,
        unsettled: MutableList<ArchiveRecord>,
    ): Outcome {
        val record = try {
            index.get(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("old file cleanup: record check failed: ${e::class.simpleName}")
            return Outcome.Failed
        }
        if (record == null || record.bytes != checked.bytes || record.crc32 != checked.crc32) return Outcome.Kept
        var marked = true
        try {
            pruned.put(mark(record))
            index.remove(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("old file cleanup: removed mark failed: ${e::class.simpleName}")
            if (!isDiskFull(e)) {
                restore(record)
                return Outcome.Failed
            }
            marked = false
        }
        try {
            withContext(io) { tree.delete(path) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("old file cleanup: delete failed: ${e::class.simpleName}")
            restore(record)
            return Outcome.Failed
        }
        if (!marked && !settle(record)) unsettled += record
        removed += record
        // The startup janitor may have adopted the file between the two steps. The file is gone, so its record goes too.
        try {
            if (index.get(key) != null && !store.exists(key)) index.remove(key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("old file cleanup: re-adopt check failed: ${e::class.simpleName}")
        }
        return Outcome.Removed(record)
    }

    private fun mark(record: ArchiveRecord) = PrunedFile(record.thing, record.name, record.bytes, record.crc32, nowEpochMs())

    /**
     * Drops the row of a file that went before its mark could be written, then writes the mark, into the
     * space the file left. The row goes first, since a row without a file would claim the phone still
     * holds it. Without the mark the sensor only offers the file again. False when a step failed.
     */
    private suspend fun settle(record: ArchiveRecord): Boolean = try {
        index.remove(record.key)
        pruned.put(mark(record))
        true
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        log("old file cleanup: removed mark failed after the delete: ${e::class.simpleName}")
        false
    }

    /**
     * Puts [record] back after a failed delete and drops its [PrunedFile], so sync treats the file as
     * held again. When the record put throws too, the startup janitor adopts the file again.
     */
    private suspend fun restore(record: ArchiveRecord) {
        try {
            index.putIfAbsent(record)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("old file cleanup: record restore failed: ${e::class.simpleName}")
        }
        try {
            pruned.remove(record.key)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("old file cleanup: removed mark drop failed: ${e::class.simpleName}")
        }
    }

    /**
     * The absolute path of the final copy, only when it sits below the Durable archive root. Anything
     * else is refused, so this class can never reach a cache, a partial or another role's files.
     */
    private fun finalPath(key: ArchiveKey): String? {
        val root = roots[StorageRole.Archive] ?: return null
        val path = "$root/${key.thing}/${key.name}"
        if (!path.startsWith("$root/") || roots.classOf(path) != StorageClass.Durable) return null
        return path
    }

    /** Logs the class of the first unreadable footer of one run, so a broken archive does not flood the log. */
    private inner class UnreadableLog {
        private var logged = false

        fun note(e: Exception) {
            if (logged) return
            logged = true
            log("old file cleanup: unreadable footer: ${e::class.simpleName}")
        }
    }

    /** True or false from the footer, null when the file cannot be read. */
    private suspend fun isLegacy(key: ArchiveKey, unreadable: UnreadableLog): Boolean? = withContext(io) {
        try {
            ParquetFile.open(store.reader(key), key.name).use { UtcColumns.isLegacyLayout(it.metadata) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            unreadable.note(e)
            null
        }
    }
}
