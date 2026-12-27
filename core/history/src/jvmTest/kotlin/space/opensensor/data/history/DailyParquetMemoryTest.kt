package space.opensensor.data.history

import kotlinx.coroutines.runBlocking
import kotlinx.coroutines.test.runTest
import org.junit.Assert.assertArrayEquals
import org.junit.Assert.assertEquals
import org.junit.Assert.assertThrows
import org.junit.Assert.assertTrue
import org.junit.Test
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.family.air.AirFamily
import space.opensensor.model.RowCheck
import space.opensensor.model.RowValues
import kotlin.time.Duration.Companion.minutes

/**
 * #98. Peak heap of one thing-day build, the streaming [DailyParquetBuilder] against the builder
 * that held every decoded column of the day ([PreStreamingDailyParquetBuilder]). The heap is probed
 * after a full GC at every source open and every sink write, so the peak is what the build keeps
 * reachable, not what it allocates on the way. A JVM measurement, the 2 GB phone is still to measure.
 * The full GCs take 10 to 40 s a test on a Mac and longer on a CI runner, hence the longer timeout.
 */
class DailyParquetMemoryTest {
    init {
        AirFamily.install()
    }

    private val board = fixtureBytes("parquet/device/v3-board-2rg-180rows.parquet")

    /** [files] files of [rowsPerFile] rows over [fileSeconds] each, every column of the board file, one UTC day. */
    private fun day(epochDay: Long, rowsPerFile: Int, files: Int = 96, fileSeconds: Long = 900L): List<Pair<ArchiveRecord, ByteArray>> {
        val raw = ParquetFile.wrap(board)
        val thing = raw.metadata.footer?.thingId ?: "memory-thing"
        val base = raw.leaves.map { raw.readColumn(it) }
        return (0 until files).map { f ->
            val values = raw.leaves.mapIndexed { c, leaf ->
                val col = base[c]
                when (leaf.name) {
                    UtcColumns.EVENT_US -> ColumnValues.Int64(LongArray(rowsPerFile) { i -> (epochDay * 86_400L + f * fileSeconds) * 1_000_000L + i * (fileSeconds * 1_000_000L / rowsPerFile) }, null)
                    ParquetIndexer.SEQ -> ColumnValues.Int32(IntArray(rowsPerFile) { i -> f * rowsPerFile + i }, null)
                    else -> tile(col, rowsPerFile)
                }
            }
            val sink = MemorySink()
            val writer = ParquetWriter(sink, raw.leaves.map { ParquetWriter.Column(it.name, it.type, timestampUtc = it.timestampUtcUnit, fieldId = it.fieldId) }, keyValueMetadata = raw.metadata.keyValueMetadata)
            writer.begin()
            writer.rowGroup(values)
            writer.finish()
            val bytes = sink.toByteArray()
            val index = ParquetIndexer.index(ParquetFile.wrap(bytes), templates = CoreS3Files)
            ArchiveRecord(
                thing, "memory/$f.parquet", bytes.size.toLong(), f.toLong(), "sha-$f", 1, "fixture",
                indexedAtEpochMs = 1, rows = index.rows, bootId = index.bootId, utcRows = index.utcRows,
                firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs, firstSeq = index.firstSeq, lastSeq = index.lastSeq,
            ) to bytes
        }
    }

    private fun tile(col: ColumnValues, n: Int): ColumnValues {
        val m = col.size
        fun valid() = BooleanArray(n) { !col.isNull(it % m) }.takeIf { v -> v.any { !it } }
        return when (col) {
            is ColumnValues.Int32 -> ColumnValues.Int32(IntArray(n) { col.values[it % m] }, valid())
            is ColumnValues.Int64 -> ColumnValues.Int64(LongArray(n) { col.values[it % m] }, valid())
            is ColumnValues.Float32 -> ColumnValues.Float32(FloatArray(n) { col.values[it % m] }, valid())
            is ColumnValues.Float64 -> ColumnValues.Float64(DoubleArray(n) { col.values[it % m] }, valid())
            is ColumnValues.Binary -> {
                val offsets = IntArray(n + 1)
                for (i in 0 until n) offsets[i + 1] = offsets[i] + if (col.isNull(i % m)) 0 else col.length(i % m)
                val data = ByteArray(offsets[n])
                for (i in 0 until n) if (!col.isNull(i % m)) col.data.copyInto(data, offsets[i], col.offsets[i % m], col.offsets[i % m + 1])
                ColumnValues.Binary(offsets, data, valid())
            }
            else -> error("unexpected column ${col::class}")
        }
    }

