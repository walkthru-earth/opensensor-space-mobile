package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetFormatException
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.family.air.AirFamily
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

internal fun dailyFixture(open: (ByteArray) -> ParquetFile = { ParquetFile.wrap(it) }): DailyParquetSource {
    val bytes = fixtureBytes("parquet/device/v1-none-90rows-dated.parquet")
    val file = ParquetFile.wrap(bytes)
    val index = ParquetIndexer.index(file, templates = CoreS3Files)
    val record = ArchiveRecord(
        file.metadata.footer?.thingId ?: "thing-a", "raw.parquet", 1, 123, "hash", 1, "device",
        indexedAtEpochMs = 1, rows = index.rows, bootId = index.bootId, utcRows = index.utcRows,
        firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs, firstMonoUs = index.firstMonoUs, lastMonoUs = index.lastMonoUs,
    )
    return DailyParquetSource(record) { open(bytes) }
}

/** The UTC day of [source]'s last row, and a now one day and a bit after it. */
private fun dayOf(source: DailyParquetSource): Long = ThingDays.dayOf(source.record.lastUtcNs!!)
private fun later(source: DailyParquetSource): Long = source.record.lastUtcNs!! / 1_000_000_000L + 100_000L

private class DailyBuffer : ParquetSink {
    private val parts = mutableListOf<ByteArray>()
    override fun write(bytes: ByteArray) { parts += bytes.copyOf() }
    fun bytes(): ByteArray {
        val bytes = ByteArray(parts.sumOf { it.size })
        var offset = 0
        for (part in parts) { part.copyInto(bytes, offset); offset += part.size }
        return bytes
    }
}

/** Counts the source readers a build holds open at once. */
private class OpenSources {
    var open = 0
    var maxOpen = 0
    var opened = 0
    var closed = 0

    fun reader(bytes: ByteArray): ByteReader = object : ByteReader {
        private val inner = ByteArrayReader(bytes)
        private var isOpen = true

        init {
            opened++
            open++
            maxOpen = maxOf(maxOpen, open)
        }

        override val size: Long get() = inner.size
        override fun read(offset: Long, length: Int): ByteArray {
            check(isOpen) { "reader is closed" }
            return inner.read(offset, length)
        }
        override fun close() {
            if (!isOpen) return
            isOpen = false
            open--
            closed++
        }
    }
}

class DailyParquetBuilderTest {
    @Test
    fun aCancelledSinkCancelsThePass() = runTest {
        val source = dailyFixture()
        val sink = object : ParquetSink {
            override fun write(bytes: ByteArray): Unit = throw CancellationException("cancelled")
        }
        assertFailsWith<CancellationException> {
            DayPass.run(source.record.thing, dayOf(source), listOf(source), sink, 0, templates = CoreS3Files)
        }
    }

    @Test
    fun aFailedDailySinkKeepsTiersWithoutTimingAgain() = runTest {
        val fixture = dailyFixture()
        val day = dayOf(fixture)
        val expected = DayPass.run(fixture.record.thing, day, listOf(fixture), null, 0, templates = CoreS3Files).buckets
        for (failOnFlush in listOf(false, true)) {
            val counter = OpenSources()
            val source = dailyFixture { ParquetFile.open(counter.reader(it), "raw.parquet") }
            val failure = IllegalStateException("cache unavailable")
            val sink = object : ParquetSink {
                override fun write(bytes: ByteArray) { if (!failOnFlush) throw failure }
                override fun flush(): Unit = throw failure
            }
            val pass = DayPass.run(source.record.thing, day, listOf(source), sink, 0, templates = CoreS3Files)
            assertEquals(expected, pass.buckets)
            assertNull(pass.daily)
            assertEquals(failure, pass.dailyError)
            // One open times the rows for both outputs. The file's columns open the source once more,
            // only once the sink took the header (#98). A sink failure never redoes the tiers.
            assertEquals(if (failOnFlush) 2 else 1, counter.opened)
            assertEquals(counter.opened, counter.closed)
        }
    }

