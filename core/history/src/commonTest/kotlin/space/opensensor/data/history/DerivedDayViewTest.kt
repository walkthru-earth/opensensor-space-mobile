package space.opensensor.data.history

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.test.runTest
import kotlinx.datetime.TimeZone
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.FooterCache
import space.opensensor.data.history.parquet.MemoryRangeSource
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.data.history.parquet.RangeSource
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.EpaPm25Correction
import space.opensensor.family.air.QcFlags
import space.opensensor.model.RowCheck
import space.opensensor.model.RowValues
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * #63. The Day view reads a day's derived file when one is current and gives the same points as the
 * raw files, across midnight, in a zone whose day spans two UTC days, with a later sync of the same rows.
 */
class DerivedDayViewTest {
    init {
        AirFamily.install()
    }

    private val day = 20_000L

    /** The metric [id] as a Waveshare board shows it, with the row check of its own sensor. */
    private fun onWaveshare(id: String): MetricSpec = Metrics.pickerOrder(MetricCatalog.shared.union.value, waveshareTemplate).single { it.id == id }

    @Test
    fun conflictingDuplicatesUseTheBuilderChoiceForFullDaysAndFractionalWindows() = runTest {
        val thing = "duplicate-thing"
        val store = Store()
        val index = Index()
        fun put(name: String, hours: LongArray, counts: IntArray) {
            val sink = MemorySink()
            val columns = listOf(
                ParquetWriter.Column(UtcColumns.EVENT_US, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS),
                ParquetWriter.Column("boot_id", ParquetType.INT64),
                ParquetWriter.Column(ParquetIndexer.SEQ, ParquetType.INT32),
                ParquetWriter.Column(LightMetric.column, ParquetType.INT32),
                ParquetWriter.Column("light_status", ParquetType.INT32),
            )
            val writer = ParquetWriter(sink, columns, keyValueMetadata = mapOf(OpenSensorFooter.KEY to opensensorFooterJson(dict = null, desc = null, intervalMs = 10_000, thing = thing)))
            writer.begin()
            writer.rowGroup(
                listOf(
                    ColumnValues.Int64(LongArray(hours.size) { (day * 86_400 + hours[it] * 3_600) * 1_000_000 }, null),
                    ColumnValues.Int64(LongArray(hours.size) { 1 }, null),
                    ColumnValues.Int32(IntArray(hours.size) { it }, null),
                    ColumnValues.Int32(IntArray(counts.size) { counts[it] }, null),
                    ColumnValues.Int32(IntArray(counts.size) { 3 }, null),
                )
            )
            writer.finish()
            val bytes = sink.toByteArray()
            val summary = ParquetFile.wrap(bytes).use(ParquetIndexer::index)
            val record = ArchiveRecord(thing, name, bytes.size.toLong(), 1, "test", 1, "fake", indexedAtEpochMs = 1, rows = summary.rows, utcRows = summary.utcRows, firstUtcNs = summary.firstUtcNs, lastUtcNs = summary.lastUtcNs)
            store.files[record.key] = bytes
            index.rows.value = index.rows.value + record
        }
        // Timeline order preserves this insertion for equal first UTC. The builder uses a.parquet,
        // whose duplicate sequence 1 is earlier and has a different value.
        put("z.parquet", longArrayOf(1, 3), intArrayOf(90, 99))
        put("a.parquet", longArrayOf(1, 2), intArrayOf(10, 20))
        val sources = index.rows.value.map { record -> DailyParquetSource(record) { ParquetFile.wrap(store.files.getValue(record.key)) } }
        val legacy = LegacyAggregator(thing)
        for (source in sources) source.open().use { legacy.add(it) }
        assertEquals(94.5f, legacy.buckets().first { it.resolution == Resolution.DAY }.metrics.getValue(LightMetric.id).mean)
        val sink = MemorySink()
        val pass = DayPass.run(thing, day, sources, sink, nowEpochS = 0, templates = CoreS3Files)
        assertEquals(15f, pass.buckets.first { it.resolution == Resolution.DAY }.metrics.getValue(LightMetric.id).mean)
        val derived = DerivedDayFiles { _, _, _ -> MemoryRangeSource(sink.toByteArray(), "duplicates") }
        val tiers = MemoryTiers(store, index, templates = CoreS3Files)
        val rawReader = HistorySeriesReader(store, index, tiers, templates = CoreS3Files)
        val derivedReader = HistorySeriesReader(store, index, tiers, derived = derived, templates = CoreS3Files)
        val windows = listOf(
            HistoryWindow(day * 86_400, (day + 1) * 86_400, TimeZone.UTC),
            HistoryWindow(day * 86_400 + 9_000, day * 86_400 + 12_600, TimeZone.UTC),
        )
        for (window in windows) {
            val raw = rawReader.observe(thing, LightMetric, HistoryRange.DAY, window).first()
            val fromDerived = derivedReader.observe(thing, LightMetric, HistoryRange.DAY, window).first()
            assertEquals(raw, fromDerived)
        }
        assertEquals(15f, rawReader.observe(thing, LightMetric, HistoryRange.DAY, windows.first()).first().mean)
        assertTrue(rawReader.observe(thing, LightMetric, HistoryRange.DAY, windows.last()).first().points.isEmpty())
    }

