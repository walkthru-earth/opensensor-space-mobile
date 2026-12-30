package space.opensensor.data.history

import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.model.BoardTemplate
import kotlin.test.Test
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertSame
import kotlin.test.assertTrue

/**
 * #186 acceptance on current format board files. Each file carries the one `opensensor` footer entry
 * of stac-opensensor v0.2.0 (dictionary and template digests and the sample interval) and real column names,
 * and is read through [FileTemplates.BUNDLED], so the bundled CoreS3 and Waveshare templates decide
 * which rows are valid (`valid_when`), which are settling (`settle_s`) and how each column rolls up.
 * An independent loop over the same rows is the oracle for every 15 minute, hourly and daily bucket.
 */
class CurrentBoardFilesTest {
    init {
        AirFamily.install()
    }

    private val thing = "board-thing"
    private val day = 20_000L

    /** 10:40:00Z of [day], so the rows cross a 15 minute and an hour boundary. */
    private val startS = day * 86_400 + 10 * 3_600 + 40 * 60
    private val rows = 180

    // Row values, all functions of the row index.
    private fun status(i: Int) = if (i % 17 == 5) 2 else 4
    private fun pm25(i: Int) = i % 23 + 3
    private fun pm1(i: Int) = i % 11 + 1
    private fun pm10(i: Int) = i % 29 + 5
    private fun cf1(i: Int) = i % 19 + 4
    private fun gt03(i: Int) = 100 + 3 * i
    private fun ambient(i: Int) = 20f + (i % 10) * 0.5f
    private fun humidity(i: Int) = if (i % 31 == 7) Float.NaN else 40f + i % 7
    private fun battery(i: Int) = 100 - i / 10

    /** Power on 60 s before the first row, so rows less than 180 s after the boot are settling. */
    private fun monoUs(i: Int) = (60L + 10L * i) * 1_000_000L

    /** The footer clock of a file whose rows start [offsetS] after [startS], set 5 s before the first row. */
    private fun clock(offsetS: Long = 0): Pair<Long, Long> = (startS + offsetS - 5) * 1_000_000L to 55_000_000L

    /**
     * A current format telemetry file of [template], one row every 10 s from [startS] (shifted by
     * [offsetS]), every [stepRows] row, footer interval [intervalMs] and boot [boot]. [footer] is the
     * whole key-value metadata. With [locationUnset] the file also has `h3_cell_id`, `location_source`
     * and a native GEOMETRY `geometry`, null in every row, as a board with no location writes them.
     */
    private fun boardFile(
        template: BoardTemplate,
        intervalMs: Long = 10_000,
        boot: Long = 1,
        offsetS: Long = 0,
        stepRows: Int = 1,
        footer: Map<String, String> = opensensorFooter(template, intervalMs, thing = thing, clock = clock(offsetS)),
        locationUnset: Boolean = false,
    ): ByteArray {
        val idx = (0 until rows step stepRows).toList()
        val n = idx.size
        val sink = MemorySink()
        val w = ParquetWriter(
            sink,
            listOf(
                ParquetWriter.Column(UtcColumns.EVENT_US, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS),
                ParquetWriter.Column("boot_id", ParquetType.INT64),
                ParquetWriter.Column(ParquetIndexer.SEQ, ParquetType.INT32),
                ParquetWriter.Column("sensor_status", ParquetType.INT32),
                ParquetWriter.Column("pm1_ug_m3", ParquetType.FLOAT),
                ParquetWriter.Column(AirMetrics.PM25.column, ParquetType.FLOAT),
                ParquetWriter.Column("pm10_ug_m3", ParquetType.FLOAT),
                ParquetWriter.Column(AirMetrics.PM25_CORRECTED.column, ParquetType.FLOAT),
                ParquetWriter.Column("particles_gt03_per_01l", ParquetType.INT32),
                ParquetWriter.Column("ambient_temperature_c", ParquetType.FLOAT),
                ParquetWriter.Column("relative_humidity_percent", ParquetType.FLOAT),
                ParquetWriter.Column("battery_percent", ParquetType.FLOAT),
            ) + if (locationUnset) {
                listOf(
                    ParquetWriter.Column("h3_cell_id", ParquetType.INT64),
                    ParquetWriter.Column("location_source", ParquetType.INT32),
                    ParquetWriter.Column("geometry", ParquetType.BYTE_ARRAY, geometry = ParquetWriter.GeometryAnnotation()),
                )
            } else {
                emptyList()
            },
            ParquetCodec.UNCOMPRESSED,
            keyValueMetadata = footer,
        )
        w.begin()
        w.rowGroup(
            listOf(
                ColumnValues.Int64(LongArray(n) { (startS + offsetS + 10L * idx[it]) * 1_000_000L }, null),
                ColumnValues.Int64(LongArray(n) { boot }, null),
                ColumnValues.Int32(IntArray(n) { idx[it] }, null),
                ColumnValues.Int32(IntArray(n) { status(idx[it]) }, null),
                ColumnValues.Float32(FloatArray(n) { pm1(idx[it]).toFloat() }, null),
                ColumnValues.Float32(FloatArray(n) { pm25(idx[it]).toFloat() }, null),
                ColumnValues.Float32(FloatArray(n) { pm10(idx[it]).toFloat() }, null),
                ColumnValues.Float32(FloatArray(n) { cf1(idx[it]).toFloat() }, null),
                ColumnValues.Int32(IntArray(n) { gt03(idx[it]) }, null),
                ColumnValues.Float32(FloatArray(n) { ambient(idx[it]) }, null),
                ColumnValues.Float32(FloatArray(n) { humidity(idx[it]) }, null),
                ColumnValues.Float32(FloatArray(n) { battery(idx[it]).toFloat() }, null),
            ) + if (locationUnset) {
                val none = BooleanArray(n)
                listOf(
                    ColumnValues.Int64(LongArray(n), none),
                    ColumnValues.Int32(IntArray(n), none),
                    ColumnValues.Binary(IntArray(n + 1), ByteArray(0), none),
                )
            } else {
                emptyList()
            },
        )
        w.finish()
        return sink.toByteArray()
    }