    private class Probe {
        var peak = 0L
        private val rt = Runtime.getRuntime()

        fun used(): Long {
            System.gc()
            System.gc()
            return rt.totalMemory() - rt.freeMemory()
        }

        fun sample() {
            peak = maxOf(peak, used())
        }
    }

    /** [check] with the heap probed as it starts and ends. */
    private class ProbedCheck(private val check: RowCheck, private val probe: Probe) : RowCheck by check {
        override fun flags(timeMs: LongArray, values: List<RowValues>): IntArray {
            probe.sample()
            return check.flags(timeMs, values).also { probe.sample() }
        }
    }

    /** [checks] with the heap probed around each, one probed check per check. */
    private fun probedChecks(checks: RowChecks, probe: Probe): RowChecks {
        val probed = HashMap<RowCheck, RowCheck>()
        return RowChecks { t -> checks.of(t).map { c -> probed.getOrPut(c) { ProbedCheck(c, probe) } } }
    }

    private class Measured(val peakBytes: Long, val bytes: ByteArray, val millis: Long)

    /**
     * One build. With [probed] the heap is sampled at every 4th source open and every 16th sink write,
     * enough to catch the old builder holding the day and the new one holding its hour. Without it the
     * build runs untouched and only its time counts. [checks] applies to the streaming builder only, the
     * old one predates them.
     */
    private suspend fun measure(files: List<Pair<ArchiveRecord, ByteArray>>, epochDay: Long, streaming: Boolean, probed: Boolean, checks: RowChecks = RowChecks.NONE): Measured {
        val probe = Probe()
        val ran = if (!probed || checks === RowChecks.NONE) checks else probedChecks(checks, probe)
        var writes = 0
        var opens = 0
        val out = MemorySinkProbe { if (probed && writes++ % 16 == 0) probe.sample() }
        val sources = files.map { (record, bytes) -> DailyParquetSource(record) { if (probed && opens++ % 4 == 0) probe.sample(); ParquetFile.wrap(bytes, record.name) } }
        val thing = files.first().first.thing
        val baseline = if (probed) probe.used() else 0L
        val start = System.nanoTime()
        if (streaming) {
            DailyParquetBuilder.build(thing, epochDay, sources, out, 0, templates = CoreS3Files, checks = ran)
        } else {
            PreStreamingDailyParquetBuilder.build(thing, epochDay, sources, out, 0)
        }
        val millis = (System.nanoTime() - start) / 1_000_000
        if (probed) probe.sample()
        // The written bytes count in both peaks alike. Subtract them so the peak is the builder's own.
        return Measured(probe.peak - baseline - out.size, out.toByteArray(), millis)
    }

    /** A [MemorySink] that runs [onWrite] before it stores the bytes and knows its size. */
    private class MemorySinkProbe(private val onWrite: () -> Unit) : ParquetSink {
        private val inner = MemorySink()
        var size = 0L
            private set

        override fun write(bytes: ByteArray) {
            onWrite()
            inner.write(bytes)
            size += bytes.size
        }

        fun toByteArray() = inner.toByteArray()
    }

    private suspend fun report(label: String, rowsPerFile: Int): Pair<Measured, Measured> {
        val epochDay = 20_000L
        val files = day(epochDay, rowsPerFile)
        // Warm both up, so class loading and JIT do not land in the timing.
        repeat(2) {
            measure(files, epochDay, streaming = false, probed = false)
            measure(files, epochDay, streaming = true, probed = false)
        }
        val oldMs = measure(files, epochDay, streaming = false, probed = false).millis
        val newMs = measure(files, epochDay, streaming = true, probed = false).millis
        val old = measure(files, epochDay, streaming = false, probed = true)
        val new = measure(files, epochDay, streaming = true, probed = true)
        println(
            "DailyParquetMemoryTest $label, 96 files × $rowsPerFile rows: peak before ${old.peakBytes / 1024} KiB in $oldMs ms, " +
                "after ${new.peakBytes / 1024} KiB in $newMs ms, output ${new.bytes.size / 1024} KiB",
        )
        assertArrayEquals("$label writes the same bytes", old.bytes, new.bytes)
        return old to new
    }