    /**
     * The day chart keeps the rows of two boots with equal sequences, drops only a true repeat, and keeps
     * every row without a boot (firmware decision 0008), from the raw files and from the day file.
     */
    @Test
    fun bootsWithEqualSequencesStayApartOnTheDayChart() = runTest {
        // Each file is a boot, or null for rows without one, its first hour and its four counts.
        val top = Long.MIN_VALUE + 5
        val twoBoots = listOf(Triple(top, 1L, 10), Triple(0L, 6L, 30), Triple(top, 1L, 10))
        val noBoot = listOf(Triple(null, 1L, 10), Triple(null, 6L, 30))
        val bootZeroAndNone = listOf(Triple(0L, 1L, 10), Triple(null, 6L, 30))
        for ((case, files) in listOf("two boots" to twoBoots, "no boot" to noBoot, "boot 0 and none" to bootZeroAndNone)) {
            val thing = "boot-thing"
            val store = Store()
            val index = Index()
            for ((n, file) in files.withIndex()) {
                val (boot, hour, count) = file
                val bytes = bootFile(thing, boot, hour, count)
                val summary = ParquetFile.wrap(bytes).use(ParquetIndexer::index)
                val record = ArchiveRecord(thing, "$n.parquet", bytes.size.toLong(), n.toLong(), "test", 1, "fake", indexedAtEpochMs = 1, rows = summary.rows, utcRows = summary.utcRows, firstUtcNs = summary.firstUtcNs, lastUtcNs = summary.lastUtcNs)
                store.files[record.key] = bytes
                index.put(record)
            }
            val sources = index.rows.value.map { r -> DailyParquetSource(r) { ParquetFile.wrap(store.files.getValue(r.key)) } }
            val sink = MemorySink()
            DayPass.run(thing, day, sources, sink, nowEpochS = 0, templates = CoreS3Files)
            val dayFile = DerivedDayFiles { _, _, _ -> MemoryRangeSource(sink.toByteArray(), "boots") }
            val tiers = MemoryTiers(store, index, templates = CoreS3Files)
            val window = HistoryWindow(day * 86_400, (day + 1) * 86_400, TimeZone.UTC)

            val raw = HistorySeriesReader(store, index, tiers, templates = CoreS3Files).observe(thing, LightMetric, HistoryRange.DAY, window).first()
            assertEquals(8L, raw.validRows, "$case, raw files")
            assertEquals(20f, raw.mean, "$case, raw files")

            val reads = store.reads
            val derived = HistorySeriesReader(store, index, tiers, derived = dayFile, templates = CoreS3Files).observe(thing, LightMetric, HistoryRange.DAY, window).first()
            assertEquals(reads, store.reads, "$case, the day file was read, not the raw files")
            assertEquals(raw, derived, "$case, day file")
        }
    }