    @Test
    fun aDayOfManySourcesHoldsOneSourceOpenAtATimeAndClosesEach() = runTest {
        val counter = OpenSources()
        val source = dailyFixture { ParquetFile.open(counter.reader(it), "raw.parquet") }
        val sources = (0 until 12).map { n -> source.copy(record = source.record.copy(name = "raw-$n.parquet")) }
        val result = assertNotNull(
            DailyParquetBuilder.build(source.record.thing, dayOf(source), sources, DailyBuffer(), later(source))
        )
        assertEquals(12, result.sources.size, "every source stays in the manifest")
        // The copies are duplicates, so only the first gives rows and is opened again for its columns.
        assertEquals(13, counter.opened)
        assertEquals(13, counter.closed)
        assertEquals(0, counter.open)
        assertEquals(1, counter.maxOpen, "a day never holds two source files at once")
    }

    @Test
    fun aSourceThatFailsToOpenLeavesEarlierSourcesClosed() = runTest {
        val counter = OpenSources()
        var calls = 0
        val source = dailyFixture { bytes ->
            if (++calls == 3) throw ParquetFormatException("unreadable")
            ParquetFile.open(counter.reader(bytes), "raw.parquet")
        }
        val sources = (0 until 5).map { n -> source.copy(record = source.record.copy(name = "raw-$n.parquet")) }
        assertFailsWith<ParquetFormatException> {
            DailyParquetBuilder.build(source.record.thing, dayOf(source), sources, DailyBuffer(), later(source))
        }
        assertEquals(2, counter.opened)
        assertEquals(0, counter.open, "the sources read before the failure are closed")
    }

    @Test
    fun aSourceThatFailsToReopenForTheFileFailsTheFileButKeepsTheTiers() = runTest {
        val fixture = dailyFixture()
        val day = dayOf(fixture)
        val expected = DayPass.run(fixture.record.thing, day, listOf(fixture), null, 0, templates = CoreS3Files).buckets
        var calls = 0
        val source = dailyFixture { bytes ->
            if (++calls == 2) throw ParquetFormatException("gone")
            ParquetFile.wrap(bytes)
        }
        val pass = DayPass.run(source.record.thing, day, listOf(source), DailyBuffer(), 0, templates = CoreS3Files)
        assertEquals(expected, pass.buckets)
        assertNull(pass.daily)
        assertEquals(listOf(source.record), pass.failedSources, "the caller must not cache these tiers as current")
        assertEquals("gone", pass.dailyError?.message)

        calls = 0
        assertFailsWith<ParquetFormatException> {
            DailyParquetBuilder.build(source.record.thing, day, listOf(source), DailyBuffer(), 0)
        }
    }

    /** [bytes] in a file whose close fails after every row was read. */
    private fun failingClose(bytes: ByteArray): ParquetFile = ParquetFile.open(
        object : ByteReader by ByteArrayReader(bytes) {
            override fun close(): Unit = throw ParquetFormatException("lost")
        },
        "raw.parquet",
    )

    /** A file of the hard day whose rows raise check flags, and the same rows again in a later file. */
    private fun flaggedAndItsCopy(open: (ByteArray) -> ParquetFile): Pair<DailyParquetSource, DailyParquetSource> {
        AirFamily.install()
        val (record, bytes) = hardDay().first()
        return DailyParquetSource(record.copy(name = "hard/a.parquet")) { open(bytes) } to DailyParquetSource(record.copy(name = "hard/b.parquet")) { ParquetFile.wrap(bytes) }
    }

    private suspend fun hardTiers(sources: List<DailyParquetSource>, sink: ParquetSink? = null) = DayPass.run("thing-a", HARD_DAY, sources, sink, 0, templates = CoreS3Files)