    @Test
    fun aSourceThatFillsManyHoursIsOpenedTwiceNotOncePerHour() = runTest {
        // Once to time its rows, once for the hours it fills. Dropping a source after every hour
        // instead of after its last one writes the same bytes but opens it again for each hour.
        val epochDay = 20_000L
        val files = day(epochDay, rowsPerFile = 360, files = 4, fileSeconds = 6 * 3_600L)
        val opens = IntArray(files.size)
        val sources = files.mapIndexed { s, (record, bytes) -> DailyParquetSource(record) { opens[s]++; ParquetFile.wrap(bytes, record.name) } }
        val out = MemorySink()
        DailyParquetBuilder.build(files.first().first.thing, epochDay, sources, out, 0)
        assertEquals(24, ParquetFile.wrap(out.toByteArray()).metadata.rowGroups.size)
        assertEquals(List(files.size) { 2 }, opens.toList())
    }

    @Test
    fun aTenSecondDayHoldsAboutOneHourOfColumnsNotTheDay() = runTest(timeout = 5.minutes) {
        val (old, new) = report("10 s cadence", 90)
        // Measured 5.5x apart alone and 3.6x under a parallel build. Holding the day again gives about 1x.
        assertTrue("before ${old.peakBytes}, after ${new.peakBytes}", new.peakBytes * 2 < old.peakBytes)
    }

    @Test
    fun aOneSecondDayHoldsAboutOneHourOfColumnsNotTheDay() = runTest(timeout = 5.minutes) {
        val (old, new) = report("1 s cadence", 900)
        // Measured 2.9x to 4.6x apart, the hour of 1 s columns swings with GC. Holding the day again gives about 1x.
        assertTrue("before ${old.peakBytes}, after ${new.peakBytes}", new.peakBytes * 2 < old.peakBytes)
    }

    /**
     * The path production takes, the installed air check on every row. [RowCheckPass] keeps the check's
     * columns of the whole day packed until the check has run, before the first hour is written, and the
     * bound is the one of the cases without checks. The heap is probed as the check starts and ends too,
     * when the day is still held.
     */
    private suspend fun checkedDayStaysUnderTheBound(label: String, rowsPerFile: Int) {
        val epochDay = 20_000L
        val files = day(epochDay, rowsPerFile)
        val old = measure(files, epochDay, streaming = false, probed = true)
        val plain = measure(files, epochDay, streaming = true, probed = true)
        val checked = measure(files, epochDay, streaming = true, probed = true, checks = RowChecks.INSTALLED)
        println(
            "DailyParquetMemoryTest $label with row checks, 96 files × $rowsPerFile rows: peak before ${old.peakBytes / 1024} KiB, " +
                "after ${plain.peakBytes / 1024} KiB without checks and ${checked.peakBytes / 1024} KiB with them",
        )
        // The check really ran, on every row of the day.
        val out = ParquetFile.wrap(checked.bytes)
        assertEquals(RowChecks.INSTALLED.of(coreS3Template).single().id, out.metadata.keyValueMetadata[RowChecks.CHECKS_KEY])
        val flags = out.readColumn(RowChecks.FLAGS_COLUMN)
        assertEquals(96 * rowsPerFile, flags.size)
        assertTrue("every row was read by the check", (0 until flags.size).none { flags.isNull(it) })
        assertTrue("before ${old.peakBytes}, checked ${checked.peakBytes}", checked.peakBytes * 2 < old.peakBytes)
    }

    /** The most rows an hour takes with every column of the board, which is the most memory a day may ask for. */
    @Test
    fun theLargestDayThatIsStillBuiltStaysNearItsLimit() = runTest(timeout = 5.minutes) {
        val epochDay = 20_000L
        suspend fun peak(rowsPerFile: Int): Long? = try {
            measure(day(epochDay, rowsPerFile), epochDay, streaming = true, probed = true, checks = RowChecks.INSTALLED).peakBytes
        } catch (e: DayTooLargeException) {
            null
        }
        var largest = 900
        var bytes = checkNotNull(peak(largest))
        for (rows in listOf(1_800, 2_700, 3_600, 4_500, 5_200)) bytes = peak(rows)?.also { largest = rows } ?: break
        println("DailyParquetMemoryTest largest day, 96 files × $largest rows: peak ${bytes / 1024} KiB")
        assertTrue("$largest", largest > 900)
        assertTrue("$bytes", bytes < 3 * DayLimits.MAX_HOUR_BYTES)
    }