    /** Four rows of [boot] a minute apart from [hour] of [day], sequences 0 to 3, each [count]. */
    private fun bootFile(thing: String, boot: Long?, hour: Long, count: Int): ByteArray {
        val sink = MemorySink()
        val columns = listOf(
            ParquetWriter.Column(UtcColumns.EVENT_US, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS),
            ParquetWriter.Column(BOOT_ID_COLUMN, ParquetType.INT64),
            ParquetWriter.Column(ParquetIndexer.SEQ, ParquetType.INT32),
            ParquetWriter.Column(LightMetric.column, ParquetType.INT32),
            ParquetWriter.Column("light_status", ParquetType.INT32),
        )
        val writer = ParquetWriter(sink, columns, keyValueMetadata = mapOf(OpenSensorFooter.KEY to opensensorFooterJson(dict = null, desc = null, intervalMs = 10_000, thing = thing)))
        writer.begin()
        writer.rowGroup(
            listOf(
                ColumnValues.Int64(LongArray(4) { (day * 86_400 + hour * 3_600 + it * 60) * 1_000_000 }, null),
                ColumnValues.Int64(LongArray(4) { boot ?: 0 }, if (boot == null) BooleanArray(4) else null),
                ColumnValues.Int32(IntArray(4) { it }, null),
                ColumnValues.Int32(IntArray(4) { count }, null),
                ColumnValues.Int32(IntArray(4) { 3 }, null),
            ),
        )
        writer.finish()
        return sink.toByteArray()
    }

    private class Store : ArchiveStore {
        val files = HashMap<ArchiveKey, ByteArray>()
        var reads = 0
        override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
        override suspend fun discardPartial(key: ArchiveKey) = Unit
        override suspend fun exists(key: ArchiveKey): Boolean = key in files
        override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader {
            reads++
            return ByteArrayReader(files[key] ?: throw NoSuchElementException(key.name))
        }
        override suspend fun commit(key: ArchiveKey) = Unit
        override suspend fun listFinal(thing: String?): List<ArchiveKey> = files.keys.filter { thing == null || it.thing == thing }
    }

    private class Index : ArchiveIndex {
        val rows = MutableStateFlow<List<ArchiveRecord>>(emptyList())
        override fun observeAll(): Flow<List<ArchiveRecord>> = rows
        override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = rows.map { list -> list.filter { it.thing == thing } }
        override suspend fun get(key: ArchiveKey): ArchiveRecord? = rows.value.firstOrNull { it.key == key }
        override suspend fun put(record: ArchiveRecord) {
            rows.value = rows.value.filterNot { it.key == record.key } + record
        }
        override suspend fun remove(key: ArchiveKey) {
            rows.value = rows.value.filterNot { it.key == key }
        }
        override suspend fun unindexed(limit: Int): List<ArchiveRecord> = rows.value.filter { !it.isIndexed }.take(limit)
        override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> =
            rows.value.filter { it.thing == thing && it.onTimeline(fromNs, toNs) }.sortedWith(ArchiveRecord.TIMELINE_ORDER)
        override suspend fun indexedForThing(thing: String): List<ArchiveRecord> = rows.value.filter { it.thing == thing && it.isIndexed }
        override suspend fun things(): List<String> = rows.value.map { it.thing }.distinct()
    }

    /**
     * The 180 row board file with its UTC spread over 36 hours from 06:00 of [day], rows before
     * [nullBefore] without UTC. It gains the CoreS3 `opensensor` footer, or its day file would carry
     * no digest and give way to the raw files.
     */
    private fun respread(nullBefore: Int = 0): ByteArray {
        val raw = ParquetFile.wrap(fixtureBytes("parquet/device/v3-board-2rg-180rows.parquet"))
        val values = raw.leaves.map { leaf ->
            val col = raw.readColumn(leaf)
            if (leaf.name != UtcColumns.EVENT_US) {
                col
            } else {
                val step = 36 * 3_600L / col.size
                ColumnValues.Int64(LongArray(col.size) { i -> (day * 86_400L + 6 * 3_600L + i * step) * 1_000_000L }, BooleanArray(col.size) { it >= nullBefore })
            }
        }
        val sink = MemorySink()
        val writer = ParquetWriter(sink, raw.leaves.map { ParquetWriter.Column(it.name, it.type, timestampUtc = it.timestampUtcUnit, fieldId = it.fieldId) }, keyValueMetadata = raw.metadata.keyValueMetadata + coreS3Footer())
        writer.begin()
        writer.rowGroup(values)
        writer.finish()
        return sink.toByteArray()
    }

