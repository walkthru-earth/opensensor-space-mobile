package space.opensensor.discover

import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter

/**
 * A daily cells file whose `devices` is text, in two row groups. Its footer states [sizes] for that column, not its
 * real sizes. Everything else is right.
 */
internal fun cellsWithTextDevices(cell: Long, epochDay: Int, sizes: List<Long>): ByteArray {
    val parts = ArrayList<ByteArray>()
    val sink = object : ParquetSink {
        override fun write(bytes: ByteArray) {
            parts += bytes.copyOf()
        }
    }
    val columns = listOf("h3_index" to ParquetType.INT64, "date" to ParquetType.INT32, "devices" to ParquetType.BYTE_ARRAY)
    ParquetWriter(sink, columns.map { (name, type) -> ParquetWriter.Column(name, type) }, ParquetCodec.UNCOMPRESSED).apply {
        begin()
        for (at in sizes.indices) {
            val text = ByteArray(200 + at) { 0x33 }
            rowGroup(listOf(ColumnValues.Int64(longArrayOf(cell), null), ColumnValues.Int32(intArrayOf(epochDay), null), ColumnValues.Binary(intArrayOf(0, text.size), text, null)))
        }
        finish()
    }
    val file = parts.reduce(ByteArray::plus)
    val metadata = ParquetFile.wrap(file).metadata
    val end = file.size - 8
    var footer = file.copyOfRange(end - metadata.footerLength, end)
    for ((at, size) in sizes.withIndex()) {
        // Three i64 fields in a row, the values, the uncompressed and the compressed size.
        val chunk = metadata.rowGroups[at].columns[2]
        val values = i64(chunk.numValues)
        val compressed = i64(chunk.totalCompressedSize)
        val old = values + i64(chunk.totalUncompressedSize) + compressed
        val found = (0..footer.size - old.size).single { from -> old.indices.all { footer[from + it] == old[it] } }
        footer = footer.copyOf(found) + values + i64(size) + compressed + footer.copyOfRange(found + old.size, footer.size)
    }
    val length = ByteArray(4) { (footer.size shr (8 * it)).toByte() }
    return file.copyOf(end - metadata.footerLength) + footer + length + "PAR1".encodeToByteArray()
}

/** An i64 field of Thrift compact that follows the field before it. */
private fun i64(value: Long): ByteArray {
    val out = ArrayList<Byte>()
    out += 0x16
    var left = (value shl 1) xor (value shr 63)
    while (left and 0x7FL.inv() != 0L) {
        out += (left and 0x7F or 0x80).toByte()
        left = left ushr 7
    }
    out += left.toByte()
    return out.toByteArray()
}
