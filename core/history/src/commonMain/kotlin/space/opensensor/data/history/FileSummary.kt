package space.opensensor.data.history

import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.model.ValidityGate

/**
 * One archived Parquet file folded into one chart column — the "chart by file" view on the Files
 * screen, a diagnostic the time-binned History hides: a 3-row FLUSH file, a file placed by a time
 * estimate, a window that overlaps its neighbour, a file whose rows are all warm-up.
 *
 * Every row counts, timed or not, so [rows] is the whole file. [timedRows] says how many of them sit on
 * the timeline and [firstS]/[lastS] is that span, null when none does. Aggregates are over every
 * metric the file's template defines, like [Aggregator], with that template's gates and aggregates.
 */
data class FileSummary(
    val name: String,
    val rows: Int,
    /** Rows with a real event time. */
    val timedRows: Int,
    /** Timeline span in epoch seconds, null when no row has a time. */
    val firstS: Long?,
    val lastS: Long?,
    val metrics: Map<String, MetricAgg>,
    /** The quantity each of [metrics] is in this file ([MetricSpec.property]), by metric id. */
    val properties: Map<String, String> = emptyMap(),
) {
    /** The rollup of [metric], or null when the file has none, or gives its id to another quantity. */
    fun agg(metric: MetricSpec): MetricAgg? = metrics[metric.id]?.takeIf { (properties[metric.id] ?: metric.property) == metric.property }

    /** The file has no place on the timeline at all. */
    val untimed: Boolean get() = timedRows == 0

    /**
     * As one drawn column at slot [index] (the strip's x-axis is the file index, not time, so a 3-row
     * file is as visible as a full window): mean and peak of [metric], coverage = share of the file's
     * rows that passed the gate (a warm-up file is faint).
     */
    fun column(index: Int, metric: MetricSpec): HistoryColumn {
        val a = agg(metric)
        return HistoryColumn(
            startS = index.toLong(),
            endS = index + 1L,
            mean = a?.mean,
            max = if (metric.envelope) a?.max else null,
            coverage = if (rows == 0) 0f else ((a?.n ?: 0).toFloat() / rows).coerceIn(0f, 1f),
            estimatedShare = 0f,
        )
    }

    companion object {
        /** Folds [file]. */
        fun of(
            name: String,
            file: ParquetFile,
            templates: FileTemplates = FileTemplates.SERVED,
            metrics: List<MetricSpec> = templates.metrics,
        ): FileSummary {
            val md = file.metadata
            fun col(colName: String): ColumnValues? = md.leaf(colName)?.let { file.readColumn(it) }
            val rows = file.numRows.toInt()
            val utc = UtcColumns.readEventNs(file)
            var timed = 0
            var first = Long.MAX_VALUE
            var last = Long.MIN_VALUE
            for (i in 0 until rows) {
                val ns = utc?.asLong(i) ?: continue
                timed++
                if (ns < first) first = ns
                if (ns > last) last = ns
            }
            val bound = templates.of(md.keyValueMetadata).bind(metrics)
            val gates = HashMap<ValidityGate, GateColumn>()
            val doubles = HashMap<String, DoubleColumn?>()
            fun double(name: String) = doubles.getOrPut(name) { col(name)?.let(DoubleColumn::of) }
            val per = LinkedHashMap<String, MetricAgg>()
            for ((k, spec) in bound.withIndex()) {
                if (spec == null) continue
                val stored = double(spec.column) ?: continue
                val colv = if (spec.derived) stored.correctedBy(spec, spec.auxColumn?.let(::double)) else stored
                val gate = spec.gate?.let { g -> gates.getOrPut(g) { GateColumn(g, col(g.column)) } }
                val rollup = Rollup(spec.aggregate)
                for (i in 0 until rows) {
                    if (gate != null && !gate.passes(i)) continue
                    if (!colv.has(i)) continue
                    val v = colv.values[i]
                    if (v.isNaN() || v.isInfinite()) continue
                    rollup.add(v, i.toLong())
                }
                rollup.agg()?.let { per[metrics[k].id] = it }
            }
            return FileSummary(
                name = name,
                rows = rows,
                timedRows = timed,
                firstS = if (timed > 0) first.floorDiv(1_000_000_000L) else null,
                lastS = if (timed > 0) last.floorDiv(1_000_000_000L) else null,
                metrics = per,
                properties = bound.filterNotNull().filter { it.id in per }.associate { it.id to it.property },
            )
        }
    }
}
