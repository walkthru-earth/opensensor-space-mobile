package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetFormatException
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter

/**
 * One immutable source and its verified archive identity. [DailyParquetBuilder] calls [open] once to
 * time the rows and, when it writes a daily file, once more to decode the columns of the hours the
 * source fills (#98). It closes each file before it opens the next, so a day holds at most one source
 * file open (#61). [open] must give a fresh [ParquetFile] on every call.
 */
data class DailyParquetSource(val record: ArchiveRecord, val open: suspend () -> ParquetFile)

data class DailyParquetContribution(val record: ArchiveRecord, val rowsUsed: Int)

data class DailyParquetResult(
    val rows: Int,
    val columns: List<String>,
    val rowGroups: Int,
    val complete: Boolean,
    val sources: List<DailyParquetContribution>,
)

/** What one [DayPass] gives back: the day's tier buckets and, when it had a sink, the daily file. */
class DayPassResult(
    /** Buckets of every resolution that start inside the day, empty when the pass ran without tiers. */
    val buckets: List<Bucket>,
    /** The daily file written to the sink, null without a sink, without rows, or after [dailyError]. */
    val daily: DailyParquetResult?,
    /** Rows of the sources that opened, read or not, what the Android derive reports as aggregated. */
    val rowsRead: Long,
    /**
     * Sources that failed to open, decode or close. The tiers hold none of their rows, and a copy of a row
     * in a source that read well counts instead. A source that failed only when it was opened again for the
     * daily file was read whole before, so its rows stay in the tiers. The daily file is not written, and
     * these tiers must not be cached as current.
     */
    val failedSources: List<ArchiveRecord>,
    /** Why the daily file was not written although the sink was given, logged by the caller. */
    val dailyError: Exception?,
    /** Columns of the sources that opened, each name once, also when the daily file was not written. */
    val columns: Int = 0,
)

/**
 * One pass over a thing-day's sources feeds both the tier [Aggregator] and the derived daily file
 * (#63). Each source is opened once to time its rows and feed the tiers. With a sink it is opened
 * once more and decoded only while its hourly row groups are written, then dropped, so the day's
 * columns are never all held at once (#98). Rows with a time are kept when they fall in the UTC day, and
 * de-duplicated once with [RowKeys], so the tiers and the daily file count the same rows.
 *
 * A source that fails to open, decode or close is left out of the tiers and stops the daily file, which
 * is retried on the next pass. When some of its rows were already in the tiers, the other sources are read
 * once more without it. A day with more rows than [DayLimits] allows throws [DayTooLargeException], before a source
 * is opened when the index tells. One that is too large in another way keeps its tiers, and [DayPassResult.dailyError] says so. Sources open one at a time (#61).
 */
object DayPass {
    suspend fun run(
        thing: String,
        epochDay: Long,
        sources: List<DailyParquetSource>,
        sink: ParquetSink?,
        nowEpochS: Long,
        tiers: Boolean = true,
        templates: FileTemplates = FileTemplates.SERVED,
        checks: RowChecks = RowChecks.INSTALLED,
    ): DayPassResult = DailyParquetBuilder.pass(
        thing,
        epochDay,
        sources,
        sink,
        nowEpochS,
        if (tiers) ({ Aggregator(thing, templates = templates) }) else null,
        strict = false,
        templates = templates,
        checks = checks,
    )
}

/**
 * Shared Android/iOS derived UTC-day writer. UTC instants are written as `TIMESTAMP(MICROS, UTC)`,
 * the event time as `event_time_utc_us`, converted by unit from older nanosecond sources, and each device
 * column keeps its `field_id`. Callers commit the sink only
 * after success. Sources are de-duplicated by boot and sequence and split at UTC day/hour boundaries.
 * Two sources may store one column in two number types, and [wider] picks the type that holds both.
 * The rows are written in timeline order with a page index and `sorting_columns = [utc]`. GEOMETRY and GEOGRAPHY columns are left out, the day file carries no `geo` key.
 */
