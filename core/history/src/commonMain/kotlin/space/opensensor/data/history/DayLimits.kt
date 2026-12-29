package space.opensensor.data.history

import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter

/** The files of one UTC day hold more than [DayLimits] allows, so the day is not built from them. */
class DayTooLargeException(what: String) : Exception("day too large, $what")

/**
 * What one UTC day may cost. Small files can stand for many rows or much text, and any number of them can
 * lie in one day, so no check of a single file bounds a day.
 *
 * The busiest of 75 real days measured on 2026-12-27 has 8,640 rows, the most files on one day are 130 and
 * the most columns of all its files together 81. A board samples once a second at most (`kMinSampleIntervalMs` of
 * the firmware), which is 86,400 rows a day and 3,600 an hour. A raised limit needs a new
 * [DeriveSignature.VERSION], since a refused day is not tried again under the same signature. [MAX_ROWS] also holds for
 * a day that was built before it, found from the index. The other limits only stop a build, so a day file that exists stays.
 */
object DayLimits {
    /** Rows of all files of a day, repeats included. More gives the day no averages either. */
    const val MAX_ROWS = 500_000L

    /** Columns of all files of a day together. */
    const val MAX_COLUMNS = 2_000

    /**
     * Bytes one hour may take while it is built, all of them decoded. They are the files it reads, every column of the day
     * for every row of the hour whether the row has a value or not, its text again, and the page of the largest column.
     * The largest days still built took 40 MB of heap in all on a JVM (`DailyParquetMemoryTest`), a day of one row a second 9 MB.
     */
    const val MAX_HOUR_BYTES = 32L * 1024 * 1024

    /** Bytes of the smallest and largest texts of each column and hour, which stay until the footer is written. */
    const val MAX_FOOTER_TEXT = 8L * 1024 * 1024

    /** What a decoded column costs besides its values, so files of one row and many columns count too. */
    private const val COLUMN_BYTES = 200L

    /** The widest number with its bit of validity as a byte. */
    private const val WIDEST = 9L

    /** The writer holds a page as values, as bytes, joined and compressed. */
    private const val PAGE_COPIES = 4L

    /** Whether the files of one day hold too many rows, told from the index alone. */
    fun tooManyRows(sources: List<ArchiveRecord>): Boolean = rowsOf(sources) > MAX_ROWS

    /** The rows of [sources] by the index, right up to [MAX_ROWS] and above it only more than that. */
    internal fun rowsOf(sources: List<ArchiveRecord>): Long = sources.sumOf { counted(it.rows ?: 0L) }

    /** A count of [rows] a footer states, capped so that no number of files can overflow the sum. */
    internal fun counted(rows: Long): Long = rows.coerceIn(0, MAX_ROWS + 1)

    /**
     * Whether a day of [files] stays below the limits even with all its [rows] in one hour, told without reading
     * it. Half of the hour is left for text, whose size nobody knows here. A day this gets wrong is tried again
     * at each pass, never built.
     */
    internal fun clearlySmall(rows: Long, columns: Int, files: Int): Boolean =
        columns <= MAX_COLUMNS / 2 && rows <= MAX_ROWS / 2 && columns * (rows * WIDEST + files * COLUMN_BYTES) + rows * WIDEST * PAGE_COPIES <= MAX_HOUR_BYTES / 2

    internal fun checkRows(rows: Long) {
        if (rows > MAX_ROWS) throw DayTooLargeException("$rows rows")
    }

    /**
     * Checks an hour of [rows] rows before anything of it is allocated. [held] is the size of the files decoded so far and
     * [text] their text by column.
     */
    internal fun checkHour(rows: Int, columns: List<ParquetWriter.Column>, held: Long, text: Map<String, Long>) {
        var bytes = held
        var largest = 0L
        for (column in columns) {
            val values = rows * (slotOf(column.type) + 1L) + (text[column.name] ?: 0L)
            bytes += values + COLUMN_BYTES
            largest = maxOf(largest, values)
        }
        bytes += largest * PAGE_COPIES
        if (bytes > MAX_HOUR_BYTES) throw DayTooLargeException("$bytes bytes in one hour")
    }

    internal fun checkFooterText(bytes: Long) {
        if (bytes > MAX_FOOTER_TEXT) throw DayTooLargeException("$bytes bytes of text in the footer")
    }

    /** The bytes a decoded column holds. */
    internal fun bytesOf(column: ColumnValues): Long {
        val slot = when (column) {
            is ColumnValues.Int32, is ColumnValues.Float32, is ColumnValues.Binary -> 4L
            is ColumnValues.Int64, is ColumnValues.Float64 -> 8L
        }
        return COLUMN_BYTES + column.size * (slot + 1) + textOf(column)
    }

    internal fun textOf(column: ColumnValues): Long = if (column is ColumnValues.Binary) column.data.size.toLong() else 0L

    /** At most what the smallest and the largest text of a chunk take. */
    internal fun footerTextOf(column: ColumnValues): Long {
        if (column !is ColumnValues.Binary) return 0L
        var longest = 0
        for (i in 0 until column.size) longest = maxOf(longest, column.length(i))
        return 2L * longest
    }

    private fun slotOf(type: ParquetType): Long = if (type == ParquetType.INT64 || type == ParquetType.DOUBLE) 8L else 4L
}
