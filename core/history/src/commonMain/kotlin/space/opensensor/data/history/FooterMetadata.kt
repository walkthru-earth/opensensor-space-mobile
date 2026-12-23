package space.opensensor.data.history

import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetFileMetadata

/** The column with the first 64 bits of the boot id of each row, a signed INT64. */
const val BOOT_ID_COLUMN = "boot_id"

/**
 * The `opensensor` footer of a raw file, or null when it has none the app can trust. Every footer
 * value the app reads (thing, purpose, digests, cadence, clock and sensors) comes from here. No
 * unprefixed footer key is read.
 */
val ParquetFileMetadata.footer: OpenSensorFooter? get() = OpenSensorFooter.of(keyValueMetadata)

/**
 * The boot of this file's rows. The rows hold its first 64 bits in `boot_id`, 16 hex digits, and the
 * footer `firmware.boot_id` holds all 32. The footer value counts only when it starts with the digits of
 * the first row that has a boot, else the 16 digits of that row are the answer. Null when no row of the
 * first row group has one.
 */
fun ParquetFile.rowBootId(): String? {
    if (rowGroupCount == 0) return null
    val leaf = metadata.leaf(BOOT_ID_COLUMN) ?: return null
    val boot = LongColumn.of(readColumn(leaf, 0))
    val at = (0 until boot.size).firstOrNull(boot::has) ?: return null
    val hex = bootHex(boot.values[at])
    return metadata.footer?.bootId?.takeIf { it.startsWith(hex) } ?: hex
}

/** [boot] as unsigned 16 digit lowercase hex, the first half of the firmware boot text. */
internal fun bootHex(boot: Long): String = boot.toULong().toString(16).padStart(16, '0')