    /** The catalog, which charts the battery charge, an auxiliary point column, so its rollup is checked against the rows. */
    private val metrics: List<MetricSpec> = MetricCatalog.shared.union.value

    private fun buckets(vararg files: ByteArray): List<Bucket> =
        Aggregator(thing, metrics = metrics, templates = FileTemplates.BUNDLED).apply { files.forEach { add(ParquetFile.wrap(it)) } }.buckets()

    /** What one metric should hold in one bucket, from the rows alone. */
    private class Want(val values: List<Float>, val settling: Int, val point: Boolean = false) {
        val agg: MetricAgg? get() = if (values.isEmpty()) {
            null
        } else {
            MetricAgg(values.size, if (point) values.last() else (values.sumOf { it.toDouble() } / values.size).toFloat(), values.min(), values.max(), settling)
        }
    }

    /** The oracle. PM and particle columns count when `sensor_status` is 4 and settle for 180 s, the rest count when finite. */
    private fun expected(metric: MetricSpec, picked: List<Int>, template: BoardTemplate): MetricAgg? {
        // A column the board does not have gives no value, whatever the file holds.
        if (metric.sourceColumns.any { template.datastream(it) == null }) return null
        val pmsValid = picked.filter { status(it) == 4 }
        val settling = pmsValid.count { monoUs(it) < 180_000_000L }
        fun pms(f: (Int) -> Int) = Want(pmsValid.map { f(it).toFloat() }, settling).agg
        return when (metric.id) {
            AirMetrics.PM25.id -> pms(::pm25)
            AirMetrics.PM1.id -> pms(::pm1)
            AirMetrics.PM10.id -> pms(::pm10)
            "pm25_cf1_ug_m3" -> pms(::cf1)
            AirMetrics.PARTICLES_GT03.id -> pms(::gt03)
            AirMetrics.PM25_CORRECTED.id -> {
                val ok = pmsValid.mapNotNull { i -> humidity(i).takeIf { it.isFinite() }?.let { rh -> AirMetrics.PM25_CORRECTED.valueOf(cf1(i).toDouble(), rh.toDouble()) }?.let { i to it.toFloat() } }
                Want(ok.map { it.second }, ok.count { monoUs(it.first) < 180_000_000L }).agg
            }
            AirMetrics.AMBIENT_TEMP.id -> Want(picked.map(::ambient), 0).agg
            AirMetrics.HUMIDITY.id -> Want(picked.map(::humidity).filter { it.isFinite() }, 0).agg
            "battery_percent" -> Want(picked.map { battery(it).toFloat() }, 0, point = true).agg
            else -> null
        }
    }

