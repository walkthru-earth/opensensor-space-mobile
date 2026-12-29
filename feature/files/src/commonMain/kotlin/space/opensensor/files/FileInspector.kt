package space.opensensor.files

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveStore
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.history.ParquetIndex
import space.opensensor.data.history.ParquetIndexer
import space.opensensor.data.history.UtcColumns
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.Geometry
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetFormatException
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.Wkb
import space.opensensor.model.BitField
import space.opensensor.storage.ioDispatcher
import space.opensensor.storage.letThePageRun
import space.opensensor.units.formatFixed
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.TimeSource

/** One decoded column, summarised for the table. Only its first and last values are formatted, once. */
data class ColumnSummary(
    val name: String,
    val type: ParquetType,
    /** The UTC `TIMESTAMP` unit as `us`, `ns` or `ms`, else null. */
    val timestampUnit: String?,
    val rows: Int,
    val nulls: Int,
    val min: String,
    val max: String,
    val first: String,
    val last: String,
    /** Footer statistics (v6 writer) for cross-checking against the decode, else null. */
    val statsMin: String?,
    val statsMax: String?,
    /**
     * What a status column says over every row, named by the file's board template. Empty when no row set
     * anything. Null for a column the template gives no bit fields, for one without a value, and for a
     * floating point column with a value that is no whole number, which keeps its range.
     */
    val bits: List<SetBit>? = null,
)

/**
 * One page of rows, keyed by row index (#98). [from] is the index of the first row on the page in the
 * file, [rows] holds one formatted cell per column of [columns]. Only these rows were formatted.
 */
data class RowPage(val from: Long, val totalRows: Long, val columns: List<String>, val rows: List<List<String>>) {
    /** The index after the last row on the page. */
    val to: Long get() = from + rows.size
}

/** What the Rows card shows. */
sealed interface RowsState {
    /** No page asked for yet on this file. */
    data object Idle : RowsState

    data object Loading : RowsState

    data class Shown(val page: RowPage) : RowsState

    /** The page at [from] could not be read, for example the file went away after the summary loaded. */
    data class Unavailable(val from: Long) : RowsState
}

data class RowGroupSummary(val ordinal: Int, val rows: Long, val bytes: Long, val firstUtcNs: Long?, val lastUtcNs: Long?)

enum class FailReason { NOT_IN_ARCHIVE, READER_REFUSED, UNREADABLE }

sealed interface FileMetricsState {
    data object Loading : FileMetricsState

    /** [detail] is the reader's technical message, shown at Developer level only. */
    data class Failed(val reason: FailReason, val detail: String? = null) : FileMetricsState
    data class Loaded(
        val thing: String,
        val name: String,
        val sizeBytes: Long,
        val index: ParquetIndex,
        val codec: ParquetCodec?,
        val footerBytes: Int,
        val columnOrders: Int,
        val rowGroups: List<RowGroupSummary>,
        val columns: List<ColumnSummary>,
        val metadata: Map<String, String>,
        val decodeMillis: Long,
        /** Its footer names a version this app does not read, so History shows at most averages an older app made from it. */
        val otherFormat: Boolean = false,
    ) : FileMetricsState
}

/**
 * Opens one archived file with the app's own Parquet reader (`:core:parquet`, the same on Android and
 * iOS) and decodes every column, so the Metrics screen doubles as the on-phone proof of the reader on
 * real files. A column's summary formats only its first and last value. Rows are formatted one
 * [page] at a time, from the row groups that hold them (#98). Read only, through
 * [ArchiveStore.reader]. Nothing here changes the archive.
 */
object FileInspector {
    /** Rows on one [page]. */
    const val PAGE_ROWS = 20

    /**
     * Rows [from] until `from + size` of the file, or null when it cannot be read. [from] is clamped
     * into the file, so a page past the end shows the last rows.
     */
    suspend fun page(store: ArchiveStore, thing: String, name: String, from: Long, size: Int = PAGE_ROWS, templates: FileTemplates = FileTemplates.SERVED): RowPage? {
        val key = runCatching { ArchiveKey(thing, name) }.getOrNull() ?: return null
        return try {
            if (!store.exists(key)) return null
            ParquetFile.open(store.reader(key), name).use { page(it, from, size, templates) }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // The summary already shows why the file cannot be read.
            null
        }
    }

