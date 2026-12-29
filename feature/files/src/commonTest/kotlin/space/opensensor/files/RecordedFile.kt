package space.opensensor.files

import space.opensensor.data.history.opensensorFooterJson
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter

/** One file with a real footer, recorded in [mobility] mode, or with no footer. */
internal fun recorded(mobility: String?, seq: Long = 3, version: String = "0.2.0"): ByteArray {
    val out = mutableListOf<Byte>()
    val sink = object : ParquetSink {
        override fun write(bytes: ByteArray) {
            out += bytes.toList()
        }
    }
    val footer = mobility?.let { opensensorFooterJson(dict = null, desc = null, intervalMs = 10_000, thing = "s", mobility = it, version = version) }
    val writer = ParquetWriter(sink, listOf(ParquetWriter.Column("seq", ParquetType.INT64)), keyValueMetadata = footer?.let { mapOf("opensensor" to it) }.orEmpty())
    writer.begin()
    writer.rowGroup(listOf(ColumnValues.Int64(longArrayOf(seq), null)))
    writer.finish()
    return out.toByteArray()
}