    private fun assertBucketsMatchTheRows(got: List<Bucket>, intervalMs: Long, stepRows: Int = 1, template: BoardTemplate = coreS3Template) {
        val all = (0 until rows step stepRows).toList()
        for (res in Resolution.entries) {
            val byStart = all.groupBy { res.bucketStart(startS + 10L * it) }
            val mine = got.filter { it.resolution == res }
            assertEquals("$res bucket starts", byStart.keys.toList(), mine.map { it.startEpochS })
            for (bucket in mine) {
                val picked = byStart.getValue(bucket.startEpochS)
                assertEquals("$res rows", picked.size, bucket.rows)
                assertEquals("$res interval", intervalMs, bucket.sampleIntervalMs)
                assertEquals("$res expected rows", res.seconds * 1000 / intervalMs, bucket.expectedRows)
                val ids = bucket.metrics.keys
                for (id in ids) assertTrue(expected(metrics.first { it.id == id }, picked, template) != null, "$res $id has values it should not")
                for (metric in metrics) assertEquals("$res ${metric.id} at ${bucket.startEpochS}", expected(metric, picked, template), bucket.agg(metric))
            }
        }
    }

    @Test
    fun aCoreS3FileGivesTheBucketsItsTemplateDefines() {
        val got = buckets(boardFile(coreS3Template))
        assertEquals(listOf(3, 2, 1), Resolution.entries.map { r -> got.count { it.resolution == r } })
        assertBucketsMatchTheRows(got, 10_000)
        // The fixture exercises the gate, the settle window and a point column.
        val day = got.single { it.resolution == Resolution.DAY }
        assertTrue(day.agg(AirMetrics.PM25)!!.n < rows && day.agg(AirMetrics.PM25)!!.settling > 0)
        assertEquals(battery(rows - 1).toFloat(), day.metrics.getValue("battery_percent").mean)
    }

    @Test
    fun aWaveshareFileGivesTheBucketsItsTemplateDefines() {
        assertBucketsMatchTheRows(buckets(boardFile(waveshareTemplate)), 10_000, template = waveshareTemplate)
    }

    @Test
    fun theSameRowsGiveTheSameBucketsOnBothBoards() {
        val shared = metrics.filter { m -> m.sourceColumns.all { coreS3Template.datastream(it) != null && waveshareTemplate.datastream(it) != null } }.map { it.id }.toSet()
        assertTrue(shared.containsAll(listOf(AirMetrics.PM25.id, "pm25_cf1_ug_m3", "battery_percent")), shared.toString())
        fun of(template: BoardTemplate) = buckets(boardFile(template)).map { b -> b.copy(metrics = b.metrics.filterKeys { it in shared }) }
        assertEquals(of(coreS3Template), of(waveshareTemplate))
    }

    @Test
    fun theFooterIntervalSetsTheExpectedRows() {
        // A logger at 30 s writes every third row. The footer, not the template's 10 s default, sets the expected rows.
        val got = buckets(boardFile(waveshareTemplate, intervalMs = 30_000, stepRows = 3))
        assertBucketsMatchTheRows(got, 30_000, stepRows = 3, template = waveshareTemplate)
        assertEquals(listOf(30L, 120L, 2880L), Resolution.entries.map { r -> got.first { it.resolution == r }.expectedRows })
    }

    @Test
    fun aBucketWithTwoIntervalsKeepsTheShortest() {
        // Two boots in one bucket, one at 10 s and one at 60 s. The bucket keeps 10 s whichever file comes first.
        val fast = boardFile(coreS3Template, intervalMs = 10_000, boot = 1)
        val slow = boardFile(coreS3Template, intervalMs = 60_000, boot = 2, offsetS = 5, stepRows = 6)
        for (order in listOf(listOf(fast, slow), listOf(slow, fast))) {
            val got = buckets(*order.toTypedArray())
            assertTrue(got.isNotEmpty())
            assertTrue(got.all { it.sampleIntervalMs == 10_000L }, got.map { it.sampleIntervalMs }.toString())
        }
    }

    private suspend fun dailyOf(vararg files: ByteArray): ByteArray {
        val sources = files.mapIndexed { k, bytes ->
            val index = ParquetIndexer.index(ParquetFile.wrap(bytes), templates = FileTemplates.BUNDLED)
            val record = ArchiveRecord(
                thing, "f$k.parquet", bytes.size.toLong(), 1, "sha-$k", 1, "fixture", indexedAtEpochMs = 1, rows = index.rows,
                bootId = index.bootId, utcRows = index.utcRows, firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs,
            )
            DailyParquetSource(record) { ParquetFile.wrap(bytes) }
        }
        val sink = MemorySink()
        assertNotNull(DailyParquetBuilder.build(thing, day, sources, sink, 0))
        return sink.toByteArray()
    }

