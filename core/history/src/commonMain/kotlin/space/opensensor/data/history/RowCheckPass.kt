package space.opensensor.data.history

import space.opensensor.model.RowCheck

/**
 * The [RowCheck] inputs of one thing-day, captured while [DailyParquetBuilder.pass] times the rows,
 * so no source is decoded twice (#91). Rows are grouped by check, one per sensor with rules, each group
 * runs once over its rows in timeline order, and the flags go back to each kept row under the check's
 * [RowCheck.key]. With an [aggregator] each flagged row is
 * also marked there, for the tier companions. Raw values are only read.
 */
internal class RowCheckPass(private val aggregator: Aggregator?) {
    private val groups = LinkedHashMap<RowCheck, Group>()

    /** One check's rows. [kept] is each row's kept index, [values] its check columns, [clean] its cleaned metric values. */
    class Group(val check: RowCheck, cleaned: Int) {
        var size = 0
        var kept = IntArray(INITIAL)
        val values = Array(check.columns.size) { DoubleArray(INITIAL) }
        val clean = Array(cleaned) { DoubleArray(INITIAL) }

        /** Drops the rows of a failed source, every row at or after kept index [first]. */
        fun truncate(first: Int) {
            while (size > 0 && kept[size - 1] >= first) size--
        }

        fun grow() {
            val c = kept.size * 2
            kept = kept.copyOf(c)
            for (k in values.indices) values[k] = values[k].copyOf(c)
            for (k in clean.indices) clean[k] = clean[k].copyOf(c)
        }
    }

    /** The reader of one source's columns for one check. */
    class Source(val group: Group, val columns: List<DoubleColumn?>)

    /** The group of [check] for a source whose [column] reads its decoded columns. */
    fun source(check: RowCheck, column: (String) -> DoubleColumn?): Source {
        val group = groups.getOrPut(check) { Group(check, aggregator?.cleaned?.size ?: 0) }
        return Source(group, check.columns.map(column))
    }

    /**
     * Captures row [i] of [source], kept at index [keptIndex], and from [tier] its value of each cleaned
     * metric the check judges ([RowCheck.judged]). A metric of another sensor stays `NaN`, so a flag of
     * this check never takes a row from it.
     */
    fun add(source: Source, keptIndex: Int, i: Int, tier: Aggregator.Columns?) {
        val g = source.group
        if (g.size == g.kept.size) g.grow()
        val at = g.size++
        g.kept[at] = keptIndex
        for (k in source.columns.indices) {
            val col = source.columns[k]
            g.values[k][at] = if (col != null && col.has(i)) col.values[i] else Double.NaN
        }
        if (tier != null && aggregator != null) {
            for (j in g.clean.indices) {
                g.clean[j][at] = if (aggregator.cleanedColumn(j) in g.check.judged) aggregator.valueOf(tier, aggregator.cleaned[j], i) else Double.NaN
            }
        }
    }

    /** Forgets the rows of a failed source, from kept index [first] on. */
    fun truncate(first: Int) {
        for (g in groups.values) g.truncate(first)
    }

    /** The checks that read any kept row by their key, in first use order. */
    val checks: Map<String, List<RowCheck>> get() = groups.values.filter { it.size > 0 }.map { it.check }.groupBy { it.key }

    /**
     * Runs every check and returns each kept row's flags by [RowCheck.key], -1 for a row that key's checks
     * did not read. A key none of whose checks read a row is not in the map. [keptUtc] holds the kept
     * rows' timeline instants in nanoseconds.
     */
    fun flags(keptUtc: LongArray, kept: Int): Map<String, IntArray> {
        val byKey = LinkedHashMap<String, IntArray>()
        for (g in groups.values) {
            if (g.size == 0) continue
            val out = byKey.getOrPut(g.check.key) { IntArray(kept) { -1 } }
            val times = LongArray(g.size) { keptUtc[g.kept[it]] }
            val order = IntArray(g.size) { it }
            DailyParquetBuilder.sortByTimeline(order, times)
            val timeMs = LongArray(g.size) { times[order[it]].floorDiv(NS_PER_MS) }
            val values = g.values.map { v -> DoubleArray(g.size) { v[order[it]] } }
            val flags = g.check.flags(timeMs, values)
            for (p in 0 until g.size) {
                val e = order[p]
                val k = g.kept[e]
                out[k] = flags[p]
                // A note keeps the row, so it takes no value out.
                val removes = flags[p] and g.check.notes.inv() != 0
                if (flags[p] != 0) aggregator?.flag(keptUtc[k], g.check.key, flags[p]) { j -> if (removes) g.clean[j][e] else Double.NaN }
            }
        }
        return byKey
    }

    private companion object {
        const val INITIAL = 256
        const val NS_PER_MS = 1_000_000L
    }
}
