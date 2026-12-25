package space.opensensor.data.history.parquet

/** The browser only inflates asynchronously (`DecompressionStream`), so pages go through [PortableGzip]. */
internal actual fun gunzipInto(src: ByteArray, srcOffset: Int, srcLength: Int, dst: ByteArray, dstOffset: Int, dstLength: Int): Int =
    PortableGzip.gunzipInto(src, srcOffset, srcLength, dst, dstOffset, dstLength)
