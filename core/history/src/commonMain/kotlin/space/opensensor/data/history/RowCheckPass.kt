package space.opensensor.data.history

import space.opensensor.model.RowCheck
import space.opensensor.model.RowValues

/**
 * The [RowCheck] inputs of one thing-day, captured while [DailyParquetBuilder.pass] times the rows,
 * so no source is decoded twice (#91). Rows are grouped by check, one per sensor with rules, each group
 * runs once over its rows in timeline order, and the flags go back to each kept row under the check's
 * [RowCheck.key]. With an [aggregator] each flagged row is
 * also marked there, for the tier companions. Raw values are only read.
 *
 * A check needs the whole day. Its rows come in timeline order, which a late or overlapping source can
 * still change, and a check may take a statistic of the whole day, such as its median step. So the day is kept, packed in
 * [PackedColumn]s, read in place by the checks and dropped by [flags] before the daily file is written (#98).
 */
internal class RowCheckPass(private val aggregator: Aggregator?) {
    private val groups = LinkedHashMap<RowCheck, Group>()

    /** One check's rows. [keptOf] is each row's kept index, [values] its check columns, [clean] its cleaned metric values. */
    class Group(val check: RowCheck, cleaned: Int) {
        var size = 0

        // The rows of a source are kept one after another, so a run of them needs only its start.
        private var runs = 0
        private var runAt = IntArray(16)
        private var runKept = IntArray(16)

        /** Takes the next row, kept at [keptIndex], and returns its place in the columns. */
        fun next(keptIndex: Int): Int {
            if (runs == 0 || keptIndex != runKept[runs - 1] + size - runAt[runs - 1]) {
                if (runs == runAt.size) {
                    runAt = runAt.copyOf(runs * 2)
                    runKept = runKept.copyOf(runs * 2)
                }
                runAt[runs] = size
                runKept[runs++] = keptIndex
            }
            return size++
        }

        /** The kept index of row [at]. */
        fun keptOf(at: Int): Int {
            var lo = 0
            var hi = runs - 1
            while (lo < hi) {
                val mid = (lo + hi + 1) ushr 1
                if (runAt[mid] <= at) lo = mid else hi = mid - 1
            }
            return runKept[lo] + at - runAt[lo]
        }

        val values = List(check.columns.size) { PackedColumn() }
        val clean = List(cleaned) { PackedColumn() }

        /** Drops the rows of a failed source, every row at or after kept index [first]. */
        fun truncate(first: Int) {
            while (runs > 0 && runKept[runs - 1] >= first) size = runAt[--runs]
            if (runs > 0) size = minOf(size, runAt[runs - 1] + first - runKept[runs - 1])
        }

        /** Drops the rows once the check has run. [size] stays, it says the check read a row. */
        fun release() {
            for (column in values) column.clear()
            for (column in clean) column.clear()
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
        val at = g.next(keptIndex)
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
     * rows' timeline instants in nanoseconds. It drops the captured rows, so it runs once, after the last [add].
     */
    fun flags(keptUtc: LongArray, kept: Int): Map<String, IntArray> {
        val byKey = LinkedHashMap<String, IntArray>()
        for (g in groups.values) {
            if (g.size == 0) continue
            val out = byKey.getOrPut(g.check.key) { IntArray(kept) { -1 } }
            // A check that read every row needs no copy of their times.
            val times = if (g.size == kept) keptUtc else LongArray(g.size) { keptUtc[g.keptOf(it)] }
            val order = IntArray(g.size) { it }
            DailyParquetBuilder.sortByTimeline(order, times)
            val timeMs = LongArray(g.size) { times[order[it]].floorDiv(NS_PER_MS) }
            val values = g.values.map { v -> RowValues { v[order[it]] } }
            val flags = g.check.flags(timeMs, values)
            for (p in 0 until g.size) {
                val e = order[p]
                val k = g.keptOf(e)
                out[k] = flags[p]
                // A note keeps the row, so it takes no value out.
                val removes = flags[p] and g.check.notes.inv() != 0
                if (flags[p] != 0) aggregator?.flag(keptUtc[k], g.check.key, flags[p]) { j -> if (removes) g.clean[j][e] else Double.NaN }
            }
            g.release()
        }
        return byKey
    }

    private companion object {
        const val NS_PER_MS = 1_000_000L
    }
}

/**
 * A growing column of doubles in blocks of [BLOCK] rows, so growth copies nothing. Each block is held in
 * the smallest of three forms that keeps every value it was given, and moves to the next at the first
 * value that does not fit. Whole numbers from 0 to 65534 take two bytes, as the particle counts and the
 * whole µg/m³ of a board are. Then floats, then doubles. A missing value, `NaN`, fits all three.
 */
internal class PackedColumn {
    /** Per block a [ShortArray], a [FloatArray] or a [DoubleArray], null before its first row. */
    private var blocks = arrayOfNulls<Any>(4)

    operator fun get(i: Int): Double = read(blocks[i ushr SHIFT], i and MASK)

    operator fun set(i: Int, value: Double) {
        val block = i ushr SHIFT
        if (block >= blocks.size) blocks = blocks.copyOf(maxOf(block + 1, blocks.size * 2))
        var held = blocks[block] ?: ShortArray(BLOCK)
        if (held is ShortArray && !isShort(value)) held = FloatArray(BLOCK).also { wide -> for (k in 0 until BLOCK) wide[k] = read(blocks[block], k).toFloat() }
        if (held is FloatArray && !isFloat(value)) held = DoubleArray(BLOCK).also { wide -> for (k in 0 until BLOCK) wide[k] = read(blocks[block], k) }
        blocks[block] = held
        when (held) {
            is ShortArray -> held[i and MASK] = (if (value.isNaN()) MISSING else value.toInt()).toShort()
            is FloatArray -> held[i and MASK] = value.toFloat()
            is DoubleArray -> held[i and MASK] = value
        }
    }

    /** Drops every value. */
    fun clear() {
        blocks = arrayOfNulls(0)
    }

    companion object {
        private const val SHIFT = 11

        /** Rows per block. */
        const val BLOCK = 1 shl SHIFT
        private const val MASK = BLOCK - 1
        private const val MISSING = 0xFFFF

        private fun read(block: Any?, k: Int): Double = when (block) {
            is ShortArray -> (block[k].toInt() and 0xFFFF).let { if (it == MISSING) Double.NaN else it.toDouble() }
            is FloatArray -> block[k].toDouble()
            is DoubleArray -> block[k]
            else -> 0.0
        }

        /** The bits are compared, so -0.0 is not taken for 0. */
        private fun isShort(value: Double): Boolean =
            value.isNaN() || (value >= 0.0 && value < MISSING && value.toInt().toDouble().toRawBits() == value.toRawBits())

        private fun isFloat(value: Double): Boolean = value.isNaN() || value.toFloat().toDouble() == value
    }
}
