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
import space.opensensor.family.air.AirProperty
import space.opensensor.family.air.QcFlags
import space.opensensor.model.Datastream
import space.opensensor.model.Role
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * One hour of the bundled Waveshare board, whose three sensors measure the same quantities, with a
 * fault in one of them. Each sensor has the check of its model, whose flags take rows from that sensor
 * only and never show on another.
 */
class SeveralSensorsQcTest {
    init {
        AirFamily.install()
    }

    private val checked = "pms5003t"
    private val sensors = severalSensorsColumns.filter { it.property?.id == AirProperty.PM25 }.map { it.sensor!!.procedure }

    private val metrics = MetricCatalog.shared.union.value.filter { m -> severalSensorsColumns.any { it.name == m.column } }.let { Metrics.pickerOrder(it, waveshareTemplate) }

    private suspend fun pass(faulty: String?, sink: MemorySink = MemorySink()): DayPassResult = pass(severalSensorsHour(faulty), sink)

    private suspend fun pass(bytes: ByteArray, sink: MemorySink = MemorySink()): DayPassResult {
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
        return CheckedTiers.join(tier(metric.id), metric.check?.takeIf { metric.cleanable }?.let { tier(RowChecks.flagsId(it.key)) }.orEmpty(), tier(RowChecks.cleanId(metric.id)), metric.check?.notes ?: 0).single()
    }