object DailyParquetBuilder {
    suspend fun build(
        thing: String,
        epochDay: Long,
        sources: List<DailyParquetSource>,
        sink: ParquetSink,
        nowEpochS: Long,
        templates: FileTemplates = FileTemplates.SERVED,
        checks: RowChecks = RowChecks.INSTALLED,
    ): DailyParquetResult? = pass(thing, epochDay, sources, sink, nowEpochS, tiers = null, strict = true, templates, checks).daily

    /**
     * The type a day file stores a column in when its sources store it as [a] and as [b], one that holds
     * every value of both exactly. Null when there is none. On the day a board changes its firmware the
     * same name can be an INT64 in one file and an INT32 in the next, and such a day must still build.
     */
    internal fun wider(a: ParquetType, b: ParquetType): ParquetType? {
        val types = setOf(a, b)
        return when {
            a == b -> a
            types == setOf(ParquetType.INT32, ParquetType.INT64) -> ParquetType.INT64
            types.all { it == ParquetType.INT32 || it == ParquetType.FLOAT || it == ParquetType.DOUBLE } -> ParquetType.DOUBLE
            else -> null
        }
    }

    /** One source after its first pass. Its columns are decoded later, only while its hours are written. */
    private class Src(
        val source: DailyParquetSource,
        val numRows: Long,
        val keepCount: Int,
        /** The source's `opensensor` footer, null when it has none. */
        val footer: OpenSensorFooter?,
    ) {
        val row: ArchiveRecord get() = source.record
    }

    /** A source that could not be reopened or decoded for the daily file, apart from a sink failure. */
    private class SourceFailure(val record: ArchiveRecord, override val cause: Exception) : Exception(cause.message, cause)

    /**
     * The shared pass. [strict] throws the first source or schema failure, as the daily builder always
     * did. Otherwise a failing source is skipped for the tiers and recorded, and the daily file is dropped.
     * [tiers] makes the empty aggregator, once per read of the sources, null for no tiers.
     * [checks] picks the [RowChecks] of each source by its template under [templates]. Their flags go to
     * the [RowChecks.flagsColumn] of each check in the daily file and to the tier companions, never into a value.
     * [seen] is the duplicate row set, empty at the start and cleared once every source was read.
     */
    internal suspend fun pass(
        thing: String,
        epochDay: Long,
        sources: List<DailyParquetSource>,
        sink: ParquetSink?,
        nowEpochS: Long,
        tiers: (() -> Aggregator)?,
        strict: Boolean,
        templates: FileTemplates,
        checks: RowChecks,
        seen: RowKeys = RowKeys(),
    ): DayPassResult {
        require(ArchiveLayout.isSafeThing(thing)) { "unsafe thing id" }
        DayLimits.checkRows(DayLimits.rowsOf(sources.map { it.record }))
        val first = read(thing, epochDay, sources, sink, nowEpochS, tiers, strict, templates, checks, seen)
        if (!first.spoiled) return first.result
        // The tiers cannot give rows back, and the keys of the failed source hid their copies in the later
        // ones. So the rest is read again as if the failed sources were not there. Each round leaves out at
        // least one source, so this ends. It is a loop, so the tiers and rows of the read before are free (#98).
        val failed = ArrayList(first.result.failedSources)
        while (true) {
            val next = read(thing, epochDay, sources.filterNot { it.record in failed }, null, nowEpochS, tiers, strict, templates, checks, seen)
            failed += next.result.failedSources
            if (!next.spoiled) return DayPassResult(next.result.buckets, null, first.result.rowsRead, failed, first.result.dailyError, maxOf(first.result.columns, next.result.columns))
        }
    }

    /** One [read]. When [spoiled], rows of a failed source were counted, so [result] has no tiers and the rest must be read again. */
    private class Read(val result: DayPassResult, val spoiled: Boolean = false)