    @Test
    fun theDerivedDayGivesTheRawPointsWithoutOpeningARawFile() = runTest {
        val first = respread()
        val thing = ParquetFile.wrap(first).metadata.footer?.thingId ?: "derived-thing"
        val store = Store()
        val index = Index()
        for ((i, bytes) in listOf(first, respread(nullBefore = 70)).withIndex()) {
            val r = ArchiveRecord(thing, "thing=$thing/day/part-$i.parquet", bytes.size.toLong(), i.toLong(), "s$i", 1, "fake")
            store.files[r.key] = bytes
            index.put(r)
        }
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files).backfillAll()
        val tiers = MemoryTiers(store, index, templates = CoreS3Files)
        var opened = 0
        val derived = DerivedDayFiles { s, epochDay, sources ->
            val sink = MemorySink()
            val pass = DayPass.run(s, epochDay, sources.map { r -> DailyParquetSource(r) { ParquetFile.wrap(store.files.getValue(r.key), r.name) } }, sink, (epochDay + 2) * 86_400, tiers = false, templates = CoreS3Files)
            pass.daily?.let {
                opened++
                MemoryRangeSource(sink.toByteArray(), "derived/$epochDay")
            }
        }
        val raw = HistorySeriesReader(store, index, tiers, templates = CoreS3Files)
        val fromDerived = HistorySeriesReader(store, index, tiers, derived = derived, templates = CoreS3Files)
        // Ends inside the second UTC day, so the window takes rows from both days and both sides of midnight.
        val ends = listOf((day + 1) * 86_400 + 9 * 3_600, (day + 1) * 86_400 + 18 * 3_600)
        for (zone in listOf(TimeZone.UTC, TimeZone.of("Asia/Kolkata"))) {
            for (end in ends) {
                val window = HistoryWindow.endingAt(end, HistoryRange.DAY, zone)
                for (metric in listOf(AirMetrics.PM25, LightMetric)) {
                    val expected = raw.observe(thing, metric, HistoryRange.DAY, window).first()
                    store.reads = 0
                    val actual = fromDerived.observe(thing, metric, HistoryRange.DAY, window).first()
                    assertEquals(0, store.reads, "no raw file opened for $zone $end")
                    assertTrue(expected.points.isNotEmpty(), "the window holds rows for $zone $end")
                    assertEquals(expected.points, actual.points, "$metric $zone $end")
                    assertEquals(expected.validRows, actual.validRows)
                    assertEquals(expected.mean, actual.mean)
                    assertEquals(expected.max, actual.max)
                    assertEquals(expected.estimatedRows, actual.estimatedRows)
                }
            }
        }
        assertTrue(opened > 0)
    }

    @Test
    fun theDerivedDayCorrectsPm25RowByRowFromItsHumidityColumn() = runTest {
        // #92. The daily file keeps raw CF=1 and RH. Reading it must correct each row, exactly as the
        // raw files do, and a row without a valid RH must give no corrected value.
        val thing = "humid-thing"
        val humidDay = HUMID_HOUR_S / 86_400
        val bytes = humidPm25Parquet(thing)
        val store = Store()
        val index = Index()
        val r = ArchiveRecord(thing, "humid.parquet", bytes.size.toLong(), 1, "s", 1, "fake")
        store.files[r.key] = bytes
        index.put(r)
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = FileTemplates.BUNDLED).backfillAll()
        val tiers = MemoryTiers(store, index, templates = FileTemplates.BUNDLED)
        val sink = MemorySink()
        val pass = DayPass.run(thing, humidDay, index.rows.value.map { s -> DailyParquetSource(s) { ParquetFile.wrap(store.files.getValue(s.key)) } }, sink, (humidDay + 2) * 86_400, tiers = false, templates = FileTemplates.BUNDLED)
        assertNotNull(pass.daily)
        val derivedBytes = sink.toByteArray()
        val derived = DerivedDayFiles { _, epochDay, _ -> if (epochDay == humidDay) MemoryRangeSource(derivedBytes, "humid") else null }
        val window = HistoryWindow(humidDay * 86_400, (humidDay + 1) * 86_400, TimeZone.UTC)
        val rawReader = HistorySeriesReader(store, index, tiers, templates = FileTemplates.BUNDLED)
        val derivedReader = HistorySeriesReader(store, index, tiers, derived = derived, templates = FileTemplates.BUNDLED)
        val first = EpaPm25Correction.correct(10.0, 50.0)!!.toFloat()
        val second = EpaPm25Correction.correct(250.0, 80.0)!!.toFloat()
        store.reads = 0
        val corrected = derivedReader.observe(thing, AirMetrics.PM25_CORRECTED, HistoryRange.DAY, window).first()
        assertEquals(0, store.reads, "the corrected day comes from the daily file")
        assertEquals(2L, corrected.validRows)
        assertEquals(listOf(first, second), corrected.points.mapNotNull { it.mean })
        assertEquals((first + second) / 2, corrected.mean!!, 1e-3f)
        assertEquals(rawReader.observe(thing, AirMetrics.PM25_CORRECTED, HistoryRange.DAY, window).first(), corrected)
        // The raw view of the same daily file stays the stored atmospheric value.
        val raw = derivedReader.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window).first()
        assertEquals(listOf(9f, 170f, 30f, 31f), raw.points.mapNotNull { it.mean })
    }

    @Test
    fun aPastDayReadFromItsDayFileGivesSimpleTheMeanOfTheRowsThatPassed() = runTest {
        // #91. The day file stores each row's check flags. A Day view read from it carries them, so
        // Simple judges a past day on the rows that passed, as the tiers do.
        val above100 = object : RowCheck {
            override val id = "test-above-100-v1"
            override val key = ""
            override val columns = listOf(AirMetrics.PM25.column)
            override val judged = setOf(AirMetrics.PM25.column)
            override fun flags(timeMs: LongArray, values: List<RowValues>) = IntArray(timeMs.size) { if (values[0][it] > 100.0) 4 else 0 }
        }
        val thing = "humid-thing"
        val humidDay = HUMID_HOUR_S / 86_400
        val bytes = humidPm25Parquet(thing)
        val store = Store()
        val index = Index()
        val r = ArchiveRecord(thing, "humid.parquet", bytes.size.toLong(), 1, "s", 1, "fake")
        store.files[r.key] = bytes
        index.put(r)
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = FileTemplates.BUNDLED).backfillAll()
        val sink = MemorySink()
        val sources = index.rows.value.map { s -> DailyParquetSource(s) { ParquetFile.wrap(store.files.getValue(s.key)) } }
        assertNotNull(DayPass.run(thing, humidDay, sources, sink, (humidDay + 2) * 86_400, tiers = false, templates = FileTemplates.BUNDLED, checks = RowChecks { listOf(above100) }).daily)
        val derivedBytes = sink.toByteArray()
        val derived = DerivedDayFiles { _, epochDay, _ -> if (epochDay == humidDay) MemoryRangeSource(derivedBytes, "humid-checked") else null }
        val window = HistoryWindow(humidDay * 86_400, (humidDay + 1) * 86_400, TimeZone.UTC)
        val reader = HistorySeriesReader(store, index, MemoryTiers(store, index, templates = FileTemplates.BUNDLED), derived = derived, templates = FileTemplates.BUNDLED)
        store.reads = 0
        val series = reader.observe(thing, onWaveshare(AirMetrics.PM25.id), HistoryRange.DAY, window).first()
        assertEquals(0, store.reads, "the day comes from its day file")
        // Every row as measured, the flagged 170 included.
        assertEquals(listOf(9f, 170f, 30f, 31f), series.points.mapNotNull { it.mean })
        assertEquals(4L, series.validRows)
        assertEquals(1L, series.flaggedRows)
        assertEquals(4, series.flags)
        val simple = series.withoutFlagged()
        assertEquals(3L, simple.validRows)
        assertEquals((9f + 30f + 31f) / 3f, simple.mean!!, 1e-4f)
        assertEquals(31f, simple.max)
    }

    /** The union names the corrected PM2.5 by the column of the first board. The flags are of the column of this one. */
    @Test
    fun aPastDayOfABoardWithOtherColumnNamesReadsItsFlags() = runTest {
        val bytes = humidPm25Parquet(renamed = true)
        val templates = renamedFiles
        val store = Store()
        val index = Index()
        val r = ArchiveRecord("thing-a", "humid.parquet", bytes.size.toLong(), 1, "s", 1, "fake")
        store.files[r.key] = bytes
        index.put(r)
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = templates).backfillAll()
        val epochDay = HUMID_HOUR_S / 86_400
        val sink = MemorySink()
        val sources = index.rows.value.map { s -> DailyParquetSource(s) { ParquetFile.wrap(store.files.getValue(s.key)) } }
        // Flags the row with 80 percent humidity, the second of the two corrected ones.
        val check = object : RowCheck {
            override val id = "test-above-100-v1"
            override val key = ""
            override val columns = listOf(AirMetrics.PM25.column)
            override val judged = setOf(Metrics.of(renamedTemplate).single { it.id == AirMetrics.PM25_CORRECTED.id }.column)
            override fun flags(timeMs: LongArray, values: List<RowValues>) = IntArray(timeMs.size) { if (values[0][it] > 100.0) 4 else 0 }
        }
        assertNotNull(DayPass.run("thing-a", epochDay, sources, sink, (epochDay + 2) * 86_400, tiers = false, templates = templates, checks = RowChecks { listOf(check) }).daily)
        val dayBytes = sink.toByteArray()
        val reader = HistorySeriesReader(store, index, MemoryTiers(store, index, templates = templates), derived = DerivedDayFiles { _, _, _ -> MemoryRangeSource(dayBytes, "renamed") }, templates = templates)
        val metric = Metrics.pickerOrder(templates.metrics, renamedTemplate).single { it.id == AirMetrics.PM25_CORRECTED.id }
        store.reads = 0
        val series = reader.observe("thing-a", metric, HistoryRange.DAY, HistoryWindow(epochDay * 86_400, (epochDay + 1) * 86_400, TimeZone.UTC)).first()
        assertEquals(0, store.reads, "the day comes from its day file")
        assertEquals(2L to 1L, series.validRows to series.flaggedRows)
        assertEquals(1L, series.withoutFlagged().validRows)
    }

    @Test
    fun aPastDayFlagsOnlyTheSensorItsCheckRead() = runTest {
        val bytes = severalSensorsHour("pms5003t")
        val store = Store()
        val index = Index()
        val r = ArchiveRecord("thing-a", "hour.parquet", bytes.size.toLong(), 1, "s", 1, "fake")
        store.files[r.key] = bytes
        index.put(r)
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }).backfillAll()
        val hourDay = HUMID_HOUR_S / 86_400
        val sink = MemorySink()
        val sources = index.rows.value.map { s -> DailyParquetSource(s) { ParquetFile.wrap(store.files.getValue(s.key)) } }
        assertNotNull(DayPass.run("thing-a", hourDay, sources, sink, (hourDay + 2) * 86_400, tiers = false).daily)
        val dayBytes = sink.toByteArray()
        val derived = DerivedDayFiles { _, epochDay, _ -> if (epochDay == hourDay) MemoryRangeSource(dayBytes, "hour") else null }
        val reader = HistorySeriesReader(store, index, MemoryTiers(store, index), derived = derived)
        val window = HistoryWindow(hourDay * 86_400, (hourDay + 1) * 86_400, TimeZone.UTC)
        store.reads = 0
        val left = listOf("pm25_epa", "pm25_ug_m3", "sen6x_pm25_ug_m3", "sps30_pm25_ug_m3").associateWith { id ->
            reader.observe("thing-a", onWaveshare(id), HistoryRange.DAY, window).first().let { it.validRows to it.withoutFlagged().validRows }
        }
        assertEquals(mapOf("pm25_epa" to (5L to 3L), "pm25_ug_m3" to (5L to 3L), "sen6x_pm25_ug_m3" to (5L to 5L), "sps30_pm25_ug_m3" to (5L to 5L)), left)
        assertEquals(0, store.reads, "the day comes from its day file")
    }

    /** The note of a humid SEN63C row shows on its Day chart, with the row in every value, and never on another sensor. */
    @Test
    fun aPastDayNotesTheHumidRowsOfASensirionSensorAndKeepsThem() = runTest {
        val bytes = severalSensorsHour("sen63c", fanWarning = "sps30")
        val store = Store()
        val index = Index()
        val r = ArchiveRecord("thing-a", "hour.parquet", bytes.size.toLong(), 1, "s", 1, "fake")
        store.files[r.key] = bytes
        index.put(r)
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }).backfillAll()
        val hourDay = HUMID_HOUR_S / 86_400
        val sink = MemorySink()
        val sources = index.rows.value.map { s -> DailyParquetSource(s) { ParquetFile.wrap(store.files.getValue(s.key)) } }
        assertNotNull(DayPass.run("thing-a", hourDay, sources, sink, (hourDay + 2) * 86_400, tiers = false).daily)
        val dayBytes = sink.toByteArray()
        val derived = DerivedDayFiles { _, epochDay, _ -> if (epochDay == hourDay) MemoryRangeSource(dayBytes, "hour") else null }
        val reader = HistorySeriesReader(store, index, MemoryTiers(store, index), derived = derived)
        val window = HistoryWindow(hourDay * 86_400, (hourDay + 1) * 86_400, TimeZone.UTC)
        suspend fun read(id: String) = reader.observe("thing-a", onWaveshare(id), HistoryRange.DAY, window).first()
        val sen = read("sen6x_pm25_ug_m3")
        assertEquals(0L to QcFlags.HUMIDITY_ABOVE_RECOMMENDED, sen.flaggedRows to sen.flags)
        assertEquals(sen, sen.withoutFlagged(), "every row stays in the average of Simple too")
        val sps = read("sps30_pm25_ug_m3")
        assertEquals(1L to QcFlags.FAN_SPEED, sps.flaggedRows to sps.flags)
        assertEquals(4L, sps.withoutFlagged().validRows)
        val pms = read("pm25_ug_m3")
        assertEquals(0L to 0, pms.flaggedRows to pms.flags)
    }

    @Test
    fun aDayWithoutADerivedFileReadsTheRawFiles() = runTest {
        val bytes = respread()
        val thing = ParquetFile.wrap(bytes).metadata.footer?.thingId ?: "derived-thing"
        val store = Store()
        val index = Index()
        val r = ArchiveRecord(thing, "thing=$thing/day/part.parquet", bytes.size.toLong(), 1, "s", 1, "fake")
        store.files[r.key] = bytes
        index.put(r)
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files).backfillAll()
        val tiers = MemoryTiers(store, index, templates = CoreS3Files)
        val window = HistoryWindow.endingAt((day + 1) * 86_400 + 9 * 3_600, HistoryRange.DAY, TimeZone.UTC)
        val expected = HistorySeriesReader(store, index, tiers, templates = CoreS3Files).observe(thing, AirMetrics.PM25, HistoryRange.DAY, window).first()
        val broken = DerivedDayFiles { _, _, _ -> MemoryRangeSource(ByteArray(64), "broken") }
        val actual = HistorySeriesReader(store, index, tiers, derived = broken, templates = CoreS3Files).observe(thing, AirMetrics.PM25, HistoryRange.DAY, window).first()
        assertEquals(expected.points, actual.points)
        assertTrue(actual.points.isNotEmpty())

        // A close failure happens after rows were extracted. The raw fallback must still see all
        // their identities instead of dropping keys left behind by the failed cache read.
        var failedCloses = 0
        val failsAfterReading = DerivedDayFiles { s, epochDay, sources ->
            val sink = MemorySink()
            val pass = DayPass.run(s, epochDay, sources.map { source -> DailyParquetSource(source) { ParquetFile.wrap(store.files.getValue(source.key)) } }, sink, 0, tiers = false, templates = CoreS3Files)
            pass.daily?.let {
                object : RangeSource by MemoryRangeSource(sink.toByteArray(), "close-failure/$epochDay") {
                    override fun close() {
                        failedCloses++
                        error("cache close failed")
                    }
                }
            }
        }
        val recovered = HistorySeriesReader(store, index, tiers, derived = failsAfterReading, templates = CoreS3Files).observe(thing, AirMetrics.PM25, HistoryRange.DAY, window).first()
        assertTrue(failedCloses > 0)
        assertEquals(expected, recovered)
    }

    @Test
    fun aSecondReadOfADerivedDayReusesItsFooter() = runTest {
        val bytes = respread()
        val thing = ParquetFile.wrap(bytes).metadata.footer?.thingId ?: "derived-thing"
        val store = Store()
        val index = Index()
        val r = ArchiveRecord(thing, "thing=$thing/day/part.parquet", bytes.size.toLong(), 1, "s", 1, "fake")
        store.files[r.key] = bytes
        index.put(r)
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files).backfillAll()
        val tiers = MemoryTiers(store, index, templates = CoreS3Files)
        val days = HashMap<Long, ByteArray>()
        for (epochDay in listOf(day, day + 1)) {
            val sink = MemorySink()
            DayPass.run(thing, epochDay, index.rows.value.map { s -> DailyParquetSource(s) { ParquetFile.wrap(store.files.getValue(s.key)) } }, sink, 0, tiers = false, templates = CoreS3Files)
            days[epochDay] = sink.toByteArray()
        }
        // The same identity as the good file, but the footer in its tail is garbage. Only a reader
        // that already holds the parsed footer can read it.
        var corrupt = false
        val derived = DerivedDayFiles { _, epochDay, _ ->
            val good = days[epochDay] ?: return@DerivedDayFiles null
            val source = MemoryRangeSource(good, "derived/$epochDay", "v1")
            if (!corrupt) return@DerivedDayFiles source
            val footerLength = (good[good.size - 8].toInt() and 0xff) or ((good[good.size - 7].toInt() and 0xff) shl 8) or
                ((good[good.size - 6].toInt() and 0xff) shl 16) or ((good[good.size - 5].toInt() and 0xff) shl 24)
            val damaged = good.copyOf().also { it.fill(0x7f, it.size - 8 - footerLength, it.size - 8) }
            object : RangeSource by source {
                override suspend fun readTail(n: Int) = MemoryRangeSource(damaged, "derived/$epochDay", "v1").readTail(n)
            }
        }
        // Both sides of midnight, so the window reads two derived days.
        val window = HistoryWindow(day * 86_400 + 9 * 3_600, (day + 1) * 86_400 + 9 * 3_600, TimeZone.UTC)
        val footers = FooterCache(4)
        val reader = HistorySeriesReader(store, index, tiers, derived = derived, footers = footers, templates = CoreS3Files)
        store.reads = 0
        val expected = reader.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window).first()
        assertTrue(expected.points.isNotEmpty())
        assertEquals(2, footers.size)

        corrupt = true
        store.reads = 0
        val cold = HistorySeriesReader(store, index, tiers, derived = derived, templates = CoreS3Files).observe(thing, LightMetric, HistoryRange.DAY, window).first()
        assertTrue(store.reads > 0, "without the footer the damaged tail falls back to the raw file")
        store.reads = 0
        val warm = reader.observe(thing, LightMetric, HistoryRange.DAY, window).first()
        assertEquals(0, store.reads, "the cached footer serves the second read")
        assertEquals(cold, warm)
        assertEquals(2, footers.size)
    }
}