    /**
     * One page of [pf]. Each column decodes only the row groups the page overlaps, each cell is formatted
     * once with [format], with [formatGeometry] in a geometry column, or with [formatBits] in a column
     * the file's template in [templates] gives bit fields.
     */
    internal suspend fun page(pf: ParquetFile, from: Long, size: Int, templates: FileTemplates = FileTemplates.SERVED, format: (ColumnValues, Int) -> String = ::formatCell): RowPage {
        require(size > 0) { "page size must be positive" }
        val total = pf.numRows
        val start = from.coerceIn(0L, maxOf(0L, total - size))
        val end = minOf(total, start + size)
        val leaves = pf.leaves
        val geometry = geometryNames(pf)
        val bitfields = bitfields(pf, templates)
        val cells = Array((end - start).toInt()) { arrayOfNulls<String>(leaves.size) }
        val pauses = Pauses()
        var groupStart = 0L
        pf.metadata.rowGroups.forEachIndexed { g, rg ->
            val groupEnd = groupStart + rg.numRows
            val lo = maxOf(start, groupStart)
            val hi = minOf(end, groupEnd)
            if (lo < hi) {
                leaves.forEachIndexed { c, leaf ->
                    pauses.before(rg.numRows)
                    val col = pf.readColumn(leaf, g)
                    val fields = bitfields[leaf.name]
                    val cell: (ColumnValues, Int) -> String = when {
                        fields != null -> { values, i -> values.bitsAt(i)?.let { formatBits(it, fields) } ?: format(values, i) }
                        leaf.name in geometry -> ::formatGeometry
                        else -> format
                    }
                    for (r in lo until hi) {
                        val i = (r - groupStart).toInt()
                        cells[(r - start).toInt()][c] = if (col.isNull(i)) NO_VALUE else cell(col, i)
                    }
                }
            }
            groupStart = groupEnd
        }
        return RowPage(start, total, leaves.map { it.name }, cells.map { row -> row.map { it ?: NO_VALUE } })
    }

    suspend fun describe(store: ArchiveStore, thing: String, name: String, templates: FileTemplates = FileTemplates.SERVED): FileMetricsState {
        val key = runCatching { ArchiveKey(thing, name) }.getOrNull()
            ?: return FileMetricsState.Failed(FailReason.NOT_IN_ARCHIVE, name)
        return try {
            if (!store.exists(key)) return FileMetricsState.Failed(FailReason.NOT_IN_ARCHIVE, name)
            val mark = TimeSource.Monotonic.markNow()
            val reader = store.reader(key)
            // Closes the file and its reader before returning (#61).
            ParquetFile.open(reader, name).use { pf ->
                val index = ParquetIndexer.index(pf, templates)
                val md = pf.metadata
                val utcLeaf = UtcColumns.eventLeaf(md)
                // Footer statistics are in the column's own unit, the summary is in nanoseconds.
                val scale = utcLeaf?.let { runCatching { UtcColumns.nanosPerUnit(it) }.getOrNull() }
                val groups = md.rowGroups.mapIndexed { g, rg ->
                    val s = utcLeaf?.takeIf { scale != null }?.let { rg.columns[it.index].statistics }
                    RowGroupSummary(g, rg.numRows, rg.totalByteSize, s?.minLong(ParquetType.INT64)?.let { UtcColumns.scaleToNs(it, scale!!) }, s?.maxLong(ParquetType.INT64)?.let { UtcColumns.scaleToNs(it, scale!!) })
                }
                val geometry = geometryNames(pf)
                val bitfields = bitfields(pf, templates)
                val pauses = Pauses()
                val columns = pf.leaves.map { leaf ->
                    pauses.before(pf.numRows)
                    val col = pf.readColumn(leaf)
                    val stats = md.rowGroups.firstOrNull()?.columns?.get(leaf.index)?.statistics?.takeIf { md.rowGroups.size == 1 && it.hasMinMax }
                    val float = leaf.type == ParquetType.FLOAT
                    summarize(
                        leaf.name,
                        leaf.type,
                        leaf.timestampUtcUnit?.let(::unitLabel),
                        col,
                        stats?.let { s -> if (float) s.minFloat()?.toString() else s.minLong(leaf.type)?.toString() },
                        stats?.let { s -> if (float) s.maxFloat()?.toString() else s.maxLong(leaf.type)?.toString() },
                        bitfields[leaf.name],
                        if (leaf.name in geometry) ::formatGeometry else ::formatCell,
                    )
                }
                FileMetricsState.Loaded(
                    thing = thing,
                    name = name,
                    sizeBytes = reader.size,
                    index = index,
                    codec = md.rowGroups.firstOrNull()?.columns?.firstOrNull()?.codec,
                    footerBytes = md.footerLength,
                    columnOrders = md.columnOrders.size,
                    rowGroups = groups,
                    columns = columns,
                    metadata = md.keyValueMetadata,
                    decodeMillis = mark.elapsedNow().inWholeMilliseconds,
                    otherFormat = OpenSensorFooter.isOtherFormat(md.keyValueMetadata),
                )
            }
        } catch (e: ParquetFormatException) {
            FileMetricsState.Failed(FailReason.READER_REFUSED, e.message)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // A missing final throws from the store, any other read error lands here too.
            FileMetricsState.Failed(FailReason.UNREADABLE, e.message)
        }
    }

