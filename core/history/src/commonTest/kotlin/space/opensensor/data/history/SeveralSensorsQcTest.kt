package space.opensensor.data.history

import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirProperty
import space.opensensor.model.Datastream
import space.opensensor.model.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One hour of the bundled Waveshare board, whose three sensors measure the same quantities, with a
 * fault in one of them. The stored check reads one sensor, so its flags take rows from that sensor
 * only. A sensor without a check keeps its rows and carries no flag.
 */
class SeveralSensorsQcTest {
    init {
        AirFamily.install()
    }

    private val checked = "pms5003t"
    private val sensors = severalSensorsColumns.filter { it.property?.id == AirProperty.PM25 }.map { it.sensor!!.procedure }

    private val metrics = MetricCatalog.shared.union.value.filter { m -> severalSensorsColumns.any { it.name == m.column } }.let { Metrics.pickerOrder(it, waveshareTemplate) }

    private fun pass(faulty: String?, sink: MemorySink = MemorySink()): DayPassResult {
        val bytes = severalSensorsHour(faulty)
        val index = ParquetIndexer.index(ParquetFile.wrap(bytes))
        val record = ArchiveRecord(
            "thing-a", "hour.parquet", bytes.size.toLong(), 1, "s", 1, "fake",
            indexedAtEpochMs = 1, rows = index.rows, utcRows = index.utcRows, firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs,
        )
        return DayPass.run("thing-a", HUMID_HOUR_S / 86_400, listOf(DailyParquetSource(record) { ParquetFile.wrap(bytes) }), sink, nowEpochS = 0)
    }

    /** What History and Discover read of [metric], through the same join. */
    private fun joined(result: DayPassResult, metric: MetricSpec): CheckedBucket {
        val hour = result.buckets.single { it.resolution == Resolution.HOUR }.metrics
        fun tier(id: String) = listOfNotNull(hour[id]?.let { TierBucket(0, ROWS, it.n, 0, it.mean, it.min, it.max) })
        return CheckedTiers.join(tier(metric.id), tier(RowChecks.FLAGS_ID), tier(RowChecks.cleanId(metric.id))).single()
    }

    @Test
    fun aFaultOfTheCheckedSensorTakesRowsFromThatSensorOnly() {
        val result = pass(checked)
        assertTrue(metrics.any { it.id == AirFamily.PM25_CORRECTED_ID && it.cleanable })
        for (metric in metrics) {
            val seen = joined(result, metric)
            val own = metric.procedure == checked && metric.cleanable
            assertEquals(ROWS, seen.bucket.validRows, "${metric.id} keeps every row as measured")
            assertEquals(if (own) 2 else 0, seen.flaggedRows, metric.id)
            assertEquals(own, seen.flags != 0, metric.id)
        }
        // The three PM2.5 of the review, 3 rows left, 5 and 5.
        val pm25 = metrics.filter { it.property == AirProperty.PM25 && !it.derived }.map { joined(result, it) }
        assertEquals(listOf(3, 5, 5), pm25.map { it.bucket.validRows - it.flaggedRows })
    }

    @Test
    fun aFaultOfAnotherSensorFlagsNoSensorAtAll() {
        assertEquals(3, sensors.size)
        for (faulty in sensors - checked) {
            val result = pass(faulty)
            for (metric in metrics) {
                val seen = joined(result, metric)
                assertEquals(CheckedBucket(seen.bucket), seen, "${metric.id} with a fault in $faulty")
                assertEquals(ROWS, seen.bucket.validRows, metric.id)
            }
            assertTrue(result.buckets.flatMap { it.metrics.keys }.none { it == RowChecks.FLAGS_ID })
        }
    }

    @Test
    fun everyQuantityWithSeveralSourcesKeepsTheRowsOfTheOthers() {
        val result = pass(checked)
        val shared = metrics.filter { !it.derived && it.property != null }.groupBy { it.property }.filterValues { list -> list.map { it.procedure }.toSet().size > 1 }
        val ids = shared.keys
        assertTrue(listOf(AirProperty.PM25, AirProperty.PM10, AirProperty.RELATIVE_HUMIDITY, AirProperty.AIR_TEMPERATURE).all { it in ids }, "$ids")
        val names = result.buckets.flatMap { it.metrics.keys }.toSet()
        shared.values.flatten().filter { it.procedure != checked }.forEach { metric ->
            assertTrue(metric.id in names, metric.id)
            assertTrue(RowChecks.cleanId(metric.id) !in names, "${metric.id} has a clean companion of another sensor's check")
        }
    }

    @Test
    fun theDayFileNamesTheColumnsItsFlagsSpeakFor() {
        val sink = MemorySink()
        pass(checked, sink)
        val judged = ParquetFile.wrap(sink.toByteArray()).metadata.keyValueMetadata.getValue(RowChecks.JUDGED_KEY).split(',')
        assertTrue(judged.all { waveshareTemplate.datastream(it)?.sensor?.procedure == checked }, "$judged")
        assertTrue(judged.containsAll(severalSensorsColumns.filter { it.sensor?.procedure == checked }.map { it.name }))
    }

    @Test
    fun aDayFileThatNamesNoColumnsSpeaksForNone() {
        assertEquals(false, RowChecks.judges(emptyMap(), "a"))
        assertEquals(true, RowChecks.judges(mapOf(RowChecks.JUDGED_KEY to "a,b"), "b"))
    }
}

private const val ROWS = 5

/** The measured columns of the bundled Waveshare board, each of one of its sensors. */
internal val severalSensorsColumns: List<Datastream> = waveshareTemplate.datastreams.filter { it.role == Role.PHYSICAL_MEASUREMENT && !it.isDerived && it.sensor != null }

/** Five valid rows 10 s apart. The [faulty] sensor has a mass spike in row 1 and 95 percent RH in row 3. */
internal fun severalSensorsHour(faulty: String?): ByteArray {
    fun value(ds: Datastream, row: Int): Double {
        val fault = ds.sensor?.procedure == faulty
        return when {
            ds.property?.id == AirProperty.RELATIVE_HUMIDITY -> if (fault && row == 3) 95.0 else 50.0
            ds.unit == "ug/m3" -> if (fault && row == 1) 150.0 else 12.0
            else -> 20.0
        }
    }
    val status = severalSensorsColumns.mapNotNull { it.validWhen?.column }.filter { it.endsWith("_status") }.distinct()
    val out = MemorySink()
    val w = ParquetWriter(
        out,
        listOf(ParquetWriter.Column(UtcColumns.EVENT_NS, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.NANOS)) +
            status.map { ParquetWriter.Column(it, ParquetType.INT32) } +
            severalSensorsColumns.map { ParquetWriter.Column(it.name, if (it.isInteger) ParquetType.INT32 else ParquetType.FLOAT) },
        ParquetCodec.UNCOMPRESSED,
        keyValueMetadata = opensensorFooter(waveshareTemplate),
    )
    w.begin()
    w.rowGroup(
        listOf<ColumnValues>(ColumnValues.Int64(LongArray(ROWS) { (HUMID_HOUR_S + it * 10L) * 1_000_000_000L }, null)) +
            status.map { ColumnValues.Int32(IntArray(ROWS) { 4 }, null) } +
            severalSensorsColumns.map { ds ->
                if (ds.isInteger) {
                    ColumnValues.Int32(IntArray(ROWS) { value(ds, it).toInt() }, null)
                } else {
                    ColumnValues.Float32(FloatArray(ROWS) { value(ds, it).toFloat() }, null)
                }
            },
    )
    w.finish()
    return out.toByteArray()
}
