package space.opensensor.data.history

import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter

// Test-only, in the legacyFooterFixtures source set. Never part of a release build.

/**
 * An old CoreS3 device file in the layout of firmware decision 0008, MADE FROM THE DOCUMENTED LAYOUT, NOT
 * REAL FIRMWARE OUTPUT. The rows, the values and the row groups are the ones a board wrote. The names, the
 * types and the field ids are the ones of stac-opensensor `registry/columns.json`. Replace it with real
 * files once the firmware pull request has them.
 *
 * - The columns 0008 renames get their new name, and the ones it drops are gone.
 * - `boot_id` is the old `boot_id_hi`, `sequence` is INT32, PM values and the battery percent are FLOAT.
 * - The footer `clock` is the last row, its UTC and the `monotonic_us` that 0008 drops. `sensors` and
 *   `health` are placeholders.
 * - The columns no old file has (`h3_cell_id`, `location_source`, `geometry`, `sensor_flags`) are left out.
 *
 * A file whose rows have no UTC has no lean form, since no board writes such a row, so it only gets the
 * old layout's footer ([migrateLegacyFooter]). Any other file comes back the same way.
 */
fun leanLayout(bytes: ByteArray): ByteArray {
    val migrated = migrateLegacyFooter(bytes)
    return ParquetFile.wrap(migrated).use { file ->
        val names = file.leaves.map { it.name }.toSet()
        if (OLD_UTC !in names || OLD_BOOT !in names || OLD_MONO !in names) return migrated
        val utc = file.readColumn(OLD_UTC)
        val last = (0 until utc.size).lastOrNull { !utc.isNull(it) } ?: return migrated
        val clock = utc.asLong(last)!! / 1_000 to file.readColumn(OLD_MONO).asLong(last)!!
        val footer = checkNotNull(file.metadata.keyValueMetadata[OpenSensorFooter.KEY]).replace(FILE_MEMBER, leanMembers(clock) + FILE_MEMBER)
        val columns = LEAN_CORES3.filter { it.old in names }
        val chunks = ArrayList<ByteArray>()
        val writer = ParquetWriter(
            object : ParquetSink {
                override fun write(bytes: ByteArray) {
                    chunks += bytes.copyOf()
                }
            },
            columns.map { ParquetWriter.Column(it.name, it.type, timestampUtc = if (it.old == OLD_UTC) ParquetLogicalType.TimeUnit.MICROS else null, fieldId = it.fieldId) },
            keyValueMetadata = file.metadata.keyValueMetadata + (OpenSensorFooter.KEY to footer),
        )
        writer.begin()
        for (group in 0 until file.rowGroupCount) writer.rowGroup(columns.map { it.of(file.readColumn(it.old, group)) })
        writer.finish()
        chunks.reduce(ByteArray::plus)
    }
}

private const val OLD_UTC = "event_time_utc_ns"
private const val OLD_BOOT = "boot_id_hi"
private const val OLD_MONO = "monotonic_us"
private const val FILE_MEMBER = "\"file\":{\"rotation_interval_s\""

private class LeanColumn(val old: String, val name: String = old, val fieldId: Int, val type: ParquetType) {
    /** [values] of the old column in the new type. */
    fun of(values: ColumnValues): ColumnValues {
        val valid = BooleanArray(values.size) { !values.isNull(it) }.takeIf { v -> v.any { !it } }
        fun long(i: Int) = values.asLong(i) ?: 0L
        return when (type) {
            ParquetType.INT64 -> ColumnValues.Int64(LongArray(values.size) { if (old == OLD_UTC) long(it) / 1_000 else long(it) }, valid)
            ParquetType.INT32 -> ColumnValues.Int32(IntArray(values.size) { long(it).toInt() }, valid)
            else -> ColumnValues.Float32(FloatArray(values.size) { values.asDouble(it)?.toFloat() ?: 0f }, valid)
        }
    }
}

/** The columns of a lean CoreS3 file that an old one can fill, in the order and with the ids of `registry/columns.json`. */
private val LEAN_CORES3 = listOf(
    LeanColumn("event_time_utc_ns", "event_time_utc_us", 1, ParquetType.INT64),
    LeanColumn("boot_id_hi", "boot_id", 2, ParquetType.INT64),
    LeanColumn("sequence", fieldId = 3, type = ParquetType.INT32),
    LeanColumn("clock_status", "time_source", 4, ParquetType.INT32),
    LeanColumn("pms_status", "sensor_status", 8, ParquetType.INT32),
    LeanColumn("pm1_atmospheric_ug_m3", "pm1_ug_m3", 9, ParquetType.FLOAT),
    LeanColumn("pm25_atmospheric_ug_m3", "pm25_ug_m3", 10, ParquetType.FLOAT),
    LeanColumn("pm10_atmospheric_ug_m3", "pm10_ug_m3", 11, ParquetType.FLOAT),
    LeanColumn("pm1_cf1_ug_m3", fieldId = 17, type = ParquetType.FLOAT),
    LeanColumn("pm25_cf1_ug_m3", fieldId = 18, type = ParquetType.FLOAT),
    LeanColumn("pm10_cf1_ug_m3", fieldId = 19, type = ParquetType.FLOAT),
    LeanColumn("particles_gt03_per_01l", fieldId = 20, type = ParquetType.INT32),
    LeanColumn("particles_gt05_per_01l", fieldId = 21, type = ParquetType.INT32),
    LeanColumn("particles_gt10_per_01l", fieldId = 22, type = ParquetType.INT32),
    LeanColumn("particles_gt25_per_01l", fieldId = 23, type = ParquetType.INT32),
    LeanColumn("particles_gt50_per_01l", fieldId = 24, type = ParquetType.INT32),
    LeanColumn("particles_gt100_per_01l", fieldId = 25, type = ParquetType.INT32),
    LeanColumn("accel_x_g", fieldId = 26, type = ParquetType.FLOAT),
    LeanColumn("accel_y_g", fieldId = 27, type = ParquetType.FLOAT),
    LeanColumn("accel_z_g", fieldId = 28, type = ParquetType.FLOAT),
    LeanColumn("gyro_x_dps", fieldId = 29, type = ParquetType.FLOAT),
    LeanColumn("gyro_y_dps", fieldId = 30, type = ParquetType.FLOAT),
    LeanColumn("gyro_z_dps", fieldId = 31, type = ParquetType.FLOAT),
    LeanColumn("mag_x_raw", fieldId = 32, type = ParquetType.INT32),
    LeanColumn("mag_y_raw", fieldId = 33, type = ParquetType.INT32),
    LeanColumn("mag_z_raw", fieldId = 34, type = ParquetType.INT32),
    LeanColumn("imu_temperature_c", fieldId = 35, type = ParquetType.FLOAT),
    LeanColumn("light_ch0_raw", fieldId = 36, type = ParquetType.INT32),
    LeanColumn("light_ch1_raw", fieldId = 37, type = ParquetType.INT32),
    LeanColumn("proximity_raw", fieldId = 38, type = ParquetType.INT32),
    LeanColumn("light_status", fieldId = 39, type = ParquetType.INT32),
    LeanColumn("vbus_mv", fieldId = 40, type = ParquetType.INT32),
    LeanColumn("battery_mv", fieldId = 41, type = ParquetType.INT32),
    LeanColumn("battery_percent", fieldId = 42, type = ParquetType.FLOAT),
    LeanColumn("charging_status", fieldId = 43, type = ParquetType.INT32),
)
