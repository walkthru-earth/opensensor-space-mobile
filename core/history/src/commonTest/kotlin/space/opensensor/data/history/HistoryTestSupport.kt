package space.opensensor.data.history

import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import kotlin.math.abs

// Shared by the history tests that read real device files, on the JVM (`jvmTest`) and on the iOS
// simulator (`iosSimulatorArm64Test`). The fixtures are the ones :core:parquet publishes, never a copy.
// The asserts keep JUnit's argument order (message first) so the tests read as they did on the JVM.
// Tests that import `kotlin.test` asserts by name keep those, an explicit import wins over this file.

/** Bytes of a fixture under `core/parquet/src/test/resources`, as stored. */
expect fun rawFixtureBytes(path: String): ByteArray

/**
 * Bytes of a fixture under `core/parquet/src/test/resources`, for example `parquet/expected.json`. A
 * device `.parquet` fixture is older than firmware decision 0008, so [leanLayout] writes its rows in the
 * documented layout first. It is not real output of the new firmware. [oldFixtureBytes] keeps the old columns.
 */
fun fixtureBytes(path: String): ByteArray = rawFixtureBytes(path).let { if (path.endsWith(".parquet")) leanLayout(it) else it }

/** The `.parquet` fixture at [path] with the columns the board wrote before decision 0008 and a footer without `clock`. */
fun oldFixtureBytes(path: String): ByteArray = migrateLegacyFooter(rawFixtureBytes(path))

/** The thing of the board that wrote the fixture at [path]. */
fun fixtureThing(path: String): String = ParquetFile.wrap(rawFixtureBytes(path)).metadata.keyValueMetadata[LegacyFooterKeys.THING_ID].orEmpty()

/** A fresh empty directory on the platform's file system, for a test that writes the derived tree. */
expect fun newTestDir(prefix: String): String

/** Removes [path] and everything under it. */
expect fun deleteTestDir(path: String)

/** The platform [space.opensensor.storage.AtomicFiles] the app wires, with its temps in [tempDir]. */
expect fun platformAtomicFiles(tempDir: String): space.opensensor.storage.AtomicFiles

/** The platform [space.opensensor.storage.StorageTree] the derived quota lists and deletes with. */
expect fun platformStorageTree(): space.opensensor.storage.StorageTree

/** Saves a derived sample under `build/parquet-samples` for `tools/validate_parquet_samples.py`. The JVM only. */
expect fun saveDerivedSample(name: String, bytes: ByteArray)

/** A [ParquetSink] that collects everything in memory. */
class MemorySink : ParquetSink {
    private val chunks = ArrayList<ByteArray>()

    override fun write(bytes: ByteArray) {
        chunks += bytes.copyOf()
    }

    fun toByteArray(): ByteArray {
        val out = ByteArray(chunks.sumOf { it.size })
        var at = 0
        for (c in chunks) { c.copyInto(out, at); at += c.size }
        return out
    }
}

fun assertEquals(expected: Any?, actual: Any?) = kotlin.test.assertEquals(expected, actual)

fun assertEquals(message: String, expected: Any?, actual: Any?) = kotlin.test.assertEquals(expected, actual, message)

fun assertEquals(expected: Double, actual: Double, delta: Double) {
    kotlin.test.assertTrue(abs(expected - actual) <= delta, "expected $expected, actual $actual (delta $delta)")
}

fun assertEquals(expected: Float, actual: Float, delta: Float) {
    kotlin.test.assertTrue(abs(expected - actual) <= delta, "expected $expected, actual $actual (delta $delta)")
}

fun assertTrue(condition: Boolean) = kotlin.test.assertTrue(condition)

fun assertTrue(message: String, condition: Boolean) = kotlin.test.assertTrue(condition, message)

fun assertFalse(condition: Boolean) = kotlin.test.assertFalse(condition)

fun assertNotNull(actual: Any?) {
    kotlin.test.assertNotNull(actual)
}

fun assertNull(actual: Any?) = kotlin.test.assertNull(actual)

fun assertNull(message: String, actual: Any?) = kotlin.test.assertNull(actual, message)

/** 2026-09-17T10:00Z, the hour [humidPm25Parquet] falls in. */
const val HUMID_HOUR_S = 1_789_639_200L

/**
 * #92. Five rows 10 s apart from [HUMID_HOUR_S], with CF=1 PM2.5 10, 250, 40, 41, 60, atmospheric
 * PM2.5 9, 170, 30, 31, 50 and RH 50, 80, null, 120, 50. The last row has a stale sensor. So the
 * corrected PM2.5 has two rows (10 at 50 percent, 250 at 80 percent) and the raw PM2.5 has four. It is a
 * Waveshare file, the one board with a Plantower sensor and a humidity column. [renamed] writes it as
 * [renamedTemplate] names its columns.
 */
