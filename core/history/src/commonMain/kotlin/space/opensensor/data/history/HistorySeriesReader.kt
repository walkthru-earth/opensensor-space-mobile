package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ClockAnchorStore
import space.opensensor.archive.EmptyClockAnchorStore
import space.opensensor.data.history.parquet.FooterCache
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetReader
import space.opensensor.data.history.parquet.PrimitiveColumn
import space.opensensor.data.history.parquet.RangeSource
import space.opensensor.data.history.parquet.ScanRequest
import kotlin.time.Clock

/**
 * The derived daily file of a thing's UTC day (#63), for the Day view. The platform hands it out
 * only when it was built from exactly [sources] (its source signature matches), so its rows are the
 * rows of those files. Null makes the reader decode the raw files of the day.
 */
fun interface DerivedDayFiles {
    /** The day file, which the caller closes, or null when there is none or it is stale. */
    suspend fun open(thing: String, epochDay: Long, sources: List<ArchiveRecord>, anchors: Map<String, TimeEstimate.Anchor>): RangeSource?

    companion object {
        /** No derived layer, every day reads its raw files. */
        val NONE: DerivedDayFiles = DerivedDayFiles { _, _, _, _ -> null }
    }
}

/**
 * Serves the History chart on both phones: Week, Month and Year from the [tiers], Day from the
 * verified rows. Each UTC day of a Day window reads its [derived] daily file when one is current,
 * with the UTC range pruning row groups and pages, and the raw files otherwise (today, while files
 * still arrive). Reactive, a new synced, indexed or re-dated file re-emits. Pure reads, nothing
 * here writes to the archive or the index.
 *
 * [footers] keeps the parsed footers and page indexes of derived day files, keyed by path, size and
 * modification time, so switching the metric or re-reading the same Day window parses nothing again.
 * A rebuilt day is a new file with a new identity and never matches an old entry.
 *
 * Each file is read by the board template of its footer ([templates]), so a metric takes that
 * template's gate, a file that stores it in another unit gives no values, and the cadence is the
 * footer `acquisition.sample_interval_ms`. Summaries roll up with the metric's aggregate.
 */
