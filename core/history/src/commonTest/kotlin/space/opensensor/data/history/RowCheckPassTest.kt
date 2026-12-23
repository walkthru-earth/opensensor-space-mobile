package space.opensensor.data.history

import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.AirQc
import space.opensensor.family.air.QcFlags
import space.opensensor.family.air.SensirionQc
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** #98. The packed [RowCheckPass] gives the flags and the tier companions of the pass that kept the day as doubles. */
class RowCheckPassTest {
    init {
        AirFamily.install()
    }

    /** The installed check of the board, here with its humidity, and one with notes and a status register under a second key. */
    private val checks = RowChecks.INSTALLED.of(coreS3Template).map { (it as AirQc).copy(rh = AirFamily.RELATIVE_HUMIDITY) } +
        SensirionQc("other", AirMetrics.PM25.column, "pm10_atmospheric_ug_m3", AirMetrics.HUMIDITY.column, "sensor_status", 1L, setOf(AirMetrics.PM25.column))

    private class Outcome(val oldFlags: Map<String, IntArray>, val newFlags: Map<String, IntArray>, val oldBuckets: List<Bucket>, val newBuckets: List<Bucket>)

    /** Both passes over [files] of one thing, the way [DailyParquetBuilder] feeds them, with [failed] forgotten after its rows went in. */
    private fun run(files: List<ByteArray>, failed: Int = -1): Outcome {
        val oldTiers = Aggregator("thing-a", templates = CoreS3Files)
        val newTiers = Aggregator("thing-a", templates = CoreS3Files)
        val old = WholeDayRowCheckPass(oldTiers)
        val new = RowCheckPass(newTiers)
        val utcOfKept = ArrayList<Long>()
        for ((f, bytes) in files.withIndex()) {
            val first = utcOfKept.size
            ParquetFile.wrap(bytes).use { pf ->
                val md = pf.metadata
                fun col(name: String): ColumnValues? = md.leaf(name)?.let { pf.readColumn(it) }
                val utc = UtcColumns.readEventNs(pf)?.let(LongColumn::of) ?: return@use
                val oldColumns = oldTiers.columns(::col, md.keyValueMetadata)
                val newColumns = newTiers.columns(::col, md.keyValueMetadata)
                val oldSources = checks.map { c -> old.source(c) { name -> col(name)?.let(DoubleColumn::of) } }
                val newSources = checks.map { c -> new.source(c) { name -> col(name)?.let(DoubleColumn::of) } }
                for (i in 0 until utc.size) {
                    if (!utc.has(i)) continue
                    oldTiers.accumulate(oldColumns, i, utc.values[i])
                    newTiers.accumulate(newColumns, i, utc.values[i])
                    for (s in oldSources) old.add(s, utcOfKept.size, i, oldColumns)
                    for (s in newSources) new.add(s, utcOfKept.size, i, newColumns)
                    utcOfKept += utc.values[i]
                }
            }
            if (f == failed) {
                while (utcOfKept.size > first) utcOfKept.removeAt(utcOfKept.lastIndex)
                old.truncate(first)
                new.truncate(first)
            }
        }
        val times = utcOfKept.toLongArray()
        assertEquals(old.checks, new.checks)
        val out = Outcome(old.flags(times, times.size), new.flags(times, times.size), oldTiers.buckets(), newTiers.buckets())
        assertEquals(old.checks, new.checks, "the ids for the footer outlive the rows")
        return out
    }

    private fun assertSame(out: Outcome, label: String) {
        assertEquals(out.oldFlags.keys, out.newFlags.keys, label)
        for ((key, flags) in out.oldFlags) assertContentEquals(flags, out.newFlags[key], "$label $key")
        assertEquals(out.oldBuckets, out.newBuckets, label)
    }

    @Test
    fun everyFixtureHasTheSameFlagsAndTiers() {
        val names = listOf(
            "device/v1-lz4-90rows-dated.parquet",
            "device/v2-lz4-4rows-dated.parquet",
            "device/v3-board-2rg-105rows.parquet",
            "device/v3-board-2rg-180rows.parquet",
            "v3/v3-contract-lz4-anchored.parquet",
            "v3/v3-hourly-lz4.parquet",
            "v3/v3-max-groups-lz4.parquet",
            "v3/v3-one-lz4.parquet",
        )
        for (name in names) assertSame(run(listOf(fixtureBytes("parquet/$name"))), name)
        assertSame(run(names.map { fixtureBytes("parquet/$it") }), "all in one day")
        assertSame(run(listOf(humidPm25Parquet())), "humid")
    }

    @Test
    fun aDayWithGapsMissingValuesClockStepsAndLateRowsHasTheSameFlagsAndTiers() {
        val files = hardDay().map { it.second }
        val out = run(files)
        assertSame(out, "hard day")
        val raised = out.newFlags.getValue("").fold(0) { all, f -> if (f > 0) all or f else all }
        assertEquals(QcFlags.PM25_ABOVE_PM10 or QcFlags.FLATLINE or QcFlags.SPIKE or QcFlags.HIGH_HUMIDITY, raised, "the day raises every Plantower rule")
        assertTrue(out.newBuckets.any { b -> b.metrics.keys.any { it.endsWith("~clean") } })
        for (f in files.indices) assertSame(run(files, failed = f), "source $f failed")
    }

    @Test
    fun theDailyFileOfTheHardDayIsTheSameWithTheRowsInAnyFileOrder() {
        // The builder sorts its sources, so the capture order is the same and so is every byte.
        fun build(sources: List<Pair<ArchiveRecord, ByteArray>>): ByteArray {
            val sink = MemorySink()
            DailyParquetBuilder.build("thing-a", HARD_DAY, sources.map { (r, b) -> DailyParquetSource(r) { ParquetFile.wrap(b) } }, sink, 0, templates = CoreS3Files)
            return sink.toByteArray()
        }
        assertContentEquals(build(hardDay()), build(hardDay().reversed()))
    }

    @Test
    fun aPackedColumnReturnsEveryValueItWasGiven() {
        val odd = listOf(0.0, -0.0, 1.0, 65_534.0, 65_535.0, -3.0, 16_777_217.0, 0.1, -12.5, Double.NaN, Double.POSITIVE_INFINITY, Double.NEGATIVE_INFINITY, Double.MAX_VALUE, Double.MIN_VALUE, 2_147_483_647.0)
        val n = PackedColumn.BLOCK * 10 + 7
        // Blocks of whole numbers only, and blocks that widen part way.
        val values = DoubleArray(n) { i -> if (i / PackedColumn.BLOCK % 2 == 1 && i % PackedColumn.BLOCK > 900) odd[i % odd.size] else (i % 500).toDouble() }
        val column = PackedColumn()
        for (i in 0 until n) column[i] = values[i]
        for (i in 0 until n) assertEquals(values[i].toBits(), column[i].toBits(), "row $i")
        // Rows of a failed source are written over.
        column[901 + PackedColumn.BLOCK] = 3.0
        column[2] = 0.3
        assertEquals(3.0, column[901 + PackedColumn.BLOCK])
        assertEquals(0.3, column[2])
        assertEquals(1.0, column[1])
    }
}