    @Test
    fun aSourceThatFailsOnCloseLeavesNoRowAndNoDuplicateKeyBehind() = runTest {
        val (bad, copy) = flaggedAndItsCopy(::failingClose)
        val expected = hardTiers(listOf(copy)).buckets
        assertTrue(expected.any { b -> RowChecks.flagsId("") in b.metrics }, "the rows raise flags")
        for (sources in listOf(listOf(bad, copy), listOf(copy, bad))) {
            for (sink in listOf(DailyBuffer(), null)) {
                val pass = hardTiers(sources, sink)
                assertEquals(expected, pass.buckets)
                assertEquals(listOf(bad.record), pass.failedSources)
                assertNull(pass.daily)
                assertEquals(if (sink == null) null else "lost", pass.dailyError?.message)
            }
        }
        // Alone it leaves nothing, and a second failing file is found too.
        assertEquals(emptyList(), hardTiers(listOf(bad)).buckets)
        val bad2 = bad.copy(record = bad.record.copy(name = "hard/a2.parquet"))
        val two = hardTiers(listOf(bad, bad2, copy), DailyBuffer())
        assertEquals(expected, two.buckets)
        assertEquals(listOf(bad.record, bad2.record), two.failedSources)
        assertFailsWith<ParquetFormatException> { DailyParquetBuilder.build("thing-a", HARD_DAY, listOf(bad, copy), DailyBuffer(), 0, templates = CoreS3Files) }
    }

    @Test
    fun aSourceThatFailsPartWayThroughItsRowsLeavesNoRowAndNoDuplicateKeyBehind() = runTest {
        val (bad, copy) = flaggedAndItsCopy { ParquetFile.wrap(it) }
        val expected = hardTiers(listOf(copy)).buckets
        // The row loop breaks once, after 400 rows of the first file went into the tiers.
        var rows = 0
        val seen = RowKeys { boot, sequence -> if (++rows == 401) error("broken row") else RowKey.hash(boot, sequence) }
        val tiers = { Aggregator("thing-a", templates = CoreS3Files) }
        val pass = DailyParquetBuilder.pass("thing-a", HARD_DAY, listOf(bad, copy), DailyBuffer(), 0, tiers, strict = false, CoreS3Files, RowChecks.INSTALLED, seen)
        assertTrue(rows > 401, "the later file was read")
        assertEquals(expected, pass.buckets)
        assertEquals(listOf(bad.record), pass.failedSources)
        assertNull(pass.daily)
        assertEquals("broken row", pass.dailyError?.message)
    }

    /**
     * Three files with the same rows. The first fails on close, the second reads well once and then opens
     * with [secondRead], the last is good. The day must be that of the good file after [opens] opens.
     */
    private suspend fun checkFailureInTheSecondRead(opens: Int, secondRead: (ByteArray) -> ParquetFile) {
        AirFamily.install()
        val (record, bytes) = hardDay().first()
        var opened = 0
        fun source(name: String, open: () -> ParquetFile) = DailyParquetSource(record.copy(name = name)) {
            // An Error passes the catch of a failed source, so a day that is read forever ends here.
            if (++opened > 20) throw AssertionError("the day is read without end")
            open()
        }
        var reads = 0
        val first = source("hard/a.parquet") { failingClose(bytes) }
        val second = source("hard/b.parquet") { if (++reads == 1) ParquetFile.wrap(bytes) else secondRead(bytes) }
        val good = source("hard/c.parquet") { ParquetFile.wrap(bytes) }
        val expected = hardTiers(listOf(good)).buckets
        assertTrue(expected.any { b -> RowChecks.flagsId("") in b.metrics }, "the rows raise flags")
        opened = 0
        val pass = hardTiers(listOf(first, second, good), DailyBuffer())
        assertEquals(expected, pass.buckets, "the tiers and check flags of the good file")
        assertEquals(listOf(first.record, second.record), pass.failedSources)
        assertNull(pass.daily)
        assertEquals("lost", pass.dailyError?.message, "the first failure is reported")
        assertEquals(opens, opened)
    }