    @Test
    fun aFaultOfTheCheckedSensorTakesRowsFromThatSensorOnly() = runTest {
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

    /** The jump and the 95 percent of the hour, on a sensor with no jump rule and a humidity note. */
    @Test
    fun aHumidRowOfASensirionSensorIsNotedAndKept() = runTest {
        assertEquals(listOf("pms5003t", "sen63c", "sps30"), sensors)
        for (faulty in sensors - checked) {
            val result = pass(faulty)
            for (metric in metrics) {
                val seen = joined(result, metric)
                // The SPS30 has no humidity of its own, so nothing is noted on it.
                val noted = faulty == "sen63c" && metric.procedure == faulty && metric.cleanable
                assertEquals(CheckedBucket(seen.bucket, flags = if (noted) QcFlags.HUMIDITY_ABOVE_RECOMMENDED else 0), seen, "${metric.id} with a fault in $faulty")
                assertEquals(ROWS, seen.bucket.validRows, metric.id)
            }
            assertTrue(result.buckets.flatMap { it.metrics.keys }.none { it.endsWith("~clean") }, "every row stays in every average")
        }
    }

    @Test
    fun aSuspectRowOfEachSensorLeavesOnlyItsOwnAverages() = runTest {
        for (faulty in sensors) {
            val result = pass(severalSensorsHour(null, inverted = faulty))
            for (metric in metrics.filter { it.cleanable }) {
                val seen = joined(result, metric)
                assertEquals(if (metric.procedure == faulty) 1 else 0, seen.flaggedRows, "${metric.id} with a fault in $faulty")
                // The Plantower rules also see the row as a jump its counts do not show.
                val found = QcFlags.PM25_ABOVE_PM10 or if (faulty == checked) QcFlags.SPIKE else 0
                assertEquals(if (metric.procedure == faulty) found else 0, seen.flags, metric.id)
            }
        }
    }

    @Test
    fun aFanSpeedWarningTakesTheRowOutOfItsOwnSensorOnly() = runTest {
        for (faulty in sensors - checked) {
            val result = pass(severalSensorsHour(null, fanWarning = faulty))
            for (metric in metrics.filter { it.cleanable }) {
                val own = metric.procedure == faulty
                val seen = joined(result, metric)
                assertEquals(if (own) 1 else 0, seen.flaggedRows, "${metric.id} with a warning of $faulty")
                assertEquals(if (own) QcFlags.FAN_SPEED else 0, seen.flags, metric.id)
            }
        }
    }

    /** An SPS30 with firmware before 2.2 writes a null status, and the day file keeps it null beside the flags. */
    @Test
    fun withoutAStatusRegisterNoFanRuleRunsAndTheDayFileShowsIt() = runTest {
        val sink = MemorySink()
        val result = pass(severalSensorsHour(null, fanWarning = "sps30", spsRegister = false), sink)
        for (metric in metrics) assertEquals(0, joined(result, metric).flags, metric.id)
        val file = ParquetFile.wrap(sink.toByteArray())
        assertTrue(file.readColumn("sps30_flags").longValues().let { v -> (0 until ROWS).none { v[it] != 0L } })
        assertEquals("air-qc-sps30-v1", file.metadata.keyValueMetadata[RowChecks.checksKey("sps30")])
    }

    @Test
    fun theDayFileHoldsTheFlagsOfEachSensorApart() = runTest {
        val sink = MemorySink()
        pass(severalSensorsHour("sen63c", inverted = "sps30"), sink)
        val file = ParquetFile.wrap(sink.toByteArray())
        fun flags(key: String) = (file.readColumn(RowChecks.flagsColumn(key)) as ColumnValues.Int32).values.toList()
        assertEquals(listOf(0, 0, 0, 0, 0), flags(""))
        assertEquals(listOf(0, 0, 0, QcFlags.HUMIDITY_ABOVE_RECOMMENDED, 0), flags("sen63c"))
        assertEquals(listOf(0, 0, QcFlags.PM25_ABOVE_PM10, 0, 0), flags("sps30"))
        assertEquals(listOf("qc_flags", "qc_flags_sen63c", "qc_flags_sps30"), file.leaves.map { it.name }.filter { it.startsWith("qc_") })
        for (key in listOf("sen63c", "sps30")) {
            val judged = file.metadata.keyValueMetadata.getValue(RowChecks.judgedKey(key)).split(',')
            assertTrue(judged.all { waveshareTemplate.datastream(it)?.sensor?.procedure == key }, "$judged")
        }
    }

    /**
     * A day of Plantower rows is built once for the rules version 2. Its signature line and the names in
     * its file and tiers are those the version 2 build before the Sensirion rules wrote.
     */
    @Test
    fun aDayOfAPlantowerSensorAloneIsNotRebuiltForTheSensirionRules() {
        val line = DeriveSignature.checkSuffix(ArchiveRecord("t", "f", 1, 1, "s", 1, "d", dictionarySha256 = coreS3Template.dict), CoreS3Files)
        assertEquals(":qair-qc-v2", line)
        assertEquals(listOf("qc_flags", "qc_checks", "qc_columns", "~qc"), listOf(RowChecks.flagsColumn(""), RowChecks.checksKey(""), RowChecks.judgedKey(""), RowChecks.flagsId("")))
        val several = DeriveSignature.checkSuffix(ArchiveRecord("t", "f", 1, 1, "s", 1, "d", dictionarySha256 = waveshareTemplate.dict), FileTemplates.BUNDLED)
        assertEquals(":qair-qc-v2+air-qc-sen63c-v1+air-qc-sps30-v1", several)
    }

    /** A model without rules has no quality line, whatever its values, and nothing reads as a pass. */
    @Test
    fun aModelWithoutRulesHasNoCheckAndKeepsItsRows() {
        val other = waveshareTemplate.copy(datastreams = waveshareTemplate.datastreams.map { ds -> if (ds.sensor?.procedure == "sen63c") ds.copy(sensor = ds.sensor?.copy(procedure = "other")) else ds })
        val metric = Metrics.of(other).single { it.id == "sen6x_pm25_ug_m3" }
        assertEquals(null, metric.check)
        assertEquals(false, metric.cleanable)
        assertTrue(metric.banded, "it still shows on its scale")
    }

    @Test
    fun everyQuantityWithSeveralSourcesKeepsTheRowsOfTheOthers() = runTest {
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
    fun theDayFileNamesTheColumnsItsFlagsSpeakFor() = runTest {
        val sink = MemorySink()
        pass(checked, sink)
        val judged = ParquetFile.wrap(sink.toByteArray()).metadata.keyValueMetadata.getValue(RowChecks.JUDGED_KEY).split(',')
        assertTrue(judged.all { waveshareTemplate.datastream(it)?.sensor?.procedure == checked }, "$judged")
        assertTrue(judged.containsAll(severalSensorsColumns.filter { it.sensor?.procedure == checked }.map { it.name }))
    }

    @Test
    fun aDayFileThatNamesNoColumnsSpeaksForNone() {
        assertEquals(false, RowChecks.judges(emptyMap(), "", "a"))
        assertEquals(true, RowChecks.judges(mapOf(RowChecks.JUDGED_KEY to "a,b"), "", "b"))
        assertEquals(false, RowChecks.judges(mapOf(RowChecks.JUDGED_KEY to "a,b"), "sps30", "b"))
    }
}

private const val ROWS = 5

/** The measured columns of the bundled Waveshare board, each of one of its sensors. */
internal val severalSensorsColumns: List<Datastream> = waveshareTemplate.datastreams.filter { it.role == Role.PHYSICAL_MEASUREMENT && !it.isDerived && it.sensor != null }

/**
 * Five valid rows 10 s apart. The [faulty] sensor has a mass spike in row 1 and 95 percent RH in row 3,
 * the [inverted] one a PM2.5 above its PM10 in row 2, and the [fanWarning] one its fan speed warning in
 * row 4. Without [spsRegister] the SPS30 has no status register.
 */
internal fun severalSensorsHour(faulty: String?, inverted: String? = null, fanWarning: String? = null, spsRegister: Boolean = true): ByteArray {
    fun value(ds: Datastream, row: Int): Double {
        val fault = ds.sensor?.procedure == faulty
        return when {
            ds.property?.id == AirProperty.RELATIVE_HUMIDITY -> if (fault && row == 3) 95.0 else 50.0
            ds.sensor?.procedure == inverted && row == 2 && ds.property?.id == AirProperty.PM25 -> 40.0
            ds.unit == "ug/m3" -> if (fault && row == 1) 150.0 else 12.0
            else -> 20.0
        }
    }
    val status = severalSensorsColumns.mapNotNull { it.validWhen?.column }.filter { it.endsWith("_status") }.distinct()
    val registers = waveshareTemplate.datastreams.filter { ds -> ds.bitfields.any { it.name == "fan-speed-warning" } }
    val out = MemorySink()
    val w = ParquetWriter(
        out,
        listOf(ParquetWriter.Column(UtcColumns.EVENT_NS, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.NANOS)) +
            status.map { ParquetWriter.Column(it, ParquetType.INT32) } +
            registers.map { ParquetWriter.Column(it.name, ParquetType.INT64) } +
            severalSensorsColumns.map { ParquetWriter.Column(it.name, if (it.isInteger) ParquetType.INT32 else ParquetType.FLOAT) },
        ParquetCodec.UNCOMPRESSED,
        keyValueMetadata = opensensorFooter(waveshareTemplate),
    )
    w.begin()
    w.rowGroup(
        listOf<ColumnValues>(ColumnValues.Int64(LongArray(ROWS) { (HUMID_HOUR_S + it * 10L) * 1_000_000_000L }, null)) +
            status.map { ColumnValues.Int32(IntArray(ROWS) { 4 }, null) } +
            registers.map { ds ->
                val present = spsRegister || ds.sensor?.procedure != "sps30"
                ColumnValues.Int64(LongArray(ROWS) { if (present && it == 4 && ds.sensor?.procedure == fanWarning) 1L shl 21 else 0L }, if (present) null else BooleanArray(ROWS))
            } +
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
