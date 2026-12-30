package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ClockAnchor
import space.opensensor.archive.ClockAnchorStore
import space.opensensor.storage.DerivedQuota
import space.opensensor.storage.ioDispatcher
import kotlin.time.Clock

/** Brings derived history up to date after new files arrive, [HistoryDeriver] on both phones. */
fun interface HistoryRefresher {
    suspend fun deriveStale(): HistoryDeriver.Result

    /** After a sync, rebuilds only the days that files archived since [sinceEpochMs] touch. */
    suspend fun deriveAfterSync(sinceEpochMs: Long): HistoryDeriver.Result = deriveStale()

    /** Persist an accepted collection clock receipt without starting a history pass. */
    suspend fun persistClockAnchor(thing: String, boot: String, utcNs: Long, monotonicUs: Long) {}
}

/** Queues the stale days a post-sync pass skipped for a full pass under a charging constraint. */
fun interface DeriveBackfill {
    suspend fun schedule()
}

/**
 * The one derive pipeline of both phones. It keeps the aggregate tiers and the daily files in step
 * with the archive, one UTC thing-day at a time. A day is (re)built when the set of verified, indexed,
 * telemetry files that carry UTC rows overlapping it, or the template one of them resolves to, differs
 * from the [DeriveSignature] recorded in [days]. A late file or a newly served template rebuilds exactly
 * its days, and an unchanged day costs one string comparison.
 *
 * Pure caches. Dropping [days] and the derived tree and running [deriveStale] again gives the same rows.
 * A rule change can make every day stale at once, so [deriveStale] rebuilds a few days per pass
 * ([batchDays]), oldest first. After each batch the quota is applied and the next pass in line runs,
 * so a sync never waits for a year of days and the day files never grow far past their quota.
 * Nothing here writes to the archive. Passes come from several places (start, post-sync, worker,
 * Settings, export), and each runs through [HistoryOrchestrator.derivePass], one at a time and never
 * beside a backfill.
 */
