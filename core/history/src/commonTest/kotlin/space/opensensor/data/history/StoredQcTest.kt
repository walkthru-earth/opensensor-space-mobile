package space.opensensor.data.history

import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.AirQc
import space.opensensor.model.RowCheck
import space.opensensor.model.RowValues
import kotlin.coroutines.cancellation.CancellationException
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * The stored row checks of #91. The daily builder writes each row's flags in the `qc_flags` column
 * beside the raw columns, which it never changes, and rolls them into the `~qc` and `~clean` tier
 * companions. The check id is part of the day signature, so a rule change rebuilds the derived tier.
 */
class StoredQcTest {
    init {
        AirFamily.install()
    }

    /** Flags with bit 4 every row whose atmospheric PM2.5 is above 100. */
    private object Above100 : RowCheck {
        override val id = "test-above-100-v1"
        override val key = ""
        override val columns = listOf(AirMetrics.PM25.column)
        override val judged = setOf(AirMetrics.PM25.column, AirMetrics.PM25_CORRECTED.column)
        override fun flags(timeMs: LongArray, values: List<RowValues>) = IntArray(timeMs.size) { if (values[0][it] > 100.0) 4 else 0 }
    }

    private val above100 = RowChecks { listOf(Above100) }

    private fun record(bytes: ByteArray, name: String = "humid.parquet", templates: FileTemplates = FileTemplates.BUNDLED): ArchiveRecord {
        val file = ParquetFile.wrap(bytes)
        val index = ParquetIndexer.index(file, templates = templates)
        return ArchiveRecord(
            file.metadata.footer?.thingId ?: "thing-a", name, bytes.size.toLong(), 123, "hash", 1, "device",
            indexedAtEpochMs = 1, rows = index.rows, bootId = index.bootId, utcRows = index.utcRows,
            firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs,
            firstMonoUs = index.firstMonoUs, lastMonoUs = index.lastMonoUs,
        )
    }

    private class Day(val pass: DayPassResult, val file: ParquetFile) {
        fun hour(id: String): MetricAgg? = pass.buckets.single { it.resolution == Resolution.HOUR }.metrics[id]
    }

    private suspend fun build(bytes: ByteArray, checks: RowChecks, templates: FileTemplates = FileTemplates.BUNDLED): Day {
        val record = record(bytes, templates = templates)
        val day = record.firstUtcNs!! / 86_400_000_000_000L
        val sink = MemorySink()
        val pass = DayPass.run(record.thing, day, listOf(DailyParquetSource(record) { ParquetFile.wrap(bytes) }), sink, nowEpochS = 0, templates = templates, checks = checks)
        assertNotNull(pass.daily)
        return Day(pass, ParquetFile.wrap(sink.toByteArray()))
    }

    @Test
    fun theDayFileStoresEachRowsFlagsBesideTheUnchangedValues() = runTest {
        val day = build(humidPm25Parquet(), above100)
        val flags = day.file.readColumn(RowChecks.FLAGS_COLUMN) as ColumnValues.Int32
        assertContentEquals(intArrayOf(0, 4, 0, 0, 0), flags.values)
        assertEquals(Above100.id, day.file.metadata.keyValueMetadata[RowChecks.CHECKS_KEY])
        // The raw columns stay as measured, the flagged 170 included.
        val source = ParquetFile.wrap(humidPm25Parquet())
        for (name in listOf(AirMetrics.PM25.column, "pm25_cf1_ug_m3", "relative_humidity_percent", "sensor_status")) {
            assertContentEquals(source.readColumn(name).doubleValues().toList(), day.file.readColumn(name).doubleValues().toList(), name)
        }
    }

    @Test
    fun theTiersKeepEveryRowAndAddTheFlaggedAndCleanCompanions() = runTest {
        val day = build(humidPm25Parquet(), above100)
        val raw = assertNotNull(day.hour(AirMetrics.PM25.id))
        assertEquals(4, raw.n)
        assertEquals(60f, raw.mean)
        val qc = assertNotNull(day.hour(RowChecks.FLAGS_ID))
        assertEquals(1, qc.n)
        assertEquals(4f, qc.mean)
        val clean = assertNotNull(day.hour(RowChecks.cleanId(AirMetrics.PM25.id)))
        assertEquals(3, clean.n)
        assertEquals((9f + 30f + 31f) / 3f, clean.mean, 1e-4f)
        // The corrected PM2.5 has two rows, the flagged one is left out of its clean mean.
        val corrected = assertNotNull(day.hour(RowChecks.cleanId(AirMetrics.PM25_CORRECTED.id)))
        assertEquals(1, corrected.n)
        assertEquals(day.hour(AirMetrics.PM25_CORRECTED.id)!!.min, corrected.mean, 1e-4f)
        // Humidity has no health scale, so it gets no companion.
        assertNotNull(day.hour(AirMetrics.HUMIDITY.id))
        assertNull(day.hour(RowChecks.cleanId(AirMetrics.HUMIDITY.id)))
    }