    @Test
    fun aDailyFileOfTwoIntervalsWritesTheShortest() = runTest {
        val fast = boardFile(coreS3Template, intervalMs = 10_000, boot = 1)
        val slow = boardFile(coreS3Template, intervalMs = 60_000, boot = 2, offsetS = 5, stepRows = 6)
        suspend fun interval(daily: ByteArray) = footerOf(daily)?.sampleIntervalMs
        assertEquals(60_000L, interval(dailyOf(slow)))
        for (order in listOf(arrayOf(fast, slow), arrayOf(slow, fast))) {
            val daily = dailyOf(*order)
            assertEquals(10_000L, interval(daily))
            // Read back through its day key, the daily file gives the same interval as the tiers of its sources.
            assertEquals(10_000L, FileTemplates.BUNDLED.ofDay(ParquetFile.wrap(daily).metadata.keyValueMetadata).sampleIntervalMs)
        }
    }

    @Test
    fun aBoardWithNoLocationReadsIndexesAndCompacts() = runTest {
        // Firmware main 689bb61 with location unset writes h3_cell_id, location_source and geometry null in every row.
        val raw = boardFile(coreS3Template, locationUnset = true)
        val file = ParquetFile.wrap(raw)
        assertTrue(file.leaf("geometry").isGeospatial)
        for (name in listOf("h3_cell_id", "location_source", "geometry")) {
            val col = file.readColumn(file.leaf(name))
            assertEquals(name, rows, col.nullCount)
        }
        val index = ParquetIndexer.index(file, templates = FileTemplates.BUNDLED)
        assertEquals(rows.toLong(), index.rows)
        assertBucketsMatchTheRows(buckets(raw), 10_000)
        val daily = ParquetFile.wrap(dailyOf(raw))
        assertEquals(rows.toLong(), daily.numRows)
        val h3 = daily.readColumn(daily.leaf("h3_cell_id"))
        assertEquals(rows, h3.nullCount)
        assertNull(daily.metadata.leaf("geometry"))
        val pm = daily.readColumn(daily.leaf(AirMetrics.PM25.column))
        assertEquals(0, pm.nullCount)
        assertEquals((0 until rows).map { pm25(it).toFloat() }, (pm as ColumnValues.Float32).values.toList())
    }

    private fun footerOf(file: ByteArray): AppDay? = AppDay.of(ParquetFile.wrap(file).metadata.keyValueMetadata)

    @Test
    fun aDailyFileWritesTheAppDayKeyAndNoOpensensorKey() = runTest {
        val daily = dailyOf(boardFile(coreS3Template), boardFile(coreS3Template, boot = 2, offsetS = 5))
        val keys = ParquetFile.wrap(daily).metadata.keyValueMetadata
        assertEquals(AppDay(10_000, coreS3Template.dict, coreS3Template.key.desc), footerOf(daily))
        // A day value fails footer.json, so an indexer must never find the contract key on it.
        assertTrue(keys.keys.none { it.startsWith(OpenSensorFooter.KEY) }, keys.keys.toString())
        assertTrue(keys.keys.none(LegacyFooterKeys::isLegacy), keys.keys.toString())
        // Read back through its day key, the daily file resolves the same template as its sources.
        assertSame(coreS3Template, FileTemplates.BUNDLED.ofDay(keys).template)
    }

    @Test
    fun theThingThePurposeAndTheBootComeFromTheFooterJson() = runTest {
        val json = opensensorFooterJson(coreS3Template.dict, coreS3Template.key.desc, 10_000, thing = thing)
        val own = ParquetIndexer.index(ParquetFile.wrap(boardFile(coreS3Template, boot = 7, footer = mapOf(OpenSensorFooter.KEY to json))), templates = FileTemplates.BUNDLED)
        assertEquals("telemetry", own.purpose)
        assertEquals("the first half of the footer boot_id", "0000000000000007", own.bootId)
        // About half of all boots have the top bit set, so the column value is negative.
        val high = ParquetIndexer.index(ParquetFile.wrap(boardFile(coreS3Template, boot = Long.MIN_VALUE + 7)), templates = FileTemplates.BUNDLED)
        assertEquals("a negative boot_id", "8000000000000007", high.bootId)
        // The old unprefixed keys alone are not read.
        val old = LegacyFooterKeys.footer(thing = "other", purpose = "telemetry", boot = "0f3a", schema = "cores3-telemetry-v3")
        val legacy = ParquetIndexer.index(ParquetFile.wrap(boardFile(coreS3Template, footer = old)), templates = FileTemplates.BUNDLED)
        assertEquals(null, legacy.purpose)
        dailyOf(boardFile(coreS3Template, footer = old))
        // A source whose thing.id names another thing fails the day.
        val foreign = mapOf(OpenSensorFooter.KEY to opensensorFooterJson(coreS3Template.dict, null, 10_000, thing = "other"))
        assertFailsWith<IllegalArgumentException> { dailyOf(boardFile(coreS3Template, footer = foreign)) }
    }