class HistoryDeriver(
    private val store: ArchiveStore,
    private val index: ArchiveIndex,
    private val days: DerivedDays,
    private val derived: DerivedStore,
    /** The shared repair, which a pass has clear old time estimates first. */
    private val repair: ArchiveIndexRepair,
    private val clockAnchors: ClockAnchorStore,
    private val quota: DerivedQuota,
    /** Runs every pass of this class as one shared History pass, after any backfill in flight. */
    private val orchestrator: HistoryOrchestrator,
    private val templates: FileTemplates = FileTemplates.SERVED,
    private val backfill: DeriveBackfill = DeriveBackfill {},
    private val io: CoroutineDispatcher = ioDispatcher,
    private val log: (String) -> Unit = {},
    /** Lines a healthy pass writes, kept apart so a platform can log them at debug level. */
    private val debug: (String) -> Unit = {},
    private val nowEpochMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    /** The days one pass rebuilds before it trims the quota and lets another pass run. */
    private val batchDays: Int = BATCH_DAYS,
) : HistoryRefresher {
    /** [daysDeferred] counts stale days a post-sync pass left to [DeriveBackfill]. */
    data class Result(val daysChecked: Int, val daysRebuilt: Int, val rowsAggregated: Long, val daysDeferred: Int = 0)

    private val dailyBuilder = DailyDerivedBuilder(derived, store, templates)

    /** The shared [DeriveSignature] of [files], under the templates this deriver reads with. */
    fun signature(files: List<ArchiveRecord>): String = DeriveSignature.of(files, templates)

    /** Only the accepted receipt. It dates no file, so nothing derives after it. */
    override suspend fun persistClockAnchor(thing: String, boot: String, utcNs: Long, monotonicUs: Long) {
        clockAnchors.put(ClockAnchor(thing, boot, utcNs, monotonicUs))
    }

    override suspend fun deriveStale(): Result = deriveStale(null)

    /**
     * Keeps what was derived from [missing], recordings that are gone from the phone although nobody
     * removed them. Their averages may be the last copy, as after a phone transfer without the files. Each
     * day they are in waits until they are back, or until the sensor no longer has them ([releaseUnlisted]).
     * One without a time holds no day. Call it before their records are dropped and without holding a
     * gate, since it waits for the History pass in flight.
     */
    suspend fun keepDaysOf(missing: List<ArchiveRecord>) {
        if (missing.isEmpty()) return
        orchestrator.derivePass {
            withContext(io) {
                for ((thing, gone) in missing.groupBy { it.thing }) {
                    days.putRecords(
                        days.forThing(thing).mapNotNull { day ->
                            val names = gone.filter { it.mayBeIn(day.epochDay) }.map { it.name }
                            if (names.isEmpty()) null else day.keptFor(day.waitsFor + names)
                        },
                    )
                }
            }
        }
    }

    /** One whose index failed is in no day, but one of another format or without its file holds the days it had, the rule of [ThingDays.held]. */
    private fun ArchiveRecord.mayBeIn(epochDay: Long): Boolean {
        if (!isTelemetry || (!isIndexed && !awaitsIndex && !isOtherFormat && !isFileMissing)) return false
        val first = timelineFirstNs ?: return false
        val last = timelineLastNs ?: return false
        return epochDay in ThingDays.daysOf(first, last)
    }

    /**
     * A complete whole listing of [thing] named the files [listed]. A missing recording it left out is gone
     * for good, so no day waits for it any more. What the day holds still stays until a recording of it is
     * newer. It takes no History pass, so a sync never waits here for a rebuild.
     */
    suspend fun releaseUnlisted(thing: String, listed: Set<String>) {
        for (day in days.forThing(thing)) {
            val waits = day.waitsFor
            val still = waits intersect listed
            if (still.size < waits.size) days.replaceSignature(day, day.keptFor(still))
        }
    }

    /**
     * After the user removed recordings in Settings, brings the days [removed] names by thing up to date. A
     * kept day without any recording left is dropped too, since the user asked for its data to go.
     */
    suspend fun deriveAfterRemoval(removed: Map<String, Set<Long>>): Result {
        orchestrator.derivePass {
            withContext(io) {
                for ((thing, touched) in removed) {
                    val left = sourcesByDay(index.observeThing(thing).first()).keys
                    days.putRecords(days.forThing(thing).filter { it.isKept && it.epochDay in touched && it.epochDay !in left }.map { it.copy(sourceSignature = "") })
                }
            }
        }
        return deriveStale(removed.keys)
    }

    /**
     * The days of [known] that stay as they are. One that waits for a missing recording stays until all it
     * waits for are back, on the phone and indexed. One whose recording the sensor no longer has, or sent in a
     * format this app does not read, stays until one of its [sources] is newer than its last build.
     */
    private suspend fun keptDays(known: Collection<DerivedDayRecord>, files: List<ArchiveRecord>, sources: Map<Long, List<ArchiveRecord>>): Set<Long> {
        val kept = known.filter { it.isKept }
        if (kept.isEmpty()) return emptySet()
        val byName = files.associateBy { it.name }
        return kept.filter { day ->
            val waits = day.waitsFor.filterNot { byName[it]?.isOtherFormat == true }
            if (waits.isEmpty()) {
                sources[day.epochDay].orEmpty().none { it.syncedAtEpochMs > day.builtAtEpochMs }
            } else {
                waits.any { name ->
                    val record = byName[name]
                    record == null || !record.isIndexed || !store.exists(record.key)
                }
            }
        }.mapTo(HashSet()) { it.epochDay }
    }

    /**
     * True when [day], about to be built from [sources], stays as it is because one of them, or another of the
     * [files] of its thing that was in it, is missing on the phone while its record is still there. The day then
     * waits for it, as after [keepDaysOf].
     */
    private suspend fun keptForMissing(day: DerivedDayRecord?, sources: List<ArchiveRecord>, files: List<ArchiveRecord>): Boolean {
        if (day == null) return false
        val missing = sources.filter { !store.exists(it.key) } + files.filter { it.isFileMissing && it.mayBeIn(day.epochDay) }
        if (missing.isEmpty()) return false
        days.putRecords(listOf(day.keptFor(day.waitsFor + missing.map { it.name })))
        return true
    }

    /**
     * Rebuilds the days that files synced since [sinceEpochMs] touch, so a sync never pays for a
     * backfill. Any other stale day of those things goes to [backfill].
     */
    override suspend fun deriveAfterSync(sinceEpochMs: Long): Result {
        val result = deriveStale(null, touchedSinceEpochMs = sinceEpochMs)
        if (result.daysDeferred > 0) {
            log("deferred ${result.daysDeferred} stale thing-days to the charging backfill")
            backfill.schedule()
        }
        return result
    }

    /**
     * Rebuilds the stale days of [things], of every thing when null, [batchDays] per History pass. With
     * [touchedSinceEpochMs] only the days that files synced since then touch, the others are deferred.
     */
    suspend fun deriveStale(things: Collection<String>? = null, touchedSinceEpochMs: Long? = null): Result {
        // Each day is looked at once per call, so a day that fails to build cannot keep the batches going.
        val seen = HashSet<Pair<String, Long>>()
        var total = Result(0, 0, 0L)
        do {
            val before = seen.size
            val (part, more) = deriveBatch(things, touchedSinceEpochMs, seen)
            total = Result(total.daysChecked + part.daysChecked, total.daysRebuilt + part.daysRebuilt, total.rowsAggregated + part.rowsAggregated, total.daysDeferred + part.daysDeferred)
        } while (more && seen.size > before)
        // "derived 0 of N" is the healthy line after a pass with nothing new. A rebuild on every pass
        // would mean a signature that never matches.
        if (total.daysRebuilt > 0) log("derived ${total.daysRebuilt} of ${total.daysChecked} thing-days (${total.rowsAggregated} rows)") else debug("derived 0 of ${total.daysChecked} thing-days (nothing changed)")
        return total
    }

    /** One pass over the days not yet [seen], and true when it stopped at [batchDays] with days left to look at. */
    private suspend fun deriveBatch(things: Collection<String>?, touchedSinceEpochMs: Long?, seen: MutableSet<Pair<String, Long>>): Pair<Result, Boolean> = orchestrator.derivePass {
        withContext(io) {
            var built = 0
            var more = false
            var checked = 0
            var rebuilt = 0
            var rows = 0L
            var deferred = 0
            // An old estimated span would put a file on a day where none of its rows has a time.
            repair.clearEstimates()
            val all = index.observeAll().first()
            val wanted = ThingDays.of(all)
            val byThing = all.groupBy { it.thing }
            // Things that only have derived days left (every dated file gone) must be visited too, to drop them.
            val touched = touchedSinceEpochMs?.let { since -> ThingDays.of(all.filter { it.syncedAtEpochMs >= since }) }
            val allThings = (wanted.keys + days.things()).filter { (things == null || it in things) && (touched == null || it in touched) }
            for (thing in allThings) {
                val files = byThing[thing].orEmpty()
                val thingDays = wanted[thing] ?: emptySet()
                val known = days.forThing(thing).associateBy { it.epochDay }
                // One listing for every day of the thing, not a time query per day (#63).
                noteLongSpans(files)
                val sourcesByDay = sourcesByDay(files)
                val waiting = keptDays(known.values, files, sourcesByDay)
                for (day in thingDays.sorted()) {
                    if (thing to day in seen) continue
                    if (built >= batchDays) {
                        more = true
                        break
                    }
                    seen += thing to day
                    checked++
                    if (day in waiting) continue
                    val sources = sourcesByDay[day].orEmpty()
                    val cached = known[day]
                    // A missing day file with a current signature was evicted by the quota or the OS. It is a
                    // cache miss, rebuilt when the export reads it, not here, so eviction never churns.
                    // A day over the limits is current too, so its files are not read again at every start.
                    val sig = signature(sources)
                    if (cached != null && ((isBuilt(cached, sig, sources) && cached.dailyFile != null) || staysRefused(cached, sig, sources))) continue
                    if (touched != null && day !in touched.getValue(thing)) {
                        deferred++
                        continue
                    }
                    if (keptForMissing(cached, sources, files)) continue
                    rows += buildDay(thing, day, sources)
                    rebuilt++
                    built++
                }
                // Days that no longer have any source (files deleted) lose their tiers too. A day a file
                // still waiting for its index holds stays in History, the shared rule of ThingDays.kept, and so
                // does a day whose recording is missing.
                val kept = ThingDays.kept(known.keys, thingDays, ThingDays.held(files))
                for (stale in known.keys - thingDays - kept - waiting) {
                    if (dropDay(thing, stale)) rebuilt++
                }
            }
            if (rebuilt > 0) enforceQuota()
            Result(checked, rebuilt, rows, deferred) to more
        }
    }

    /**
     * Brings every derived day the daily export lists up to its current sources, the same days a
     * derive pass would leave. The daily export calls it before it reads the derived tree. A day whose
     * sources changed since its record, or that has sources and no record yet, is built with its
     * tiers, so the export never misses a day indexed after the last pass (#395). A day whose file the
     * quota or the OS evicted under a current signature gets its daily file back. A day with no source
     * left loses its files and record, by the derive pass's rule ([dropDay]), so it is not listed. The
     * A day whose recording is missing stays as it is ([keepDaysOf]). The
     * quota is not enforced here, so the export sees every day, the next derive pass or janitor run
     * trims it again. Returns how many daily files it wrote.
     */
    suspend fun ensureDailyFiles(thing: String? = null): Int = orchestrator.derivePass {
        withContext(io) {
            var rebuilt = 0
            val things = if (thing != null) listOf(thing) else (days.things() + index.things()).distinct()
            for (s in things) {
                val files = index.observeThing(s).first()
                noteLongSpans(files)
                val sourcesByDay = sourcesByDay(files)
                val known = days.forThing(s).associateBy { it.epochDay }
                val kept = ThingDays.kept(known.keys, sourcesByDay.keys, ThingDays.held(files))
                val waiting = keptDays(known.values, files, sourcesByDay)
                for (stale in known.keys - sourcesByDay.keys - kept - waiting) dropDay(s, stale)
                val work = (sourcesByDay.keys - waiting).sorted().mapNotNull { epochDay ->
                    val sources = sourcesByDay.getValue(epochDay)
                    val sig = signature(sources)
                    val day = known[epochDay]
                    when {
                        day != null && staysRefused(day, sig, sources) -> null
                        day == null || !isBuilt(day, sig, sources) -> DayWork(epochDay, sources, sig, stale = true)
                        day.dailyFile != null && !derived.files.isFile(derived.dayFile(s, epochDay)) -> DayWork(epochDay, sources, sig, stale = false)
                        else -> null
                    }
                }
                if (work.isEmpty()) continue
                for (w in work) {
                    try {
                        if (w.stale) {
                            if (keptForMissing(known[w.epochDay], w.sources, files)) continue
                            buildDay(s, w.epochDay, w.sources)
                            if (days.get(s, w.epochDay)?.dailyFile != null) rebuilt++
                        } else {
                            val built = try {
                                withContext(cpu) { dailyBuilder.build(s, w.epochDay, w.sources, w.signature, nowEpochMs() / 1000) }
                            } catch (e: DayTooLargeException) {
                                // Built before a limit it is over. It is recorded as refused, or every export would read it again.
                                buildDay(s, w.epochDay, w.sources)
                                null
                            }
                            if (built != null) rebuilt++
                        }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        log("daily file retry needed (${e::class.simpleName})")
                    }
                }
            }
            if (rebuilt > 0) log("rebuilt $rebuilt daily files for the export")
            rebuilt
        }
    }

    /**
     * Whether [day] was built from [sources]. A day with too many rows never counts as built, so one from before that limit is
     * refused by the next pass, which opens none of its files. All other days stay as they are.
     */
    private fun isBuilt(day: DerivedDayRecord, signature: String, sources: List<ArchiveRecord>): Boolean =
        day.sourceSignature == signature && !DayLimits.tooManyRows(sources)

    /** A refused day is not read again, only the sources of it that could not be read. One that reads now brings the day back. */
    private suspend fun staysRefused(day: DerivedDayRecord, signature: String, sources: List<ArchiveRecord>): Boolean {
        val unread = day.unreadWhenRefused(signature) ?: return false
        return withContext(cpu) { sources.none { it.name in unread && dailyBuilder.reads(it) } }
    }

    /** Says once for each file that spans too many days that History has only its two ends. */
    private fun noteLongSpans(files: List<ArchiveRecord>) {
        for (file in files) {
            val days = ThingDays.leftOut(file) ?: continue
            if (longFiles.add(file.key)) log("a file spans $days days, only its first and last day are in History")
        }
    }

    /** The files [noteLongSpans] named. Only a derive pass touches it, one at a time. */
    private val longFiles = HashSet<ArchiveKey>()

    /**
     * Drops a day no source touches any more, true once it is gone. The files go first and the record
     * last, so a failed delete keeps the record and the next pass tries again. Both deletes run, and
     * an absent file counts as gone. Archive files are never touched.
     */
    private suspend fun dropDay(thing: String, epochDay: Long): Boolean {
        val gone = try {
            derived.commitLock.withLock {
                derived.files.delete(derived.dayFile(thing, epochDay)) and derived.files.delete(derived.manifestFile(thing, epochDay))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            false
        }
        if (!gone) {
            log("stale day file kept for the next pass")
            return false
        }
        days.delete(thing, epochDay)
        return true
    }

    /** One day [ensureDailyFiles] writes, [stale] when its sources changed since its record or it has none. */
    private class DayWork(val epochDay: Long, val sources: List<ArchiveRecord>, val signature: String, val stale: Boolean)

    private suspend fun enforceQuota() {
        try {
            val report = quota.enforce()
            if (report.evicted > 0) log(report.describe())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("derived quota retry needed (${e::class.simpleName})")
        }
    }

    /**
     * Aggregates one thing-day from [sources], replaces its tiers and writes its daily file, from one
     * decode of each source (#63). A day over the [DayLimits] is recorded as such, without tiers when it has too
     * many rows. Returns the rows read.
     */
    suspend fun buildDay(thing: String, epochDay: Long, sources: List<ArchiveRecord>): Long {
        val sig = signature(sources)
        val run = try {
            withContext(cpu) { dailyBuilder.pass(thing, epochDay, sources, sig, nowEpochMs() / 1000) }
        } catch (e: DayTooLargeException) {
            DailyDerivedPass(DayPassResult(emptyList(), null, 0, emptyList(), e), null)
        }
        val pass = run.pass
        val unread = pass.failedSources.map { it.name }
        val tooLarge = pass.dailyError is DayTooLargeException ||
            // The rest is read once more only when it could be, so a damaged file in a usual day costs nothing extra.
            (unread.isNotEmpty() && !DayLimits.clearlySmall(pass.rowsRead, pass.columns, sources.size) && withContext(cpu) { dailyBuilder.isTooLarge(thing, epochDay, sources.filterNot { it.name in unread }) })
        if (pass.failedSources.isNotEmpty()) log("${pass.failedSources.size} source reads failed")
        // A failed daily file keeps the tiers and leaves `dailyFile` null, the next derive pass retries it.
        val daily = run.daily
        pass.dailyError?.let { log(if (tooLarge) "a day is over the limits and was not built" else "daily file retry needed (${it::class.simpleName})") }
        // The pass keeps only buckets that start inside this day. A file straddling midnight contributes
        // its other rows when the neighbouring day is built (it is in that day's source set too).
        days.replace(
            DerivedDayRecord(
                thing = thing,
                epochDay = epochDay,
                // A missing daily file marks the day stale so it is retried on the next pass.
                sourceSignature = if (daily != null) {
                    sig
                } else if (tooLarge) {
                    DerivedDayRecord.tooLarge(sig, unread)
                } else {
                    "$sig:no-daily-file"
                },
                sourceFiles = sources.size,
                rows = pass.buckets.filter { it.resolution == Resolution.DAY }.sumOf { it.rows },
                builtAtEpochMs = nowEpochMs(),
                dailyFile = daily?.let { derived.relative(it.file) },
            ),
            pass.buckets,
        )
        return pass.rowsRead
    }

    companion object {
        /** Decode and aggregation are CPU work, two at most so a derive never takes every core from the UI. */
        private val cpu = Dispatchers.Default.limitedParallelism(2)

        /** Each day's sources from one thing listing, the same files and order as `withUtcBetween`. */
        fun sourcesByDay(files: List<ArchiveRecord>): Map<Long, List<ArchiveRecord>> = ThingDays.sourcesByDay(files) { it }

        const val DAY_NS = ThingDays.DAY_NS

        /** The day files can pass their quota by this many days at most while a long rebuild runs. */
        const val BATCH_DAYS = 7
    }
}