    /** A flag takes its row out of the corrected PM2.5 whatever the board names the column it is made from. */
    @Test
    fun aBoardWithOtherColumnNamesGetsTheSameCleanCompanions() = runTest {
        val source = Metrics.of(renamedTemplate).single { it.id == AirMetrics.PM25_CORRECTED.id }.column
        assertTrue(source != AirMetrics.PM25_CORRECTED.column)
        val check = object : RowCheck by Above100 { override val judged = setOf(AirMetrics.PM25.column, source) }
        val bundled = build(humidPm25Parquet(), above100)
        val served = build(humidPm25Parquet(renamed = true), RowChecks { listOf(check) }, renamedFiles)
        for (metric in listOf(AirMetrics.PM25, AirMetrics.PM25_CORRECTED)) {
            assertNotNull(bundled.hour(RowChecks.cleanId(metric.id)))
            for (id in listOf(metric.id, RowChecks.cleanId(metric.id))) assertEquals(bundled.hour(id), served.hour(id), id)
        }
    }

    @Test
    fun noCheckWritesNoColumnNoKeyAndNoCompanion() = runTest {
        val day = build(humidPm25Parquet(), RowChecks.NONE)
        assertTrue(day.file.leaves.none { it.name == RowChecks.FLAGS_COLUMN })
        assertNull(day.file.metadata.keyValueMetadata[RowChecks.CHECKS_KEY])
        assertTrue(day.pass.buckets.flatMap { it.metrics.keys }.none { it.startsWith("~") || it.contains("~clean") })
    }

    @Test
    fun aRowNoFlagIsRaisedOnHasNoCompanions() = runTest {
        val day = build(humidPm25Parquet(), RowChecks { listOf(object : RowCheck by Above100 { override val id = "test-none-v1"; override fun flags(timeMs: LongArray, values: List<RowValues>) = IntArray(timeMs.size) }) })
        assertContentEquals(IntArray(5), (day.file.readColumn(RowChecks.FLAGS_COLUMN) as ColumnValues.Int32).values)
        assertNull(day.hour(RowChecks.FLAGS_ID))
        assertNull(day.hour(RowChecks.cleanId(AirMetrics.PM25.id)))
    }

    @Test
    fun ofTwoChecksWithOneKeyOnlyTheOneThatRanIsNamed() = runTest {
        val broken = object : RowCheck by Above100 {
            override val id = "test-broken-v1"
            override val judged = setOf("relative_humidity_percent")
            override fun flags(timeMs: LongArray, values: List<RowValues>): IntArray = error("broken")
        }
        val alone = build(humidPm25Parquet(), above100)
        for (list in listOf(listOf(Above100, broken), listOf(broken, Above100))) {
            val day = build(humidPm25Parquet(), RowChecks { list })
            assertContentEquals(intArrayOf(0, 4, 0, 0, 0), (day.file.readColumn(RowChecks.FLAGS_COLUMN) as ColumnValues.Int32).values)
            assertEquals(alone.file.metadata.keyValueMetadata, day.file.metadata.keyValueMetadata)
            assertEquals(alone.pass.buckets, day.pass.buckets)
        }
    }

    @Test
    fun aCancellationInAFamilyIsNoFault() = runTest {
        val stopped = object : RowCheck by Above100 {
            override fun flags(timeMs: LongArray, values: List<RowValues>): IntArray = throw CancellationException("stop")
        }
        assertFailsWith<CancellationException> { build(humidPm25Parquet(), RowChecks { listOf(stopped) }) }
        val spec = AirMetrics.PM25_CORRECTED.copy(formula = { _, _ -> throw CancellationException("stop") })
        assertFailsWith<CancellationException> { spec.valueOf(1.0, 50.0) }
        val wrapped = AirMetrics.PM25_CORRECTED.copy(formula = { _, _ -> throw IllegalStateException("wrapped", CancellationException("stop")) })
        assertFailsWith<CancellationException> { wrapped.valueOf(1.0, 50.0) }
    }