    @Test
    fun aSourceThatFirstFailsOnCloseInTheSecondReadMakesAThirdRead() = runTest { checkFailureInTheSecondRead(opens = 3 + 2 + 1, ::failingClose) }

    @Test
    fun aSourceThatNoLongerOpensInTheSecondReadIsListedAndNeedsNoThirdRead() = runTest {
        checkFailureInTheSecondRead(opens = 3 + 2) { throw ParquetFormatException("gone") }
    }

    @Test
    fun aSourceThatChangedBetweenThePassesFailsTheFile() = runTest {
        val fixture = dailyFixture()
        val other = fixtureBytes("parquet/device/v3-board-2rg-105rows.parquet")
        var calls = 0
        val source = DailyParquetSource(fixture.record) { if (++calls == 1) fixture.open() else ParquetFile.wrap(other) }
        val pass = DayPass.run(source.record.thing, dayOf(fixture), listOf(source), DailyBuffer(), 0, templates = CoreS3Files)
        assertNull(pass.daily)
        assertEquals(listOf(source.record), pass.failedSources)
        assertTrue(pass.dailyError?.message.orEmpty().contains("changed"), pass.dailyError.toString())
    }

    @Test
    fun aSourceIsDecodedForTheFileOnlyWhenItsHourIsWritten() = runTest {
        // The first pass only times rows. The columns are read once the file is started (#98).
        val events = ArrayList<String>()
        val bytes = fixtureBytes("parquet/device/v3-board-2rg-180rows.parquet")
        val file = ParquetFile.wrap(bytes)
        val index = ParquetIndexer.index(file, templates = CoreS3Files)
        val thing = file.metadata.footer?.thingId ?: "thing-a"
        suspend fun record(name: String) = ArchiveRecord(
            thing, name, bytes.size.toLong(), 1, "sha-$name", 1, "fixture", indexedAtEpochMs = 1, rows = index.rows,
            bootId = index.bootId, utcRows = index.utcRows, firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs,
        )
        val sources = listOf(DailyParquetSource(record("a.parquet")) { events += "open"; ParquetFile.wrap(bytes) })
        val sink = object : ParquetSink {
            override fun write(bytes: ByteArray) { events += "write" }
        }
        val day = ThingDays.dayOf(index.firstUtcNs!!)
        assertNotNull(DailyParquetBuilder.build(thing, day, sources, sink, 0))
        // Timing open, then the header, then the column decode, then the row groups.
        assertEquals("open", events.first())
        val second = events.indexOf("open").let { first -> events.withIndex().first { it.index > first && it.value == "open" }.index }
        assertTrue(events.subList(1, second).contains("write"), "columns decode after the file started, $events")
    }

    /** The rows of [bytes] moved by [shiftUs], so a file can be put across midnight. */
    private fun shifted(bytes: ByteArray, shiftUs: Long): ByteArray {
        val raw = ParquetFile.wrap(bytes)
        val columns = raw.leaves.map { ParquetWriter.Column(it.name, it.type, timestampUtc = it.timestampUtcUnit, fieldId = it.fieldId) }
        val values = raw.leaves.map { leaf ->
            val col = raw.readColumn(leaf)
            if (leaf.name == UtcColumns.EVENT_US) (col as ColumnValues.Int64).let { c -> ColumnValues.Int64(LongArray(c.size) { c.values[it] + shiftUs }, c.valid) } else col
        }
        return writeParquet(columns, values, raw.metadata.keyValueMetadata)
    }