    /**
     * Lets the page of a browser run between columns, after every [VALUES] decoded values. That is about ten
     * milliseconds, so a usual file of a board has no pause. The count and not the clock decides, so a test
     * sees the same steps on every machine.
     */
    private class Pauses {
        private var decoded = 0L

        /** Call before a column of [values] is decoded. */
        suspend fun before(values: Long) {
            if (decoded > 0 && decoded + values > VALUES) {
                letThePageRun()
                decoded = 0
            }
            decoded += values
        }

        private companion object {
            const val VALUES = 50_000L
        }
    }

    internal fun summarize(
        name: String,
        type: ParquetType,
        timestampUnit: String?,
        col: ColumnValues,
        statsMin: String?,
        statsMax: String?,
        bitfields: List<BitField>? = null,
        format: (ColumnValues, Int) -> String = ::formatCell,
    ): ColumnSummary {
        // Indexes only. Formatting every value of a long column cost a string per row (#98).
        var first = -1
        var last = -1
        var minD = Double.POSITIVE_INFINITY
        var maxD = Double.NEGATIVE_INFINITY
        var minL = Long.MAX_VALUE
        var maxL = Long.MIN_VALUE
        var any = false
        // A field of several bits keeps each value it held, so the values are not merged into one mask.
        val held = LinkedHashSet<Long>()
        var allBits = bitfields != null
        for (i in 0 until col.size) {
            if (col.isNull(i)) continue
            any = true
            if (first < 0) first = i
            last = i
            when (col) {
                is ColumnValues.Float32, is ColumnValues.Float64 -> {
                    val v = col.asDouble(i)!!
                    if (!v.isNaN()) {
                        if (v < minD) minD = v
                        if (v > maxD) maxD = v
                        if (allBits) col.bitsAt(i)?.let(held::add) ?: run { allBits = false }
                    }
                }
                // Strings and WKB have no numeric range.
                is ColumnValues.Binary -> Unit
                else -> {
                    val v = col.asLong(i)!!
                    if (v < minL) minL = v
                    if (v > maxL) maxL = v
                    if (allBits) col.bitsAt(i)?.let(held::add)
                }
            }
        }
        val (minText, maxText) = when {
            !any -> NO_VALUE to NO_VALUE
            col is ColumnValues.Float32 || col is ColumnValues.Float64 ->
                (if (minD.isFinite()) formatValue(minD) else NO_VALUE) to (if (maxD.isFinite()) formatValue(maxD) else NO_VALUE)
            col is ColumnValues.Binary -> NO_VALUE to NO_VALUE
            else -> minL.toString() to maxL.toString()
        }
        val firstText = if (first < 0) NO_VALUE else format(col, first)
        val lastText = if (last < 0) NO_VALUE else format(col, last)
        val bits = bitfields?.takeIf { allBits && held.isNotEmpty() }?.let { setBitsOver(held, it) }
        return ColumnSummary(name, type, timestampUnit, col.size, col.nullCount, minText, maxText, firstText, lastText, statsMin, statsMax, bits)
    }