    @Test
    fun aDailyFileOfTwoBoardsCarriesNoDigest() = runTest {
        val daily = dailyOf(boardFile(coreS3Template), boardFile(waveshareTemplate, boot = 2, offsetS = 5))
        assertEquals(AppDay(sampleIntervalMs = 10_000), footerOf(daily))
    }

    @Test
    fun aDailyFileOfSourcesWithoutAFooterWritesNone() = runTest {
        val daily = dailyOf(boardFile(coreS3Template, footer = emptyMap()))
        val keys = ParquetFile.wrap(daily).metadata.keyValueMetadata
        assertTrue(OpenSensorFooter.KEY !in keys && AppDay.KEY !in keys, keys.keys.toString())
    }

    @Test
    fun aFooterWithoutADictionaryHasNoFooter() {
        // footer.json requires dictionary.sha256, so a template digest alone binds no template.
        val json = opensensorFooterJson(waveshareTemplate.dict, waveshareTemplate.key.desc, 10_000, thing = thing)
            .replace(Regex(""""dictionary":\{[^}]*\},"""), "")
        val got = buckets(boardFile(waveshareTemplate, footer = mapOf(OpenSensorFooter.KEY to json)))
        assertTrue(got.isNotEmpty())
        assertTrue(got.all { it.metrics.isEmpty() && it.sampleIntervalMs == 0L }, got.toString())
    }

    @Test
    fun aFileWithAnUnknownTemplateDigestKeepsItsRowsWithoutMetrics() {
        // A desc neither bundled nor served, such as a newer firmware's, never falls back to its dict (#259).
        val got = buckets(boardFile(coreS3Template, footer = opensensorFooter(coreS3Template, desc = "ab".repeat(32), thing = thing)))
        assertTrue(got.isNotEmpty())
        assertTrue(got.all { it.metrics.isEmpty() }, got.toString())
    }

    @Test
    fun aFooterOfAnOlderLayoutBindsNoTemplateEvenAKnownOne() {
        // The template resolves, as one a board served before the update still does, and the columns are there.
        assertSame(coreS3Template, FileTemplates.BUNDLED.template(coreS3Template.dict, coreS3Template.key.desc))
        val old = boardFile(coreS3Template, footer = mapOf(OpenSensorFooter.KEY to olderFooter()))
        val got = buckets(old)
        assertTrue(got.isNotEmpty())
        assertTrue(got.all { it.metrics.isEmpty() }, got.toString())
        assertEquals(null, ParquetIndexer.index(ParquetFile.wrap(old), templates = FileTemplates.BUNDLED).validRows)
    }

    @Test
    fun anOlderLayoutKeepsItsPurpose() {
        val copy = "codec-comparison-duplicate-rows"
        val benchmark = ParquetIndexer.index(ParquetFile.wrap(boardFile(coreS3Template, footer = mapOf(OpenSensorFooter.KEY to olderFooter(purpose = copy)))), templates = FileTemplates.BUNDLED)
        assertEquals(copy, benchmark.purpose)
        assertFalse(benchmark.isTelemetry)
        assertEquals(null, benchmark.templateSha256)
    }

    private fun olderFooter(purpose: String = "telemetry") =
        opensensorFooterJson(coreS3Template.dict, coreS3Template.key.desc, 10_000, thing = thing, purpose = purpose, lean = false)

    @Test
    fun aFileWithOnlyTheOldFooterKeysHasNoFooter() {
        val old = LegacyFooterKeys.footer(dict = coreS3Template.dict, intervalMs = 10_000)
        val got = buckets(boardFile(coreS3Template, footer = old))
        assertTrue(got.isNotEmpty())
        assertTrue(got.all { it.metrics.isEmpty() && it.sampleIntervalMs == 0L }, got.toString())
    }
}