    /** A crafted day at the limits of the rows and of an hour, 23 hours of bare rows and one with many columns. */
    @Test
    fun aCraftedDayAtTheLimitsStaysNearThem() = runTest(timeout = 5.minutes) {
        val epochDay = 20_000L
        val time = ParquetWriter.Column(UtcColumns.EVENT_US, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS)
        fun file(hour: Int, rows: Int, columns: Int): Pair<ArchiveRecord, ByteArray> {
            val sink = MemorySink()
            val writer = ParquetWriter(sink, listOf(time) + List(columns) { ParquetWriter.Column("c$it", ParquetType.FLOAT) }, keyValueMetadata = coreS3Footer())
            val one = ColumnValues.Float32(FloatArray(rows), null)
            writer.begin()
            writer.rowGroup(listOf(ColumnValues.Int64(LongArray(rows) { (epochDay * 86_400L + hour * 3_600L + it % 3_600) * 1_000_000L }, null)) + List(columns) { one })
            writer.finish()
            val bytes = sink.toByteArray()
            return ArchiveRecord("thing-a", "memory/$hour.parquet", bytes.size.toLong(), hour.toLong(), "sha-$hour", 1, "fixture", indexedAtEpochMs = 1, rows = rows.toLong()) to bytes
        }
        suspend fun peak(wideRows: Int): Long = measure(List(23) { file(it, 21_000, 0) } + file(23, wideRows, 280), epochDay, streaming = true, probed = true).peakBytes
        val bytes = peak(11_000)
        println("DailyParquetMemoryTest crafted day at the limits: peak ${bytes / 1024} KiB")
        assertTrue("$bytes", bytes < 3 * DayLimits.MAX_HOUR_BYTES)
        assertThrows(DayTooLargeException::class.java) { runBlocking { peak(13_000) } }
    }

    @Test
    fun aTenSecondDayWithRowChecksStaysUnderTheSameBound() = runTest(timeout = 5.minutes) { checkedDayStaysUnderTheBound("10 s cadence", 90) }

    @Test
    fun aOneSecondDayWithRowChecksStaysUnderTheSameBound() = runTest(timeout = 5.minutes) { checkedDayStaysUnderTheBound("1 s cadence", 900) }

    /** The peak in bytes while the tiers of [files] are read with the installed checks, the file at [bad] failing on close. */
    private suspend fun tierReadPeak(files: List<Pair<ArchiveRecord, ByteArray>>, epochDay: Long, bad: Int?): Long {
        val probe = Probe()
        val checks = probedChecks(RowChecks.INSTALLED, probe)
        var opens = 0
        val sources = files.mapIndexed { f, (record, bytes) ->
            DailyParquetSource(record) {
                if (opens++ % 4 == 0) probe.sample()
                val reader = ByteArrayReader(bytes)
                if (f != bad) {
                    ParquetFile.open(reader, record.name)
                } else {
                    ParquetFile.open(
                        object : ByteReader by reader {
                            override fun close(): Unit = throw IllegalStateException("lost")
                        },
                        record.name,
                    )
                }
            }
        }
        val baseline = probe.used()
        val pass = DayPass.run(files.first().first.thing, epochDay, sources, null, 0, templates = CoreS3Files, checks = checks)
        probe.sample()
        val rowsPerFile = checkNotNull(files.first().first.rows).toInt()
        val good = files.size - if (bad == null) 0 else 1
        assertEquals(good * rowsPerFile, pass.buckets.filter { it.resolution == Resolution.DAY }.sumOf { it.rows })
        assertEquals(listOfNotNull(bad?.let { files[it].first }), pass.failedSources)
        assertEquals(if (bad == null) files.size else files.size + good, opens)
        return probe.peak - baseline
    }

    @Test
    fun aOneSecondDayWithAFailedFileIsReadAgainWithoutHoldingTheFirstRead() = runTest {
        val epochDay = 20_000L
        val files = day(epochDay, 900)
        val good = tierReadPeak(files, epochDay, bad = null)
        val failed = tierReadPeak(files, epochDay, bad = files.size / 2)
        println("DailyParquetMemoryTest 1 s cadence read for the tiers: peak ${good / 1024} KiB, with one failed file ${failed / 1024} KiB")
        // Measured at about 12.5 MB for both. A second read that keeps the first one reachable takes about 18.9 MB.
        assertTrue("all good $good", good < READ_LIMIT)
        assertTrue("one failed $failed", failed < READ_LIMIT)
    }

    private companion object {
        /** What reading a 1 s day of 96 files for its tiers may hold, with or without a failed file. */
        const val READ_LIMIT = 15L * 1024 * 1024
    }
}