    /** The declared bit fields of each column of [pf], from the board template its footer names. Empty when none resolves. */
    private fun bitfields(pf: ParquetFile, templates: FileTemplates): Map<String, List<BitField>> =
        templates.of(pf.metadata.keyValueMetadata).template?.datastreams.orEmpty().filter { it.bitfields.isNotEmpty() }.associate { it.name to it.bitfields }

    private fun unitLabel(unit: ParquetLogicalType.TimeUnit): String = when (unit) {
        ParquetLogicalType.TimeUnit.MILLIS -> "ms"
        ParquetLogicalType.TimeUnit.MICROS -> "us"
        ParquetLogicalType.TimeUnit.NANOS -> "ns"
        ParquetLogicalType.TimeUnit.UNKNOWN -> "?"
    }

    /** The names of the WKB geometry columns of [pf], native GEOMETRY or named by a `geo` key. */
    private fun geometryNames(pf: ParquetFile): Set<String> = pf.geometryColumns.mapTo(HashSet()) { it.name }

    /**
     * A WKB cell as a reader sees it. A point is `lon … lat …` to five decimals, about a metre, which is
     * the H3 cell centre the file already holds. Any other geometry shows its type, and bytes that are
     * not WKB show their size. Shown on screen only, never logged.
     */
    internal fun formatGeometry(col: ColumnValues, i: Int): String {
        if (col !is ColumnValues.Binary) return formatCell(col, i)
        val g = try {
            Wkb.decode(col.data, col.offsets[i], col.length(i))
        } catch (_: ParquetFormatException) {
            return "${col.length(i)} B"
        }
        return when {
            g.isEmpty -> "${g.typeName} empty"
            g is Geometry.Point -> "lon ${formatFixed(g.x, COORD_DECIMALS)} lat ${formatFixed(g.y, COORD_DECIMALS)}"
            else -> g.typeName
        }
    }

    private const val COORD_DECIMALS = 5

    private fun formatCell(col: ColumnValues, i: Int): String = when (col) {
        is ColumnValues.Float32 -> formatValue(col.values[i].toDouble())
        is ColumnValues.Float64 -> formatValue(col.values[i])
        is ColumnValues.Int32 -> col.values[i].toString()
        is ColumnValues.Int64 -> col.values[i].toString()
        is ColumnValues.Binary -> if (col.length(i) <= 64) col.string(i) ?: "" else "${col.length(i)} B"
    }
}

/**
 * Loads one file's metrics on [ioDispatcher], off the main thread on the phones. A browser has one thread, so
 * [FileInspector] stops between columns there and the page stays alive. Android wraps it in a ViewModel, iOS holds it in AppRoot.
 */
class FileMetricsController(
    private val scope: CoroutineScope,
    private val store: ArchiveStore,
    private val io: CoroutineDispatcher = ioDispatcher,
    /** Names the status bits of a file from its board template, the served ones and then the bundled ones. */
    private val templates: FileTemplates = FileTemplates.SERVED,
) {
    private val _state = MutableStateFlow<FileMetricsState>(FileMetricsState.Loading)
    val state: StateFlow<FileMetricsState> = _state.asStateFlow()

    private val _rows = MutableStateFlow<RowsState>(RowsState.Idle)

    /** The page of rows last asked for with [page]. */
    val rows: StateFlow<RowsState> = _rows.asStateFlow()
    private var loaded: Pair<String, String>? = null
    private var loading: Job? = null
    private var paging: Job? = null

    /** Describes the file [name] of [thing]. A newer file replaces one still being read. */
    fun load(thing: String, name: String) {
        if (loaded == thing to name) return
        loaded = thing to name
        _state.value = FileMetricsState.Loading
        loading?.cancel()
        paging?.cancel()
        _rows.value = RowsState.Idle
        loading = scope.launch {
            _state.value = withContext(io) { FileInspector.describe(store, thing, name, templates) }
        }
    }

    /** Reads the page of rows starting at row [from] of the loaded file. A newer request replaces an older one. */
    fun page(from: Long) {
        val (thing, name) = loaded ?: return
        paging?.cancel()
        _rows.value = RowsState.Loading
        paging = scope.launch {
            val page = withContext(io) { FileInspector.page(store, thing, name, from, templates = templates) }
            _rows.value = page?.let(RowsState::Shown) ?: RowsState.Unavailable(from)
        }
    }
}