    @Test
    fun rowsRepartitionAcrossMidnightWithMicrosecondPrecisionAndNoDuplicates() = runTest {
        val fixture = dailyFixture()
        val middle = (fixture.record.firstUtcNs!! + fixture.record.lastUtcNs!!) / 2_000
        val midnight = ThingDays.dayOf(fixture.record.firstUtcNs!!) * ThingDays.DAY_NS / 1_000
        val bytes = shifted(fixtureBytes("parquet/device/v1-none-90rows-dated.parquet"), midnight - middle)
        val index = ParquetIndexer.index(ParquetFile.wrap(bytes), templates = CoreS3Files)
        val source = DailyParquetSource(fixture.record.copy(firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs)) { ParquetFile.wrap(bytes) }
        val expected: List<Long> = ParquetFile.wrap(bytes).readColumn(UtcColumns.EVENT_US).longValues().sorted()
        val actual = mutableListOf<Long>()
        for (day in dayOf(source) - 1..dayOf(source)) {
            val sink = DailyBuffer()
            val copies = listOf(source, source.copy(record = source.record.copy(name = "duplicate.parquet")))
            val result = assertNotNull(DailyParquetBuilder.build(source.record.thing, day, copies, sink, later(source)))
            val file = ParquetFile.wrap(sink.bytes())
            assertEquals(result.rows.toLong(), file.numRows)
            assertEquals(ParquetLogicalType.TimeUnit.MICROS, file.leaf(UtcColumns.EVENT_US).timestampUtcUnit)
            val times = file.readColumn(UtcColumns.EVENT_US).longValues()
            assertTrue(times.isNotEmpty())
            assertTrue(times.all { ThingDays.dayOf(it * 1_000L) == day })
            assertEquals(times.sorted(), times.toList())
            actual += times.toList()
            assertTrue(result.complete)
            assertEquals(result.rows, result.sources.sumOf { it.rowsUsed })
        }
        assertEquals(expected, actual)
    }

    /** On the day a board gets the firmware of decision 0008 its files store one name in two types. */
    @Test
    fun aDayWithAnOldAndANewFileBuildsWithTheWiderTypes() = runTest {
        val path = "parquet/device/v3-board-2rg-180rows.parquet"
        val old = oldFixtureBytes(path)
        val lean = shifted(fixtureBytes(path), 3_600_000_000L)
        suspend fun source(name: String, bytes: ByteArray): DailyParquetSource {
            val file = ParquetFile.wrap(bytes)
            val index = ParquetIndexer.index(file, templates = CoreS3Files)
            val record = ArchiveRecord("thing-a", name, 1, 1, name, 1, "d", indexedAtEpochMs = 1, rows = index.rows, utcRows = index.utcRows, firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs)
            return DailyParquetSource(record.copy(thing = file.metadata.footer?.thingId ?: fixtureThing(path))) { ParquetFile.wrap(bytes) }
        }
        val sources = listOf(source("new.parquet", lean), source("old.parquet", old))
        val sink = DailyBuffer()
        val result = assertNotNull(DailyParquetBuilder.build(sources[0].record.thing, dayOf(sources[1]), sources, sink, 0))
        assertEquals(360, result.rows, "no row of the old file is taken for a repeat")
        val day = ParquetFile.wrap(sink.bytes())
        assertEquals(ParquetType.INT64, day.leaf("sequence").type)
        assertEquals(ParquetType.DOUBLE, day.leaf("battery_percent").type)
        assertEquals(ParquetType.FLOAT, day.leaf("pm25_ug_m3").type)
        assertEquals(180, day.readColumn("pm25_ug_m3").nullCount, "the old name is another column")
        assertEquals(180, day.readColumn("pm25_atmospheric_ug_m3").nullCount)
    }

    @Test
    fun aNumberTypeThatHoldsBothIsPickedAndTextNeverMixes() {
        assertEquals(ParquetType.INT32, DailyParquetBuilder.wider(ParquetType.INT32, ParquetType.INT32))
        assertEquals(ParquetType.INT64, DailyParquetBuilder.wider(ParquetType.INT32, ParquetType.INT64))
        assertEquals(ParquetType.DOUBLE, DailyParquetBuilder.wider(ParquetType.FLOAT, ParquetType.INT32))
        assertNull(DailyParquetBuilder.wider(ParquetType.INT64, ParquetType.FLOAT))
        assertNull(DailyParquetBuilder.wider(ParquetType.BYTE_ARRAY, ParquetType.INT32))
    }
}
