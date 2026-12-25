package space.opensensor.data.history.parquet

actual class LocalRangeSource actual constructor(file: LocalFile) : RangeSource {
    private val reader = LocalFileReader(file.path)
    private val size: Long = reader.size
    private val id = SourceId(file.path, size, "$size-${reader.revision}")

    actual override suspend fun id(): SourceId = id

    actual override suspend fun readTail(n: Int): ByteView {
        val length = minOf(n.coerceAtLeast(0).toLong(), size).toInt()
        return reader.view(size - length, length)
    }

    actual override suspend fun readRanges(ranges: List<LongRange>): List<ByteView> =
        ranges.map { r -> if (r.isEmpty()) ByteView.EMPTY else reader.view(r.first, rangeLength(r)) }

    actual override fun close() = reader.close()
}
