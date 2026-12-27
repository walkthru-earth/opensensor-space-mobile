package space.opensensor.data.history.parquet

/**
 * The bytes one file of unknown origin may cost while it is read. A few bytes of a Parquet file can stand for
 * gigabytes, a long dictionary value on every row, a page of zeros or millions of nulls, and the size of
 * the file says nothing about that. Hand one to [ParquetFile.wrap] and every read of that file draws on it, each
 * array before it is allocated and each page before it is decompressed. The read that goes over it throws a
 * [ParquetFormatException].
 */
class DecodeBudget(private var left: Long) {
    /** True once a read asked for more than was left. */
    var exhausted: Boolean = false
        private set

    /** Takes [bytes] off. A negative number is a size that overflowed, so it ends the budget and never adds to it. */
    internal fun charge(bytes: Long, what: String) {
        if (exhausted || bytes < 0 || bytes > left) {
            exhausted = true
            throw ParquetFormatException("$what goes over the decode budget of this file")
        }
        left -= bytes
    }

    internal companion object {
        /** What a page costs besides its bytes, so a chain of empty pages ends too. */
        const val PAGE = 1024L

        /** Bytes of objects one byte of a footer may turn into. */
        const val FOOTER_FACTOR = 32L
    }
}