fun humidPm25Parquet(thing: String = "thing-a", renamed: Boolean = false): ByteArray {
    val out = MemorySink()
    val w = ParquetWriter(
        out,
        listOf(
            ParquetWriter.Column("event_time_utc_us", ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS),
            ParquetWriter.Column("sensor_status", ParquetType.INT32),
            ParquetWriter.Column("pm25_ug_m3", ParquetType.FLOAT),
            ParquetWriter.Column(if (renamed) RENAMED.getValue("pm25_cf1_ug_m3") else "pm25_cf1_ug_m3", ParquetType.FLOAT),
            ParquetWriter.Column(if (renamed) RENAMED.getValue("relative_humidity_percent") else "relative_humidity_percent", ParquetType.FLOAT),
        ),
        ParquetCodec.UNCOMPRESSED,
        keyValueMetadata = opensensorFooter(if (renamed) renamedTemplate else waveshareTemplate, thing = thing),
    )
    w.begin()
    w.rowGroup(
        listOf(
            ColumnValues.Int64(LongArray(5) { (HUMID_HOUR_S + it * 10L) * 1_000_000L }, null),
            ColumnValues.Int32(intArrayOf(4, 4, 4, 4, 2), null),
            ColumnValues.Float32(floatArrayOf(9f, 170f, 30f, 31f, 50f), null),
            ColumnValues.Float32(floatArrayOf(10f, 250f, 40f, 41f, 60f), null),
            ColumnValues.Float32(floatArrayOf(50f, 80f, 0f, 120f, 50f), booleanArrayOf(true, true, false, true, true)),
        ),
    )
    w.finish()
    return out.toByteArray()
}

/** The bundled CoreS3 template, the board every device fixture comes from. */
val coreS3Template: space.opensensor.model.BoardTemplate = checkNotNull(space.opensensor.model.BundledCatalog.template(LiveFixtures.cores3Dict))

/** The bundled Waveshare template. */
val waveshareTemplate: space.opensensor.model.BoardTemplate = checkNotNull(space.opensensor.model.BundledCatalog.template(LiveFixtures.waveshareDict))

private val RENAMED = mapOf("pm25_cf1_ug_m3" to "dust_factory", "relative_humidity_percent" to "moisture")

/** A board the app does not bundle, the Waveshare one with other names for the columns the corrected PM2.5 reads. */
val renamedTemplate: space.opensensor.model.BoardTemplate = waveshareTemplate.copy(
    key = space.opensensor.model.TemplateKey("5e".repeat(32), "5e".repeat(32)),
    datastreams = waveshareTemplate.datastreams.map { ds -> RENAMED[ds.name]?.let { ds.copy(name = it) } ?: ds },
)

/** The bundled templates and [renamedTemplate], as its board served it. */
val renamedFiles: FileTemplates get() = FileTemplates.over(ServedTemplates().apply { add(renamedTemplate) })

/**
 * Reads every file as the bundled CoreS3 template. The device fixtures predate the bundled dict,
 * so the default [FileTemplates.BUNDLED] gives them rows and no metric values.
 */
val CoreS3Files: FileTemplates = FileTemplates { _, _ -> coreS3Template }

/** The `opensensor` footer entry of a file written under [template], with its dict, its desc and [intervalMs]. */
fun opensensorFooter(template: space.opensensor.model.BoardTemplate, intervalMs: Long = 10_000, desc: String? = template.key.desc, thing: String = "thing-a", clock: Pair<Long, Long> = 0L to 0L): Map<String, String> =
    mapOf(OpenSensorFooter.KEY to opensensorFooterJson(template.dict, desc, intervalMs, thing = thing, clock = clock))

/** A footer naming the bundled CoreS3 template and a 10 s cadence, as a current CoreS3 file carries. */
fun coreS3Footer(extra: Map<String, String> = emptyMap(), thing: String = "thing-a"): Map<String, String> = opensensorFooter(coreS3Template, thing = thing) + extra

/**
 * [bytes] rewritten with a firmware footer naming [dict], the bundled CoreS3 one by default, template digest [desc] and a
 * 10 s cadence. The device fixtures predate them, and a derived day file without a dict gives way to the raw
 * files. The thing and purpose of the file's own footer are kept, and [edit] may rewrite the footer JSON.
 */
fun withCoreS3Dict(
    bytes: ByteArray,
    desc: String = coreS3Template.key.desc!!,
    dict: String = coreS3Template.dict,
    edit: (String) -> String = { it },
): ByteArray = ParquetFile.wrap(bytes).use { file ->
    val sink = MemorySink()
    val own = file.metadata.footer
    val json = edit(opensensorFooterJson(dict, desc, 10_000, thing = own?.thingId ?: "thing-a", purpose = own?.purpose ?: "telemetry", clock = own?.clock?.let { it.anchorUtcUs to it.anchorMonoUs } ?: (0L to 0L)))
    val w = ParquetWriter(
        sink,
        file.leaves.map { ParquetWriter.Column(it.name, it.type, timestampUtc = it.timestampUtcUnit, fieldId = it.fieldId) },
        keyValueMetadata = file.metadata.keyValueMetadata + (OpenSensorFooter.KEY to json),
    )
    w.begin()
    w.rowGroup(file.leaves.map { file.readColumn(it) })
    w.finish()
    sink.toByteArray()
}

/**
 * The CoreS3 visible plus infrared light count, a measured integer metric with no settle window.
 * It stands in where a test needs a second stored metric beside PM2.5.
 */
val LightMetric: MetricSpec get() = checkNotNull(MetricCatalog.shared.byId("light_ch0_raw"))
