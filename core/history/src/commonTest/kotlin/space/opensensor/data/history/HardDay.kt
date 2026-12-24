package space.opensensor.data.history

import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics

/** The UTC day of [hardDay]. */
const val HARD_DAY = 20_000L

/**
 * One day of six board files at 10 s that a check finds hard. An hour without rows, null times, null
 * values in every check column, a clock that steps back one hour inside a file, a file that overlaps the
 * one before it, a file with its masses in doubles that are no float, and rows that raise each rule.
 */
fun hardDay(): List<Pair<ArchiveRecord, ByteArray>> {
    val raw = ParquetFile.wrap(fixtureBytes("parquet/device/v3-board-2rg-180rows.parquet"))
    val base = raw.leaves.map { raw.readColumn(it) }
    val rows = 700
    val starts = longArrayOf(0, 7_000, 12_000, 25_000, 33_000, 60_000)
    val masses = setOf("pm1_atmospheric_ug_m3", AirMetrics.PM25.column, "pm10_atmospheric_ug_m3")
    check(raw.leaves.none { it.name == AirFamily.RELATIVE_HUMIDITY })
    return starts.indices.map { f ->
        val columns = raw.leaves.map { leaf ->
            val wide = f == 3 && leaf.name in masses
            ParquetWriter.Column(leaf.name, if (wide) ParquetType.DOUBLE else leaf.type, timestampUtc = leaf.timestampUtcUnit, fieldId = leaf.fieldId)
        }
        val values = raw.leaves.mapIndexed { c, leaf ->
            val col = base[c]

            // Rows 200 to 260 repeat one row, so the counts freeze.
            fun at(i: Int) = if (i in 200..260) 20 else (i * 7 + f) % col.size
            fun number(i: Int): Double = when {
                leaf.name == AirMetrics.PM25.column && i == 100 -> 400.0
                leaf.name == "pm10_atmospheric_ug_m3" && i == 100 -> 500.0
                leaf.name == AirMetrics.PM25.column && i in 300..304 -> 90.0
                leaf.name == "pm10_atmospheric_ug_m3" && i in 300..304 -> 20.0
                else -> col.asDouble(at(i)) ?: 0.0
            }
            val checked = leaf.name in masses || leaf.name.startsWith("particles_")
            val valid = BooleanArray(rows) { i -> !(checked && (i + c) % 97 == 0) && !col.isNull(at(i)) }
            when {
                leaf.name == UtcColumns.EVENT_US -> ColumnValues.Int64(
                    LongArray(rows) { i -> (HARD_DAY * 86_400L + 3_600L + starts[f] + i * 10L - (if (f == 4 && i >= 350) 3_600L else 0L)) * 1_000_000L },
                    BooleanArray(rows) { it % 113 != 5 },
                )
                leaf.name == ParquetIndexer.SEQ -> ColumnValues.Int32(IntArray(rows) { it + f * rows }, null)
                f == 3 && leaf.name in masses -> ColumnValues.Float64(DoubleArray(rows) { number(it) + 0.1 }, valid)
                col is ColumnValues.Int32 -> ColumnValues.Int32(IntArray(rows) { number(it).toInt() }, valid)
                col is ColumnValues.Int64 -> ColumnValues.Int64(LongArray(rows) { col.values[at(it)] }, valid)
                col is ColumnValues.Float32 -> ColumnValues.Float32(FloatArray(rows) { number(it).toFloat() }, valid)
                col is ColumnValues.Float64 -> ColumnValues.Float64(DoubleArray(rows) { number(it) }, valid)
                col is ColumnValues.Binary -> {
                    val parts = List(rows) { if (valid[it]) col.data.copyOfRange(col.offsets[at(it)], col.offsets[at(it) + 1]) else ByteArray(0) }
                    val offsets = IntArray(rows + 1)
                    for (i in 0 until rows) offsets[i + 1] = offsets[i] + parts[i].size
                    val data = ByteArray(offsets[rows])
                    for (i in 0 until rows) parts[i].copyInto(data, offsets[i])
                    ColumnValues.Binary(offsets, data, valid)
                }
                else -> error("unexpected column ${col::class}")
            }
        }
        // The board has no humidity sensor, so the day adds the column.
        val humidity = ColumnValues.Float32(FloatArray(rows) { if (it in 350..370) 91f else 40.3f + it % 7 }, BooleanArray(rows) { it % 97 != 3 })
        val sink = MemorySink()
        val writer = ParquetWriter(sink, columns + ParquetWriter.Column(AirFamily.RELATIVE_HUMIDITY, ParquetType.FLOAT), keyValueMetadata = raw.metadata.keyValueMetadata + coreS3Footer())
        writer.begin()
        writer.rowGroup(values + humidity)
        writer.finish()
        val bytes = sink.toByteArray()
        ArchiveRecord("thing-a", "hard/$f.parquet", bytes.size.toLong(), f.toLong(), "sha-$f", 1, "fixture", indexedAtEpochMs = 1, rows = rows.toLong()) to bytes
    }
}