    /** One read of [sources] for [pass], and the daily file when no source failed. */
    private suspend fun read(
        thing: String,
        epochDay: Long,
        sources: List<DailyParquetSource>,
        sink: ParquetSink?,
        nowEpochS: Long,
        tiers: (() -> Aggregator)?,
        strict: Boolean,
        templates: FileTemplates,
        checks: RowChecks,
        seen: RowKeys,
    ): Read {
        val dayStartNs = epochDay * ThingDays.DAY_NS
        val dayEndNs = dayStartNs + ThingDays.DAY_NS
        val aggregator = tiers?.invoke()
        var writing = sink != null
        var dailyError: Exception? = null
        val failed = ArrayList<ArchiveRecord>()
        var rowsRead = 0L

        // 1. Open one source at a time, time its rows, keep those of this day seen for the first time,
        // feed them to the tiers and close it before the next (#61). No other column is decoded yet (#98).
        val opened = ArrayList<Src>()
        val columnOrder = LinkedHashMap<String, ParquetType>()
        val names = HashSet<String>()
        val timestampColumns = HashSet<String>()
        // Output name to the sources' field_id. Older files have none and take the id of the same name
        // from a newer source, dictionaries being append only. Ids that disagree, or that two names share,
        // are dropped.
        val fieldIds = HashMap<String, Int>()
        val conflictingIds = HashSet<String>()
        // Every kept row in source order: its timeline ns and its row inside its source. starts[s] is
        // the first kept row of opened source s.
        var keptUtc = LongArray(256)
        var keptRow = IntArray(256)
        var kept = 0
        val starts = ArrayList<Int>()
        val qc = RowCheckPass(aggregator)
        // True once a source failed after one of its rows went into [seen] and the tiers.
        var spoiled = false
        for (source in sources.sortedWith(compareBy(SOURCE_ORDER) { it.record })) {
            val src = source.record
            val first = kept
            var taken = false
            val one = try {
                require(src.thing == thing) { "source belongs to another thing" }
                source.open().use { pf ->
                    val md = pf.metadata
                    val footer = md.footer
                    require(footer == null || footer.thingId == thing) { "Parquet source belongs to another thing" }
                    rowsRead += DayLimits.counted(pf.numRows)
                    val cache = HashMap<String, ColumnValues?>()
                    fun col(name: String): ColumnValues? = cache.getOrPut(name) { md.leaf(name)?.let { pf.readColumn(it) } }
                    val utc = UtcColumns.readEventNs(pf)?.let(LongColumn::of) ?: return@use null
                    val boot = col(BOOT_ID_COLUMN)?.let(LongColumn::of)
                    val seq = col(ParquetIndexer.SEQ)?.let(LongColumn::of)
                    val tierColumns = aggregator?.columns(::col, md.keyValueMetadata)
                    val rules = if (checks === RowChecks.NONE) emptyList() else checks.of(templates.of(footer).template)
                    val checked = rules.map { check -> qc.source(check) { name -> col(name)?.let(DoubleColumn::of) } }
                    for (i in 0 until utc.size) {
                        if (!utc.has(i)) continue
                        val ns = utc.values[i]
                        if (ns < dayStartNs || ns >= dayEndNs) continue
                        if (!seen.firstSight(boot, seq, i)) continue
                        taken = true
                        if (tierColumns != null) aggregator.accumulate(tierColumns, i, ns)
                        if (kept == keptUtc.size) {
                            keptUtc = keptUtc.copyOf(kept * 2)
                            keptRow = keptRow.copyOf(kept * 2)
                        }
                        keptUtc[kept] = ns
                        keptRow[kept] = i
                        for (c in checked) qc.add(c, kept, i, tierColumns)
                        kept++
                    }
                    if (names.size <= DayLimits.MAX_COLUMNS) pf.leaves.mapTo(names) { it.name }
                    val keepCount = kept - first
                    if (writing) {
                        try {
                            // A source whose rows are all duplicates (or outside the day) stays in the manifest with rows_used 0: provenance, not data.
                            // A geometry column is the cell centre of the row's h3_cell_id. The day file keeps the cell and leaves it out.
                            for (leaf in pf.leaves.filterNot { it.isGeospatial }) {
                                val name = UtcColumns.canonical(leaf.name)
                                val prev = columnOrder[name]
                                columnOrder[name] = if (prev == null) leaf.type else wider(prev, leaf.type) ?: throw ParquetFormatException("'$name' is $prev in one file and ${leaf.type} in another")
                                if (UtcColumns.isUtcInstant(leaf)) {
                                    UtcColumns.nanosPerUnit(leaf)
                                    timestampColumns += name
                                }
                                leaf.fieldId?.let { id ->
                                    val known = fieldIds.getOrPut(name) { id }
                                    if (known != id) conflictingIds += name
                                }
                            }
                        } catch (e: ParquetFormatException) {
                            if (strict) throw e
                            dailyError = e
                            writing = false
                        }
                    }
                    Src(source, pf.numRows, keepCount, footer)
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                if (strict) throw e
                failed += src
                if (taken) spoiled = true
                if (writing) {
                    dailyError = e
                    writing = false
                }
                kept = first
                qc.truncate(first)
                null
            } ?: run {
                kept = first
                qc.truncate(first)
                null
            } ?: continue
            starts += first
            opened += one
            // The index and the file could disagree.
            DayLimits.checkRows(rowsRead)
        }
        // Every row is kept or dropped by now. The keys of a 1 s day take 3 MB, and a local that is no longer
        // read may stay reachable until this function returns, so they are dropped here (#98).
        seen.clear()
        if (spoiled && tiers != null) return Read(DayPassResult(emptyList(), null, rowsRead, failed, dailyError, names.size), spoiled = true)
        // The checks run on the kept rows in timeline order, and flag them in the tiers before these roll up.
        val rowFlags = qc.flags(keptUtc, kept)
        val buckets = aggregator?.buckets().orEmpty()
        if (writing && columnOrder.size > DayLimits.MAX_COLUMNS) {
            dailyError = DayTooLargeException("${columnOrder.size} columns")
            if (strict) throw dailyError
            writing = false
        }
        if (!writing || opened.isEmpty() || kept == 0) return Read(DayPassResult(buckets, null, rowsRead, failed, dailyError, names.size))
        starts += kept

        // 2. Sort the kept rows by timeline, keeping source order for ties.
        val order = IntArray(kept) { it }
        sortByTimeline(order, keptUtc)

        // 3. Columns to write: the union, the manifest index and the check flags.
        // UTC instants are TIMESTAMP(MICROS, UTC) like current device files, and every device column keeps
        // its field_id. The two columns the phone adds have no device id.
        // An id is also dropped when two names carry it, a field id must name one column.
        // A source column of that name, which no board writes, keeps its values and the flags go unwritten.
        val flags = rowFlags.mapKeys { RowChecks.flagsColumn(it.key) }.filterKeys { it !in columnOrder }
        fieldIds.entries.groupBy({ it.value }, { it.key }).values.filter { it.size > 1 }.forEach { conflictingIds += it }
        val columns = columnOrder.map { (name, type) ->
            ParquetWriter.Column(
                name,
                type,
                timestampUtc = ParquetLogicalType.TimeUnit.MICROS.takeIf { name in timestampColumns },
                fieldId = fieldIds[name]?.takeIf { name !in conflictingIds },
            )
        } +
            ParquetWriter.Column(SOURCE_INDEX, ParquetType.INT32) +
            flags.keys.map { ParquetWriter.Column(it, ParquetType.INT32) }
        val utcIndex = columns.indexOfFirst { it.name == UtcColumns.EVENT_US }
        val startsArray = starts.toIntArray()

        // 4. Metadata.
        val appDay = appDay(opened.map { it.footer })
        val complete = nowEpochS >= (epochDay + 1) * 86_400 + COMPLETE_GRACE_S
        val meta = LinkedHashMap<String, String>().apply {
            appDay?.let { put(AppDay.KEY, it.encode()) }
            put("day", ArchiveLayout.dayLabel(epochDay))
            put("derived_by", BUILDER)
            put("derived_version", DERIVED_VERSION)
            put("source_count", opened.size.toString())
            put("coverage_rows", kept.toString())
            put("complete", complete.toString())
            for ((key, ran) in qc.checks) {
                if (RowChecks.flagsColumn(key) !in flags) continue
                put(RowChecks.checksKey(key), ran.joinToString(",") { it.id })
                put(RowChecks.judgedKey(key), ran.flatMapTo(HashSet()) { it.judged }.sorted().joinToString(","))
            }
        }

        val writer = ParquetWriter(
            sink!!,
            columns,
            ParquetCodec.LZ4_RAW,
            meta,
            BUILDER,
            sortedBy = utcIndex.takeIf { it >= 0 },
            pageIndex = true,
        )
        // 5. One hourly row group at a time. A source is decoded when its first hour is written and
        // dropped after its last one, so memory holds the sources of about one hour, not the day (#98).
        val rows = Rows(order, keptRow, startsArray)
        val bounds = ArrayList<Int>()
        var at = 0
        while (at < kept) {
            bounds += at
            val hour = keptUtc[order[at]].floorDiv(HOUR_NS)
            while (at < kept && keptUtc[order[at]].floorDiv(HOUR_NS) == hour) at++
        }
        bounds += kept
        val lastGroup = IntArray(opened.size) { -1 }
        for (g in 0 until bounds.size - 1) for (j in bounds[g] until bounds[g + 1]) lastGroup[rows.source(j)] = g
        val live = arrayOfNulls<Map<String, ColumnValues>>(opened.size)
        // The bytes [live] holds, and its text by column.
        var held = 0L
        val text = HashMap<String, Long>()
        fun count(source: Map<String, ColumnValues>, sign: Int) {
            for ((name, column) in source) {
                held += sign * DayLimits.bytesOf(column)
                val bytes = DayLimits.textOf(column)
                if (bytes > 0) text[name] = (text[name] ?: 0L) + sign * bytes
            }
        }
        var footerText = 0L
        var groups = 0
        try {
            writer.begin()
            for (g in 0 until bounds.size - 1) {
                val from = bounds[g]
                val to = bounds[g + 1]
                // The hour is checked with every column of the day before a file is decoded, and again after each one.
                DayLimits.checkHour(to - from, columns, held, text)
                for (j in from until to) {
                    val s = rows.source(j)
                    if (live[s] != null) continue
                    val decoded = decode(opened[s])
                    live[s] = decoded
                    count(decoded, 1)
                    DayLimits.checkHour(to - from, columns, held, text)
                }
                val hour = gather(columns, opened, live, rows, flags, from, to)
                footerText += hour.sumOf(DayLimits::footerTextOf)
                DayLimits.checkFooterText(footerText)
                writer.rowGroup(hour)
                groups++
                for (s in opened.indices) {
                    if (lastGroup[s] != g) continue
                    live[s]?.let { count(it, -1) }
                    live[s] = null
                }
            }
            writer.finish()
        } catch (e: CancellationException) {
            throw e
        } catch (e: SourceFailure) {
            if (strict) throw e.cause
            failed += e.record
            return Read(DayPassResult(buckets, null, rowsRead, failed, e.cause, names.size))
        } catch (e: Exception) {
            if (strict) throw e
            // The daily output is rebuildable. A failed sink must not discard the already decoded tiers.
            return Read(DayPassResult(buckets, null, rowsRead, failed, e, names.size))
        }
        val daily = DailyParquetResult(
            kept,
            columns.map { it.name },
            groups,
            complete,
            opened.map { s -> DailyParquetContribution(s.row, s.keepCount) },
        )
        return Read(DayPassResult(buckets, daily, rowsRead, failed, null, names.size))
    }

    /**
     * Every column of [src], reopened, by canonical name. UTC instants are stored in microseconds under
     * their current name, whatever the source wrote. Each leaf is read the way the tiers' cache read it.
     */
    private suspend fun decode(src: Src): Map<String, ColumnValues> = try {
        src.source.open().use { pf ->
            if (pf.numRows != src.numRows) throw ParquetFormatException("source changed between passes")
            val md = pf.metadata
            pf.leaves.filterNot { it.isGeospatial }.associate { leaf ->
                val values = md.leaf(leaf.name)?.let { pf.readColumn(it) } ?: pf.readColumn(leaf)
                UtcColumns.canonical(leaf.name) to if (UtcColumns.isUtcInstant(leaf)) UtcColumns.toMicros(values, leaf) else values
            }
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: Exception) {
        throw SourceFailure(src.row, e)
    }

    /** The kept rows in output order. Position [j] is kept row `order[j]`, of source [source] and row [row] there. */
    private class Rows(val order: IntArray, private val keptRow: IntArray, private val starts: IntArray) {
        fun source(j: Int): Int {
            val k = order[j]
            // The last start at or before k, a binary search over the opened sources.
            var lo = 0
            var hi = starts.size - 2
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (starts[mid] <= k) lo = mid else hi = mid - 1
            }
            return lo
        }

        fun row(j: Int): Int = keptRow[order[j]]
    }

    /** A stable sort of [order] by `utc[order[i]]`, a no-op when the rows already come in order. */
    internal fun sortByTimeline(order: IntArray, utc: LongArray) {
        var sorted = true
        for (i in 1 until order.size) if (utc[order[i]] < utc[order[i - 1]]) { sorted = false; break }
        if (sorted) return
        var src = order
        var dst = IntArray(order.size)
        var width = 1
        while (width < order.size) {
            var lo = 0
            while (lo < order.size) {
                val mid = minOf(lo + width, order.size)
                val hi = minOf(lo + 2 * width, order.size)
                var a = lo
                var b = mid
                var o = lo
                while (a < mid && b < hi) dst[o++] = if (utc[src[b]] < utc[src[a]]) src[b++] else src[a++]
                while (a < mid) dst[o++] = src[a++]
                while (b < hi) dst[o++] = src[b++]
                lo = hi
            }
            val t = src
            src = dst
            dst = t
            width *= 2
        }
        if (src !== order) src.copyInto(order)
    }

    /** Builds one row group's columns by gathering output rows [from] until [to] from the [live] decoded sources. */
    private fun gather(
        columns: List<ParquetWriter.Column>,
        opened: List<Src>,
        live: Array<Map<String, ColumnValues>?>,
        rows: Rows,
        flags: Map<String, IntArray>,
        from: Int,
        to: Int,
    ): List<ColumnValues> {
        val n = to - from
        val src = IntArray(n) { rows.source(from + it) }
        val row = IntArray(n) { rows.row(from + it) }
        return columns.map { c ->
            if (c.name == SOURCE_INDEX) {
                ColumnValues.Int32(src.copyOf(), null)
            } else if (c.name in flags) {
                val own = flags.getValue(c.name)
                val v = IntArray(n) { own[rows.order[from + it]] }
                val valid = BooleanArray(n) { v[it] >= 0 }
                for (k in 0 until n) if (!valid[k]) v[k] = 0
                ColumnValues.Int32(v, valid.takeIf { it.any { b -> !b } })
            } else {
                val perSource = Array(opened.size) { live[it]?.get(c.name) }
                when (c.type) {
                    ParquetType.INT32 -> {
                        val v = IntArray(n); val valid = BooleanArray(n)
                        for (k in 0 until n) { val col = perSource[src[k]]; val i = row[k]; if (col != null && !col.isNull(i)) { v[k] = (col as ColumnValues.Int32).values[i]; valid[k] = true } }
                        ColumnValues.Int32(v, valid.takeIf { it.any { b -> !b } })
                    }
                    ParquetType.INT64 -> {
                        val v = LongArray(n); val valid = BooleanArray(n)
                        for (k in 0 until n) { val col = perSource[src[k]]; val i = row[k]; if (col != null && !col.isNull(i)) { v[k] = if (col is ColumnValues.Int32) col.values[i].toLong() else (col as ColumnValues.Int64).values[i]; valid[k] = true } }
                        ColumnValues.Int64(v, valid.takeIf { it.any { b -> !b } })
                    }
                    ParquetType.FLOAT -> {
                        val v = FloatArray(n); val valid = BooleanArray(n)
                        for (k in 0 until n) { val col = perSource[src[k]]; val i = row[k]; if (col != null && !col.isNull(i)) { v[k] = (col as ColumnValues.Float32).values[i]; valid[k] = true } }
                        ColumnValues.Float32(v, valid.takeIf { it.any { b -> !b } })
                    }
                    ParquetType.DOUBLE -> {
                        val v = DoubleArray(n); val valid = BooleanArray(n)
                        for (k in 0 until n) { val col = perSource[src[k]]; val i = row[k]; if (col != null && !col.isNull(i)) { v[k] = col.asDouble(i)!!; valid[k] = true } }
                        ColumnValues.Float64(v, valid.takeIf { it.any { b -> !b } })
                    }
                    ParquetType.BYTE_ARRAY -> {
                        val offsets = IntArray(n + 1)
                        for (k in 0 until n) {
                            val col = perSource[src[k]] as? ColumnValues.Binary
                            offsets[k + 1] = offsets[k] + if (col != null && !col.isNull(row[k])) col.length(row[k]) else 0
                        }
                        val data = ByteArray(offsets[n])
                        val valid = BooleanArray(n)
                        for (k in 0 until n) {
                            val col = perSource[src[k]] as? ColumnValues.Binary ?: continue
                            val i = row[k]
                            if (col.isNull(i)) continue
                            valid[k] = true
                            col.data.copyInto(data, offsets[k], col.offsets[i], col.offsets[i + 1])
                        }
                        ColumnValues.Binary(offsets, data, valid.takeIf { it.any { b -> !b } })
                    }
                    else -> throw ParquetFormatException("unsupported derived column type ${c.type}")
                }
            }
        }
    }

    const val BUILDER = "opensensor.space shared derived-v5"

    /**
     * The `derived_version` of a day file, in step with [BUILDER]. A change a reader of the day file
     * must know about bumps both. An optional key or column, such as the [RowChecks.CHECKS_KEY] and
     * [RowChecks.FLAGS_COLUMN] of #91, does not, because a reader without it reads every row as before.
     * The day signature, not this value, decides which days rebuild.
     */
    const val DERIVED_VERSION = "5"
    const val SOURCE_INDEX = "source_file_index"
    const val HOUR_NS = 3_600L * 1_000_000_000L
    const val COMPLETE_GRACE_S = 30 * 60L

    /** The daily builder's established duplicate preference, real UTC first, then source name. */
    val SOURCE_ORDER: Comparator<ArchiveRecord> = compareBy({ it.firstUtcNs ?: Long.MAX_VALUE }, { it.name })

    /**
     * The app-private [AppDay] entry of a day file built from sources with [footers], null when no
     * source says anything. It holds only what the app reads back. The shortest positive interval, as a
     * tier bucket keeps it, and each digest only when every source names the same one. A day mixing
     * dictionaries or templates carries none, and its rows go back to the raw files. The day file never
     * writes the `opensensor` key, because it cannot fill a value that validates against
     * stac-opensensor `footer.json`.
     */
    fun appDay(footers: List<OpenSensorFooter?>): AppDay? {
        fun <T> agreed(pick: (OpenSensorFooter?) -> T?): T? = footers.map(pick).distinct().singleOrNull()
        val day = AppDay(
            sampleIntervalMs = footers.mapNotNull { it?.sampleIntervalMs }.minOrNull(),
            dict = agreed { it?.dictionarySha256 },
            desc = agreed { it?.templateSha256 },
        )
        return day.takeIf { it != AppDay() }
    }
}
