package space.opensensor.demo

import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.model.BoardTemplate
import space.opensensor.model.DataFileName
import space.opensensor.model.Datastream
import kotlin.math.roundToInt
import kotlin.math.roundToLong
import kotlin.random.Random

/** The board, boot and clock every file of one demo boot names. [bootUtcUs] is UTC at boot in microseconds. */
internal class DemoOrigin(val thing: String, val deviceId: String, val bootId: String, val firmware: String, val bootUtcUs: Long)

/**
 * Real Parquet files of the demo board, the columns of [template] with one row every [intervalMs]. The
 * values come from [DemoValues], so this names no sensor. The board has no location, so the location
 * columns are null, as a board without one writes them. Each file carries the `opensensor` footer History
 * trusts, and its digests name [template].
 */
internal class DemoParquet(private val template: BoardTemplate, private val intervalMs: Long, private val rnd: Random) {

    private val streams = template.datastreams.filter { !it.isDerived }

    /** [rows] rows from [startUtcUs] and sequence [firstSeq], as file [counter] of its boot. */
    fun file(origin: DemoOrigin, startUtcUs: Long, rows: Int, firstSeq: Long, counter: Long, purpose: String = TELEMETRY): ByteArray {
        val values = DemoValues(template, streams, rnd)
        // One slot per row for every measured column, filled row by row, since each step moves them all.
        val readings = streams.map { DoubleArray(rows) }
        for (row in 0 until rows) {
            values.step()
            streams.forEachIndexed { i, stream -> readings[i][row] = values[stream] }
        }
        val sink = Bytes()
        ParquetWriter(sink, streams.map(::column), ParquetCodec.LZ4_RAW, mapOf("opensensor" to footer(origin, rows, counter, purpose)), createdBy = origin.firmware).run {
            begin()
            rowGroup(
                streams.mapIndexed { i, stream ->
                    when (stream.name) {
                        template.primaryDatetime -> ColumnValues.Int64(LongArray(rows) { startUtcUs + it * intervalMs * 1_000 }, null)
                        BOOT_ID -> ColumnValues.Int64(LongArray(rows) { origin.bootId.take(16).toULong(16).toLong() }, null)
                        SEQUENCE -> ColumnValues.Int32(IntArray(rows) { (firstSeq + it).toInt() }, null)
                        else -> cells(stream, readings[i], if (stream.name in LOCATION) BooleanArray(rows) else null)
                    }
                },
            )
            finish()
        }
        return sink.toByteArray()
    }

    private fun column(stream: Datastream): ParquetWriter.Column {
        val type = physical(stream)
        return ParquetWriter.Column(
            stream.name,
            type,
            timestampUtc = ParquetLogicalType.TimeUnit.MICROS.takeIf { stream.name == template.primaryDatetime },
            utf8 = type == ParquetType.BYTE_ARRAY && stream.type != GEOMETRY,
            geometry = if (stream.type == GEOMETRY) ParquetWriter.GeometryAnnotation() else null,
            fieldId = stream.fieldId,
        )
    }

    private fun physical(stream: Datastream): ParquetType = when {
        stream.type == "float" -> ParquetType.FLOAT
        stream.type == "double" -> ParquetType.DOUBLE
        stream.type.endsWith("int64") -> ParquetType.INT64
        stream.isInteger -> ParquetType.INT32
        else -> ParquetType.BYTE_ARRAY
    }

    /** A column that holds no number is null in every row, since the template says nothing about its text. */
    private fun cells(stream: Datastream, v: DoubleArray, valid: BooleanArray?): ColumnValues = when (physical(stream)) {
        ParquetType.FLOAT -> ColumnValues.Float32(FloatArray(v.size) { v[it].toFloat() }, valid)
        ParquetType.DOUBLE -> ColumnValues.Float64(v, valid)
        ParquetType.INT64 -> ColumnValues.Int64(LongArray(v.size) { v[it].roundToLong() }, valid)
        ParquetType.INT32 -> ColumnValues.Int32(IntArray(v.size) { v[it].roundToInt() }, valid)
        else -> ColumnValues.Binary(IntArray(v.size + 1), ByteArray(0), BooleanArray(v.size))
    }

    /** Every member `footer.json` of stac-opensensor v0.1.0 requires. The template link is a placeholder, since the app bundles the template. */
    private fun footer(origin: DemoOrigin, rows: Int, counter: Long, purpose: String): String {
        val sensor = template.primary?.let(template::datastream)?.sensor
        return """{"version":"0.1.0","thing":{"id":"${origin.thing}","device_id":"${origin.deviceId}","board":"${sensor?.board ?: DEMO}","deployment_id":"unknown","mobility":"fixed"},""" +
            """"firmware":{"version":"${origin.firmware}","schema":"${template.schema}","boot_id":"${origin.bootId}"},""" +
            """"dictionary":{"sha256":"${template.dict}"},""" +
            """"template":{"href":"https://example.invalid/${template.key.desc}.json","sha256":"${template.key.desc}"},""" +
            """"acquisition":{"sample_interval_ms":$intervalMs,"time_semantics":"sample instant, UTC"},""" +
            """"clock":{"anchor_utc_us":${origin.bootUtcUs},"anchor_mono_us":0},""" +
            """"sensors":[{"model":"${sensor?.procedure ?: DEMO}","prefix":""}],""" +
            """"health":{"heap_min_free_bytes":180000,"psram_free_bytes":7000000,"rows_dropped":0,"sample_deadlines_missed":0,"storage_errors":0,"queue_high_water":1},""" +
            """"file":{"rotation_interval_s":${DataFileName.SLOT_S},"counter":$counter,"row_groups":1,"row_group_rows_max":$rows,"compression":"LZ4_RAW","purpose":"$purpose"}}"""
    }

    private class Bytes : ParquetSink {
        private val parts = ArrayList<ByteArray>()

        override fun write(bytes: ByteArray) {
            parts += bytes.copyOf()
        }

        fun toByteArray(): ByteArray {
            val out = ByteArray(parts.sumOf { it.size })
            var at = 0
            for (part in parts) {
                part.copyInto(out, at)
                at += part.size
            }
            return out
        }
    }

    companion object {
        const val TELEMETRY = "telemetry"

        /** A benchmark copy, which stays out of History. */
        const val BENCHMARK = "codec-comparison-duplicate-rows"

        private const val DEMO = "demo"
        private const val GEOMETRY = "geometry"
        private const val BOOT_ID = "boot_id"
        private const val SEQUENCE = "sequence"
        private val LOCATION = setOf("h3_cell_id", "location_source", "geometry")
    }
}