class HistorySeriesReader(
    private val store: ArchiveStore,
    private val index: ArchiveIndex,
    private val tiers: HistoryTiers,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val clockAnchors: ClockAnchorStore = EmptyClockAnchorStore,
    private val derived: DerivedDayFiles = DerivedDayFiles.NONE,
    private val footers: FooterCache = FooterCache(DERIVED_FOOTERS),
    private val nowEpochS: () -> Long = { Clock.System.now().epochSeconds },
    private val templates: FileTemplates = FileTemplates.SERVED,
) {
    /**
     * Rows a logger writing every [sampleIntervalMs] could have written in `[fromS, toS)` by now, 0 when
     * the interval is unknown. A window holding now (today, this week) counts only its elapsed part, so
     * a device that never missed a reading shows 100 %.
     */
    private fun expectedRows(fromS: Long, toS: Long, sampleIntervalMs: Long): Long =
        if (sampleIntervalMs <= 0) 0L else (minOf(toS, nowEpochS()) - fromS).coerceAtLeast(0) * MS_PER_S / sampleIntervalMs

    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(thing: String, metric: MetricSpec, range: HistoryRange, window: HistoryWindow): Flow<HistorySeries> {
        val tier = range.tier
        return if (tier != null) {
            observeTier(thing, metric, range, window, tier)
        } else {
            // Re-read the rows only when the thing's timeline changed (a synced or indexed file, a
            // new time estimate). A day re-read opens every file of the day.
            index.observeThing(thing)
                .map { files -> files.filter { it.isIndexed }.map { Triple(it.name, it.crc32, it.timelineFirstNs) } }
                .distinctUntilChanged()
                .flatMapLatest { flow { emit(fromRows(thing, metric, range, window.fromS, window.toS)) }.flowOn(io) }
        }
    }

    /** Today card, the same exact local-day bounds from hourly tiers plus raw boundary rows. */
    fun observeHourlyDay(thing: String, metric: MetricSpec, window: HistoryWindow): Flow<HistorySeries> =
        observeTier(thing, metric, HistoryRange.DAY, window, Resolution.HOUR)

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun observeTier(thing: String, metric: MetricSpec, range: HistoryRange, window: HistoryWindow, tier: Resolution): Flow<HistorySeries> =
        CheckedTiers.observe(tiers, thing, metric, tier, tier.bucketStart(window.fromS), window.toS).mapLatest { buckets ->
            fromBuckets(thing, metric, range, window.fromS, window.toS, tier, buckets)
        }.flowOn(io)

    private suspend fun fromBuckets(thing: String, metric: MetricSpec, range: HistoryRange, fromS: Long, toS: Long, tier: Resolution, checked: List<CheckedBucket>): HistorySeries {
        // A local midnight can cut through a UTC tier bucket (India at :30). Read only those two
        // partial edges from verified rows, whole interior buckets stay cheap.
        val firstWhole = if (tier.bucketStart(fromS) == fromS) fromS else tier.bucketStart(fromS) + tier.seconds
        val lastWholeEnd = tier.bucketStart(toS)
        val leading = if (fromS < firstWhole) fromRows(thing, metric, range, fromS, minOf(firstWhole, toS)) else null
        val trailing = if (lastWholeEnd < toS && lastWholeEnd >= firstWhole) fromRows(thing, metric, range, lastWholeEnd, toS) else null
        val wholeChecked = checked.filter { it.bucket.startEpochS >= firstWhole && it.bucket.startEpochS + tier.seconds <= toS }
        val whole = wholeChecked.map { it.bucket }
        val points = leading?.points.orEmpty() + wholeChecked.map { c ->
            val b = c.bucket
            HistoryPoint(
                b.startEpochS,
                b.startEpochS + tier.seconds,
                b.mean,
                if (metric.envelope) b.min else null,
                if (metric.envelope) b.max else null,
                b.coverage(tier),
                estimated = b.estimatedRows * 2 >= b.rows && b.estimatedRows > 0,
                flaggedRows = c.flaggedRows,
                flags = c.flags,
                cleanMean = c.cleanMean,
            )
        } + trailing?.points.orEmpty()
        val edges = listOfNotNull(leading, trailing)
        val parts = whole.map { Partial(it.mean, it.validRows.toLong(), it.startEpochS) } +
            edges.mapNotNull { e -> e.mean?.let { Partial(it, e.validRows, e.fromS) } }
        val flagged = wholeChecked.sumOf { it.flaggedRows.toLong() } + edges.sumOf { it.flaggedRows }
        // The rows no flag took out, from each bucket's clean mean and the edges' own, only when any was flagged.
        val cleanParts = if (flagged == 0L) {
            emptyList()
        } else {
            wholeChecked.mapNotNull { c ->
                val b = c.bucket
                if (c.flaggedRows == 0) Partial(b.mean, b.validRows.toLong(), b.startEpochS) else c.cleanMean?.let { Partial(it, (b.validRows - c.flaggedRows).toLong(), b.startEpochS) }
            } + edges.mapNotNull { e -> (if (e.flaggedRows == 0L) e.mean else e.cleanMean)?.let { Partial(it, e.validRows - e.flaggedRows, e.fromS) } }
        }
        var max: Float? = null
        for (b in whole) {
            val hi = if (metric.envelope) b.max else b.mean
            max = if (max == null || hi > max) hi else max
        }
        for (edge in edges) edge.max?.let { hi -> max = if (max == null || hi > max) hi else max }
        val interval = (whole.map { it.sampleIntervalMs } + edges.map { it.sampleIntervalMs }).fold(0L, ::shorterInterval)
        val weight = parts.sumOf { it.n }
        return HistorySeries(
            metric, range, fromS, toS, points,
            validRows = weight,
            expectedRows = expectedRows(fromS, toS, interval),
            mean = combine(metric.aggregate, parts),
            max = max,
            binned = false,
            estimatedRows = whole.sumOf { it.estimatedRows.toLong() } + edges.sumOf { it.estimatedRows },
            unreadableSources = edges.sumOf { it.unreadableSources },
            sampleIntervalMs = interval,
            flaggedRows = flagged,
            flags = wholeChecked.fold(0) { acc, c -> acc or c.flags } or edges.fold(0) { acc, e -> acc or e.flags },
            cleanMean = if (flagged == 0L) null else combine(metric.aggregate, cleanParts),
        )
    }

    /** The verified rows of `[fromS, toS)`. Internal so tests see a thrown cancellation without the flow around it. */
    internal suspend fun fromRows(thing: String, metric: MetricSpec, range: HistoryRange, fromS: Long, toS: Long): HistorySeries {
        val rows = Rows()
        val unreadable = HashSet<String>()
        val indexed = if (toS > fromS) index.indexedForThing(thing) else emptyList()
        val window = readWindow(fromS, toS, indexed)
        if (window != null) {
            val fromNs = window.first * NS
            val toNs = window.second * NS
            val firstDay = ThingDays.dayOf(fromNs)
            val lastDay = ThingDays.dayOf(toNs - 1)
            // Whole UTC days, so each day's source set is the one its derived file was built from.
            val files = index.timeline(thing, firstDay * ThingDays.DAY_NS, (lastDay + 1) * ThingDays.DAY_NS)
            val anchors = if (files.any { it.hasEstimatedUtc }) TimeEstimate.anchors(indexed.map { it.info() }, clockAnchors.anchors(thing)) else emptyMap()
            val seen = RowKeys()
            val byDay = ThingDays.sourcesByDay(files) { it }
            for (day in firstDay..lastDay) {
                val sources = byDay[day] ?: continue
                val dayFrom = maxOf(fromNs, day * ThingDays.DAY_NS)
                val dayTo = minOf(toNs, (day + 1) * ThingDays.DAY_NS)
                if (readDerived(thing, day, sources, anchors, metric, dayFrom, dayTo, seen, rows)) continue
                val daySeen = RowKeys()
                // Choose duplicates over the whole day before applying the chart window, exactly as
                // the daily builder does. A duplicate with another timestamp must not win just because
                // the builder's preferred row falls outside a fractional edge window.
                for (f in sources.sortedWith(DailyParquetBuilder.SOURCE_ORDER)) {
                    // One damaged file costs only its own rows, the others of the window still chart (#157).
                    val staged = readRaw(f, anchors, metric, day * ThingDays.DAY_NS, (day + 1) * ThingDays.DAY_NS, dayFrom, dayTo)
                    if (staged == null) unreadable += f.name else staged.commitTo(daySeen, seen, rows)
                }
            }
        }
        // Files come ordered by first UTC and rows inside are ordered, a FLUSH file can still interleave.
        val order = IntArray(rows.size) { it }
        val times = rows.times
        DailyParquetBuilder.sortByTimeline(order, times)
        val values = rows.values
        val estimatedFlags = rows.estimated
        val rowFlags = rows.flags
        // Every flag bit but the notes, the ones that leave a row out.
        val removing = (metric.check?.notes ?: 0).inv()
        val binned = order.size > RAW_POINT_CAP
        val interval = rows.sampleIntervalMs
        val rowS = if (interval > 0) maxOf(1L, interval / MS_PER_S) else 1L
        val points = ArrayList<HistoryPoint>(if (binned) 1_440 else order.size)
        val total = Rollup(metric.aggregate)
        // The valid rows no stored check (#91) left out, and the ones it did.
        val clean = Rollup(metric.aggregate)
        var flagged = 0L
        var mask = 0
        var max: Float? = null
        if (!binned) {
            for (i in order) {
                val v = values[i]
                val valid = !v.isNaN()
                val f = if (valid) rowFlags[i] else 0
                points += HistoryPoint(
                    times[i],
                    times[i] + rowS,
                    if (valid) v else null,
                    null,
                    null,
                    if (valid) 1f else 0f,
                    estimated = estimatedFlags[i],
                    flaggedRows = if (f and removing != 0) 1 else 0,
                    flags = f,
                )
                if (valid) {
                    total.add(v.toDouble(), times[i])
                    if (f and removing == 0) clean.add(v.toDouble(), times[i])
                    if (max == null || v > max) max = v
                }
                mask = mask or f
                if (f and removing != 0) flagged++
            }
        } else {
            // Rows a full minute bin holds, 0 when the interval is unknown and coverage cannot be judged.
            val perMinute = if (interval > 0) MINUTE_S * MS_PER_S.toFloat() / interval else 0f
            var bucket = Long.MIN_VALUE
            var bin = Rollup(metric.aggregate)
            var bClean = Rollup(metric.aggregate)
            var bFlagged = 0
            var bMask = 0
            var bEst = 0
            var bAll = 0
            var bMin = Float.MAX_VALUE
            var bMax = -Float.MAX_VALUE
            fun flush() {
                if (bucket != Long.MIN_VALUE) {
                    val n = bin.n
                    points += HistoryPoint(
                        bucket,
                        bucket + MINUTE_S,
                        bin.value,
                        if (n > 0 && metric.envelope) bMin else null,
                        if (n > 0 && metric.envelope) bMax else null,
                        if (perMinute > 0f) (n / perMinute).coerceIn(0f, 1f) else 0f,
                        estimated = bEst * 2 >= bAll && bEst > 0,
                        flaggedRows = bFlagged,
                        flags = bMask,
                        cleanMean = if (bFlagged > 0) bClean.value else null,
                    )
                }
            }
            for (i in order) {
                val b = times[i].floorDiv(MINUTE_S) * MINUTE_S
                if (b != bucket) {
                    flush()
                    bucket = b
                    bin = Rollup(metric.aggregate)
                    bClean = Rollup(metric.aggregate)
                    bFlagged = 0
                    bMask = 0
                    bEst = 0
                    bAll = 0
                    bMin = Float.MAX_VALUE
                    bMax = -Float.MAX_VALUE
                }
                bAll++
                if (estimatedFlags[i]) bEst++
                val v = values[i]
                if (!v.isNaN()) {
                    bin.add(v.toDouble(), times[i])
                    if (v < bMin) bMin = v
                    if (v > bMax) bMax = v
                    total.add(v.toDouble(), times[i])
                    if (max == null || v > max) max = v
                    val f = rowFlags[i]
                    bMask = bMask or f
                    mask = mask or f
                    if (f and removing == 0) {
                        bClean.add(v.toDouble(), times[i])
                        clean.add(v.toDouble(), times[i])
                    } else {
                        bFlagged++
                        flagged++
                    }
                }
            }
            flush()
        }
        val n = total.n.toLong()
        return HistorySeries(
            metric, range, fromS, toS, points,
            validRows = n,
            expectedRows = expectedRows(fromS, toS, interval),
            mean = total.value,
            max = max,
            binned = binned,
            estimatedRows = rows.estimatedValid,
            unreadableSources = unreadable.size,
            sampleIntervalMs = interval,
            flaggedRows = flagged,
            flags = mask,
            cleanMean = if (flagged > 0) clean.value else null,
        )
    }

    /**
     * The rows of one raw file inside the UTC day `[dayFromNs, dayToNs)`, timed by UTC or by the boot's
     * anchor, staged and not yet deduplicated. Rows outside the chart window `[fromNs, toNs)` are
     * staged too, so duplicates are still chosen over the whole day. Empty when the file holds no UTC
     * column. Null when the file cannot be opened, decoded or closed. Nothing reaches the chart or the
     * row keys until the file was read through and closed, so a damaged file leaves no partial rows.
     */
    private fun readRaw(f: ArchiveRecord, anchors: Map<String, TimeEstimate.Anchor>, metric: MetricSpec, dayFromNs: Long, dayToNs: Long, fromNs: Long, toNs: Long): StagedRows? = try {
        open(f)?.use { pf ->
            val md = pf.metadata
            fun long(name: String) = md.leaf(name)?.let { LongColumn.of(pf.readColumn(it)) }
            val utc = UtcColumns.readEventNs(pf)?.let(LongColumn::of) ?: return@use StagedRows(0)
            val bootHi = long("boot_id_hi")
            val bootLo = long("boot_id_lo")
            val seq = long(ParquetIndexer.SEQ)
            val anchor = if (f.hasEstimatedUtc) anchors[f.bootId]?.takeIf { it.boot == pf.rowBootId() } else null
            val mono = if (anchor != null) long(ParquetIndexer.MONO) else null
            val file = templates.of(md.keyValueMetadata)
            // A file whose template lacks the metric, or stores it in another unit, gives it no values (rule 9).
            val spec = file.template?.let(metric::inTemplate)
            val gate = spec?.gate?.let { g -> GateColumn(g, md.leaf(g.column)?.let { pf.readColumn(it) }) }
            val col = spec?.let { md.leaf(it.column) }?.let { DoubleColumn.of(pf.readColumn(it)) }
            val rh = spec?.auxColumn?.let { name -> md.leaf(name)?.let { DoubleColumn.of(pf.readColumn(it)) } }
            val staged = StagedRows(utc.size, file.sampleIntervalMs)
            for (i in 0 until utc.size) {
                var est = false
                val ns = if (utc.has(i)) {
                    utc.values[i]
                } else {
                    if (mono == null || !mono.has(i)) continue
                    est = true
                    anchor?.estimateNsOrNull(mono.values[i]) ?: continue
                }
                if (ns < dayFromNs || ns >= dayToNs) continue
                val bySeq = seq != null && seq.has(i)
                val ok = gate == null || gate.passes(i)
                val v = if (ok && col != null && col.has(i)) {
                    spec.valueOf(col.values[i], if (rh != null && rh.has(i)) rh.values[i] else null)?.toFloat()?.takeIf { it.isFinite() }
                } else {
                    null
                }
                staged.add(bootHi.at(i), bootLo.at(i), bySeq, if (bySeq) seq!!.values[i] else ns, ns >= fromNs && ns < toNs, ns.floorDiv(NS), v ?: Float.NaN, est, 0)
            }
            staged
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        // A verified copy can still hold a damaged page (#157). History skips that file and counts it.
        null
    }

    /**
     * The rows of one UTC day's derived file inside `[fromNs, toNs)`. False when the day has no current
     * derived file or it fails to read, and the caller reads the raw files instead.
     */
    private suspend fun readDerived(
        thing: String,
        day: Long,
        sources: List<ArchiveRecord>,
        anchors: Map<String, TimeEstimate.Anchor>,
        metric: MetricSpec,
        fromNs: Long,
        toNs: Long,
        seen: RowKeys,
        rows: Rows,
    ): Boolean {
        return try {
            val source = derived.open(thing, day, sources, anchors) ?: return false
            val staged = ParquetReader.open(source, footerCache = footers).use { reader ->
                val keyValues = reader.metadata.keyValueMetadata
                // A day file mixing dictionaries carries no digest, and its rows go back to the raw files.
                val file = templates.ofDay(keyValues)
                if (file.footer?.dictionarySha256 == null) return@use null
                val spec = file.template?.let(metric::inTemplate)
                val names = reader.leaves.mapTo(HashSet()) { it.name }
                val utcLeaf = reader.leaves.firstOrNull { it.name == UtcColumns.EVENT_US } ?: reader.leaves.firstOrNull { it.name == UtcColumns.EVENT_NS } ?: return@use null
                val estLeaf = reader.leaves.firstOrNull { it.name == DailyParquetBuilder.ESTIMATED_UTC }
                // Both scales come from the TIMESTAMP unit, so a file in another unit is read right or refused.
                val utcScale = UtcColumns.nanosPerUnit(utcLeaf)
                val estScale = estLeaf?.let(UtcColumns::nanosPerUnit) ?: 1L
                // The stored flags of each row (#91) from the check of the metric's own sensor.
                val flagsName = metric.check?.key?.takeIf { metric.cleanable && RowChecks.judges(keyValues, it, metric.column) }?.let(RowChecks::flagsColumn)
                val wanted = listOfNotNull(utcLeaf.name, estLeaf?.name, "boot_id_hi", "boot_id_lo", ParquetIndexer.SEQ, spec?.gate?.column, spec?.column, spec?.auxColumn, flagsName).filter { it in names }
                // Rows dated by an estimate have a null UTC, so only a file without them can prune by UTC.
                val range = UtcColumns.nsToUnit(fromNs, utcScale) until UtcColumns.nsToUnitCeil(toNs, utcScale)
                val batch = reader.scan(
                    if (estLeaf != null) ScanRequest(wanted) else ScanRequest(wanted, filterColumn = utcLeaf.name, filterRanges = listOf(range)),
                )
                val utc = batch[utcLeaf.name] ?: return@use null
                val est = estLeaf?.let { batch[it.name] }
                val bootHi = batch["boot_id_hi"]
                val bootLo = batch["boot_id_lo"]
                val seq = batch[ParquetIndexer.SEQ]
                val gate = spec?.gate?.let { g -> GateColumn(g, batch[g.column]?.toColumnValues()) }
                val col = spec?.let { batch[it.column] }
                val rh = spec?.auxColumn?.let { batch[it] }
                val qc = flagsName?.let { batch[it] }
                val staged = StagedRows(batch.rowCount, file.sampleIntervalMs, derivedDay = true)
                for (i in 0 until batch.rowCount) {
                    val real = !utc.isNull(i)
                    val ns = if (real) {
                        UtcColumns.scaleToNs(utc.long(i), utcScale) ?: continue
                    } else if (est != null && !est.isNull(i)) {
                        UtcColumns.scaleToNs(est.long(i), estScale) ?: continue
                    } else {
                        continue
                    }
                    if (ns < fromNs || ns >= toNs) continue
                    val bySeq = seq != null && !seq.isNull(i)
                    val ok = gate == null || gate.passes(i)
                    val v = if (ok) col?.asDouble(i)?.let { spec.valueOf(it, rh?.asDouble(i)) }?.toFloat()?.takeIf { it.isFinite() } else null
                    staged.add(bootHi.longOrZero(i), bootLo.longOrZero(i), bySeq, if (bySeq) seq!!.long(i) else ns, true, ns.floorDiv(NS), v ?: Float.NaN, !real, qc.longOrZero(i).toInt())
                }
                staged
            } ?: return false
            // Commit only after every row was extracted and the source closed. A cache failure must
            // leave neither points nor row keys behind, otherwise the raw fallback loses those rows.
            staged.commitTo(null, seen, rows)
            true
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A derived file is a cache. One that fails to read gives way to the raw files.
            false
        }
    }

    /** The verified copy, or null when it is gone or the reader refuses it (History then skips and counts it). */
    private fun open(record: ArchiveRecord): ParquetFile? = try {
        ParquetFile.open(store.reader(record.key), record.name)
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        null
    }

    /** The non-null long at [i] of an integer column. */
    private fun PrimitiveColumn.long(i: Int): Long = when (this) {
        is PrimitiveColumn.I64 -> values[i]
        is PrimitiveColumn.I32 -> values[i].toLong()
        else -> asLong(i) ?: 0L
    }

    /** The [RowKey] rule, a missing column or cell counts as 0. */
    private fun PrimitiveColumn?.longOrZero(i: Int): Long = if (this == null || isNull(i)) 0L else long(i)

    /**
     * The rows of one source, raw or derived, staged until both extraction and closing succeeded, with
     * their row keys. [inWindow] marks the rows inside the chart window, the others only claim their key.
     * A raw file gives its [sampleIntervalMs] when it has rows. A derived day file always gives it, because
     * its scan holds only the window's rows and the day's raw files it stands for have rows.
     */
    private class StagedRows(capacity: Int, private val sampleIntervalMs: Long = 0, private val derivedDay: Boolean = false) {
        private val rows = Rows()
        private val hi = LongArray(capacity)
        private val lo = LongArray(capacity)
        private val key = LongArray(capacity)
        private val bySequence = BooleanArray(capacity)
        private val inWindow = BooleanArray(capacity)

        fun add(bootHi: Long, bootLo: Long, bySeq: Boolean, rowKey: Long, shown: Boolean, second: Long, value: Float, isEstimate: Boolean, flags: Int) {
            val at = rows.size
            hi[at] = bootHi
            lo[at] = bootLo
            bySequence[at] = bySeq
            key[at] = rowKey
            inWindow[at] = shown
            rows.add(second, value, isEstimate, flags)
        }

        /**
         * Commits the staged rows in file order. [daySeen], when given, picks duplicates over the whole
         * day before the window applies, then [seen] keeps each row once across sources.
         */
        fun commitTo(daySeen: RowKeys?, seen: RowKeys, out: Rows) {
            if (rows.size > 0 || derivedDay) out.sampleIntervalMs = shorterInterval(out.sampleIntervalMs, sampleIntervalMs)
            for (i in 0 until rows.size) {
                if (daySeen != null && !daySeen.firstSight(hi[i], lo[i], bySequence[i], key[i])) continue
                if (!inWindow[i]) continue
                if (!seen.firstSight(hi[i], lo[i], bySequence[i], key[i])) continue
                out.add(rows.times[i], rows.values[i], rows.estimated[i], rows.flags[i])
            }
        }
    }

    /** Day view rows in primitive arrays: second, value (NaN for invalid or null), estimate flag and stored check flags (0 for none). */
    private class Rows {
        var times = LongArray(1_024)
        var values = FloatArray(1_024)
        var estimated = BooleanArray(1_024)
        var flags = IntArray(1_024)
        var size = 0

        /** Estimated rows that hold a value. */
        var estimatedValid = 0L

        /** The shortest footer interval of the committed sources, 0 when none said. */
        var sampleIntervalMs = 0L

        fun add(second: Long, value: Float, isEstimate: Boolean, flag: Int) {
            if (size == times.size) {
                times = times.copyOf(size * 2)
                values = values.copyOf(size * 2)
                estimated = estimated.copyOf(size * 2)
                flags = flags.copyOf(size * 2)
            }
            times[size] = second
            values[size] = value
            estimated[size] = isEstimate
            flags[size] = flag
            size++
            if (isEstimate && !value.isNaN()) estimatedValid++
        }
    }

    companion object {
        /** Above this many rows the day view bins to minutes. */
        const val RAW_POINT_CAP = 3_000

        /** Derived day footers kept, a month of days. Each is a few tens of KB with its page index. */
        const val DERIVED_FOOTERS = 32
        private const val NS = 1_000_000_000L
        private const val MS_PER_S = 1000L
        private const val MINUTE_S = 60L
        private const val DAY_S = 86_400L

        /**
         * Seconds whose nanoseconds, and the nanoseconds of the day after them, still fit a Long.
         * About the years 1678 to 2262.
         */
        internal const val MAX_WINDOW_S = Long.MAX_VALUE / NS - 2 * DAY_S

        /**
         * `[fromS, toS)` clamped to the time span of [indexed] plus one day on each side, and to
         * [MAX_WINDOW_S], as the seconds `first until second`. Null when nothing is left to read. A window
         * reaching far past the archive (a date picker, a corrupt timestamp) never multiplies into a
         * wrapped nanosecond, and costs no lookups for days that cannot hold rows.
         */
        internal fun readWindow(fromS: Long, toS: Long, indexed: List<ArchiveRecord>): Pair<Long, Long>? {
            if (toS <= fromS) return null
            var firstNs = Long.MAX_VALUE
            var lastNs = Long.MIN_VALUE
            for (r in indexed) {
                if (!r.hasHistoryTime) continue
                val first = r.timelineFirstNs ?: continue
                val last = r.timelineLastNs ?: continue
                if (first < firstNs) firstNs = first
                if (last > lastNs) lastNs = last
            }
            if (firstNs > lastNs) return null
            val spanFrom = (firstNs.floorDiv(NS) - DAY_S).coerceAtLeast(-MAX_WINDOW_S)
            val spanTo = (lastNs.floorDiv(NS) + 1 + DAY_S).coerceAtMost(MAX_WINDOW_S)
            val from = maxOf(fromS, spanFrom)
            val to = minOf(toS, spanTo)
            return if (to > from) from to to else null
        }
    }
}