    @Test
    fun theCheckIdIsPartOfTheDaySignature() {
        val record = record(humidPm25Parquet())
        val plain = DeriveSignature.sourceLine(record, FileTemplates.BUNDLED, RowChecks.NONE)
        val checked = DeriveSignature.sourceLine(record, FileTemplates.BUNDLED, above100)
        assertEquals("$plain:q${Above100.id}", checked)
        val next = object : RowCheck by Above100 { override val id = "test-above-100-v2" }
        assertTrue(checked != DeriveSignature.sourceLine(record, FileTemplates.BUNDLED, RowChecks { listOf(next) }))
    }

    @Test
    fun theInstalledAirCheckOnTheRealBoardArchiveMatchesItsOwnColumns() = runTest {
        val bytes = withCoreS3Dict(fixtureBytes("parquet/device/v3-board-2rg-180rows.parquet"))
        val day = build(bytes, RowChecks.INSTALLED)
        val check = RowChecks.INSTALLED.of(coreS3Template).single() as AirQc
        assertEquals(check.id, day.file.metadata.keyValueMetadata[RowChecks.CHECKS_KEY])
        val time = day.file.readColumn(UtcColumns.EVENT_US).longValues()
        val values = check.columns.map { c -> day.file.leaves.firstOrNull { it.name == c }?.let { day.file.readColumn(it).doubleValues().let { v -> DoubleArray(v.size) { i -> v[i] } } } ?: DoubleArray(time.size) { Double.NaN } }
        val stored = (day.file.readColumn(RowChecks.FLAGS_COLUMN) as ColumnValues.Int32).values
        assertContentEquals(check.flags(LongArray(time.size) { time[it] / 1_000 }, values.map(RowValues::of)), stored)
        // Every source row is in the day file with its PM2.5 as measured.
        val source = ParquetFile.wrap(bytes).readColumn(AirMetrics.PM25.column).doubleValues().sorted()
        assertEquals(source, day.file.readColumn(AirMetrics.PM25.column).doubleValues().sorted())
    }

    @Test
    fun checkedTiersJoinTheCompanionsByStart() {
        val values = listOf(TierBucket(0, 90, 90, 0, 20f, 5f, 170f), TierBucket(900, 90, 90, 0, 10f, 8f, 12f))
        val flags = listOf(TierBucket(0, 90, 9, 0, 5f, 5f, 5f))
        val clean = listOf(TierBucket(0, 90, 81, 0, 12f, 12f, 12f))
        val joined = CheckedTiers.join(values, flags, clean)
        assertEquals(CheckedBucket(values[0], 9, 5, 12f), joined[0])
        assertEquals(CheckedBucket(values[1]), joined[1])
        // Every row flagged, so no clean mean is left.
        val none = CheckedTiers.join(values.take(1), flags, listOf(TierBucket(0, 90, 0, 0, 0f, 0f, 0f)))
        assertEquals(CheckedBucket(values[0], 90, 5, null), none.single())
        assertEquals(values.map(::CheckedBucket), CheckedTiers.join(values, emptyList(), emptyList()))
        // Bit 4 as a note. It shows with no flagged row, and beside the rows another bit took.
        assertEquals(listOf(CheckedBucket(values[0], flags = 4), CheckedBucket(values[1])), CheckedTiers.join(values, flags, emptyList(), notes = 4))
        assertEquals(CheckedBucket(values[0], 9, 5, 12f), CheckedTiers.join(values, flags, clean, notes = 4)[0])
    }

    @Test
    fun withoutFlaggedJudgesTheRowsThatPassed() {
        val points = listOf(
            HistoryPoint(0, 900, 20f, 5f, 170f, 1f, flaggedRows = 9, flags = 4, cleanMean = 12f),
            HistoryPoint(900, 1800, 10f, 8f, 14f, 1f),
        )
        val series = HistorySeries(AirMetrics.PM25, HistoryRange.WEEK, 0, 1800, points, 180, 180, 15f, 170f, false, flaggedRows = 9, flags = 4, cleanMean = 11f)
        val simple = series.withoutFlagged()
        assertEquals(171L, simple.validRows)
        assertEquals(11f, simple.mean)
        assertEquals(14f, simple.max)
        assertEquals(0L, simple.flaggedRows)
        assertEquals(HistoryPoint(0, 900, 12f, null, null, 1f), simple.points[0])
        assertEquals(points[1], simple.points[1])
        // The series as measured is unchanged.
        assertEquals(20f, series.points[0].mean)
        val clean = series.copy(flaggedRows = 0, flags = 0, cleanMean = null)
        assertEquals(clean, clean.withoutFlagged())
    }
}
