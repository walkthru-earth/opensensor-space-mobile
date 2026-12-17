package space.opensensor.stac

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.add
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonArray
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.history.UtcColumns
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.protocol.Sha256
import space.opensensor.data.protocol.toHex
import space.opensensor.model.BoardTemplate
import space.opensensor.model.FileChecksum
import space.opensensor.publicfeed.H3Grid
import space.opensensor.publicfeed.H3Index
import space.opensensor.publicfeed.LatLng
import space.opensensor.publicfeed.platformH3Grid
import kotlin.math.min

/** What [FileItems.build] returns, an Item or the reason a file gets none. */
sealed interface FileItemResult {
    /** The Item [json] for the device file, to store at [sidecarPath] beside it. */
    data class Item(val id: String, val sidecarPath: String, val json: String) : FileItemResult

    /** The file gets no Item. Each reason is a file the public catalog must not list. */
    sealed interface NoItem : FileItemResult

    /** Not a dated `data_HHMM_` file. Unsynced files and app files are never published. */
    data object NotDatedFile : NoItem

    /** No `opensensor` footer, or a Thing id that is not a UUID. A parsed footer always has a Thing id. */
    data object NoThingId : NoItem

    /** A footer built without a mobility. A parsed footer always has one. */
    data object NoMobility : NoItem

    /**
     * The footer `file.purpose` is [purpose], not `telemetry`, such as a `codec-comparison-duplicate-rows`
     * benchmark copy that repeats rows of a telemetry file. Only telemetry is published. Null when a
     * built footer has none.
     */
    data class NotTelemetry(val purpose: String?) : NoItem

    /** The file holds no rows. */
    data object NoRows : NoItem

    /** A row has no UTC time, so the file is not anchored to the calendar. */
    data object NoUtcAnchor : NoItem

    /**
     * The footer names no rotation window, or one the profile does not allow. It allows 600, 900, 1800
     * and 3600 seconds ([OpenSensorFooter.ROTATION_WINDOWS_S]), so the file's window cannot be placed.
     * opensensor-space-firmware before 2a467cd (2026-11-19) could write a sidecar for such a file. It
     * stays in the local archive and is never published.
     */
    data object NoRotationWindow : NoItem

    /**
     * The `HHMM` of the file name, [named], is not the UTC start of the rotation window that holds the
     * first row, [window]. The board names its files after that window, so the name and the rows disagree.
     * opensensor-space-firmware before 2a467cd (2026-11-19) could write a sidecar for such a file. It
     * stays in the local archive and is never published.
     */
    data class WindowMismatch(val named: String, val window: String) : NoItem

    /** No row carries an H3 cell. See [FileItems.ITEM_NEEDS_LOCATION]. */
    data object NoLocation : NoItem

    /**
     * A located row whose cell is at resolution [res], not the published one. A publisher never
     * coarsens, so such a file is not published rather than given a cell its rows do not name.
     */
    data class WrongResolution(val res: Int) : NoItem

    /** A located row whose `h3_cell_id`, [hex], is not a valid H3 cell, so no polygon can be drawn. */
    data class InvalidCell(val hex: String) : NoItem

    /** A fixed Thing whose rows name more than one cell, which the profile cannot describe. */
    data class FixedThingMoved(val cells: Int) : NoItem

    /** This platform has no H3 library, so no cell polygon can be drawn. */
    data object NoH3 : NoItem
}

/**
 * The two File Item forms under the stac-opensensor v0.1.0 URLs, "File Item forms" in PROFILE.md at
 * stac-opensensor dbcc4a41, which calls I1 the earlier form and I2 the current one. The Item's own
 * `parent` link names its form, [parentHref]. Both have the same `root` and `collection` links and the
 * same `stac_extensions`, and a file gets an Item in one form exactly when it gets one in the other.
 */
enum class ItemForm(val parentHref: String) {
    /**
     * I1. `parent` is the Thing Collection, `../../../collection.json`, and the data asset has no title
     * or description. `scripts/canonical.mjs` builds identical Item bytes at stac-opensensor main
     * commits 83787768, e9981360 and 204365f9.
     */
    I1_COLLECTION_PARENT("../../../collection.json"),

    /**
     * I2. `parent` is the month Catalog, `../catalog.json`, and the data asset carries
     * [FileItems.DATA_TITLE] and [FileItems.DATA_DESCRIPTION] after `roles`, as `scripts/canonical.mjs`
     * builds it at stac-opensensor commit dbcc4a41. The phone's own Items use it.
     */
    I2_CATALOG_PARENT("../catalog.json"),
    ;

    companion object {
        /** The form whose `parent` link is [href], or null when [href] names neither. */
        fun ofParent(href: String?): ItemForm? = entries.firstOrNull { it.parentHref == href }
    }
}

/**
 * The STAC File Item of a synced device file, in the canonical form of the stac-opensensor v0.1.0
 * profile, in one of the two [ItemForm]s. The board writes this Item as a sidecar beside its file, and
 * the phone is its transport and validator. An Item built here must equal the board's Item as JSON
 * values. Once upload exists, the phone uploads the board's sidecar `.json` together with its `.parquet`.
 * The [FileItemResult.NoItem] reasons follow `scripts/canonical.mjs` at 204365f9 and dbcc4a41, which
 * refuse a rotation outside 600, 900, 1800 and 3600 s and a file name `HHMM` that is not the window of
 * the earliest row since stac-opensensor 5fffd2a.
 * Pure. It reads the verified file bytes and never uploads, writes or logs.
 *
 * The geometry is H3 cells only, never a device position. A fixed Thing gets its one cell polygon
 * and `grid:code`. A moving Thing gets the union of the cells its rows visited, a Polygon or a
 * MultiPolygon, and does not list Grid. Every cell is at the published resolution, and a file with
 * any other cell gets no Item, because a publisher never coarsens.
 */
object FileItems {
    /**
     * Bridge open question 41. True means a file whose rows carry no H3 cell gets no Item, so the
     * public catalog only lists located files. This is the one place that rule lives.
     */
    const val ITEM_NEEDS_LOCATION = true

    const val STAC_VERSION = "1.1.0"
    const val GRID_EXTENSION = "https://stac-extensions.github.io/grid/v1.1.0/schema.json"

    /** Where every stac-opensensor schema and profile URL starts, of any version. */
    const val OPENSENSOR_BASE = "https://walkthru-earth.github.io/stac-opensensor/"

    /** The v0.1.0 extension schema and profile, the only stac-opensensor URLs a File Item lists. */
    const val OPENSENSOR_SCHEMA = "${OPENSENSOR_BASE}v0.1.0/schema.json"
    const val OPENSENSOR_PROFILE = "${OPENSENSOR_BASE}v0.1.0/profile.json"

    /** Every extension a File Item can list, in the profile's order. A moving Item leaves out [GRID_EXTENSION]. */
    val EXTENSIONS = listOf(
        "https://stac-extensions.github.io/table/v1.3.0/schema.json",
        "https://stac-extensions.github.io/file/v2.1.0/schema.json",
        GRID_EXTENSION,
        "https://stac-extensions.github.io/anonymized-location/v1.0.0/schema.json",
        OPENSENSOR_SCHEMA,
        OPENSENSOR_PROFILE,
    )

    /** The `root` and `collection` links of every Item, either form. */
    const val ROOT_HREF = "../../../../catalog.json"
    const val COLLECTION_HREF = "../../../collection.json"

    /** The data asset title and description of an [ItemForm.I2_CATALOG_PARENT] Item, the same for every file. */
    const val DATA_TITLE = "Parquet data file"
    const val DATA_DESCRIPTION = "One rotation window of the Thing samples, one row per sample, with a native GEOMETRY point column."

    /**
     * `anon:size` of every Item, fixed or moving. Twice the mean H3 edge at resolution 8 in degrees,
     * 2 × 0.5314 km ÷ 111.32 km = 0.00955, rounded up as the profile says.
     */
    const val ANON_SIZE = 0.01

    const val H3_CELL_COLUMN = "h3_cell_id"

    /** The footer `file.purpose` of the only files that get an Item. */
    const val TELEMETRY = "telemetry"
    const val PARQUET_MEDIA_TYPE = "application/vnd.apache.parquet"
    const val FIXED_WARNING = "The geometry is the H3 cell chosen by the owner, not the device position."
    const val MOVING_WARNING = "The geometry is the H3 cells the device visited, not its track."

    /** A dated board file, `data_HHMM_<boot>_<first>-<last>-<attempt>.parquet`, the profile's file name. */
    private val DATED_FILE = Regex("^data_[0-9]{4}_[0-9a-f]{32}_[0-9]+-[0-9]+-[0-9]+\\.parquet$")
    private val UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")
    private const val NS_PER_S = 1_000_000_000L
    private const val NS_PER_US = 1_000L
    private const val HASH_CHUNK = 64 * 1024
    private const val DATE_PREFIX = "data_"

    /**
     * The Item of the device file [fileName], whose verified bytes [reader] holds, with its parsed
     * [footer] and the [template] of the board that wrote it. Its data href is `./<fileName>`, relative
     * to the sidecar beside the file, so the Item stays valid in any bucket or mirror.
     * Every located row must name a cell at exactly [publishedRes], the precision of the publish
     * policy (`PublishGate` in `:core:thing`). Any other cell gives [FileItemResult.WrongResolution],
     * so the Item only names cells the file itself holds and equals the one the board wrote.
     * [publishedRes] has no default, so every caller states the precision it publishes.
     * [form] sets the `parent` link and whether the data asset has a title and description, nothing
     * else. It has no default either, so every caller states which form it builds.
     */
    fun build(
        fileName: String,
        reader: ByteReader,
        footer: OpenSensorFooter?,
        template: BoardTemplate,
        publishedRes: Int,
        form: ItemForm,
        h3: H3Grid = platformH3Grid(),
    ): FileItemResult {
        require(publishedRes in 0..H3Index.MAX_RES) { "publishedRes $publishedRes is not an H3 resolution" }
        if (!DATED_FILE.matches(fileName)) return FileItemResult.NotDatedFile
        if (footer == null) return FileItemResult.NoThingId
        val thing = footer.thingId?.takeIf { UUID.matches(it) } ?: return FileItemResult.NoThingId
        val mobility = footer.mobility ?: return FileItemResult.NoMobility
        // Right after the Thing and mobility, before the rows, as `scripts/canonical.mjs` checks it.
        val rotationS = footer.rotationIntervalS?.takeIf { it in OpenSensorFooter.ROTATION_WINDOWS_S }
            ?: return FileItemResult.NoRotationWindow
        if (footer.purpose != TELEMETRY) return FileItemResult.NotTelemetry(footer.purpose)
        val file = ParquetFile.open(reader, fileName)
        val rows = file.numRows.toInt()
        if (rows == 0) return FileItemResult.NoRows
        val times = UtcColumns.readEventNs(file) ?: return FileItemResult.NoUtcAnchor
        if (times.nullCount > 0) return FileItemResult.NoUtcAnchor
        val startNs = times.values.min()
        val endNs = times.values.max()

        // The cells, then the window, in the order of `scripts/canonical.mjs`, so a file with both
        // faults gives the reason the reference gives.
        val cells = visitedCells(file)
        if (cells.isEmpty() && ITEM_NEEDS_LOCATION) return FileItemResult.NoLocation
        if (cells.isNotEmpty() && !h3.available) return FileItemResult.NoH3
        // Cell by cell in sorted order, as the reference does. A corrupt cell is a reason, not a throw
        // out of the H3 binding.
        for (cell in cells) {
            if (!h3.isValidCell(cell)) return FileItemResult.InvalidCell(H3Index.toHex(cell))
            val res = H3Index.resolution(cell)
            if (res != publishedRes) return FileItemResult.WrongResolution(res)
        }
        val fixed = mobility == OpenSensorFooter.Mobility.FIXED
        if (fixed && cells.size > 1) return FileItemResult.FixedThingMoved(cells.size)
        // HHMM names the window that holds the earliest row, as in `scripts/canonical.mjs`.
        val windowS = windowStart(startNs, rotationS)
        val named = fileName.substring(DATE_PREFIX.length, DATE_PREFIX.length + 4)
        val window = hhmm(windowS)
        if (named != window) return FileItemResult.WindowMismatch(named, window)
        val geometry: Geometry? = if (cells.isEmpty()) null else Geometry.of(cells, h3)

        val id = fileName.removeSuffix(".parquet")
        val json = buildJsonObject {
            put("type", "Feature")
            put("stac_version", STAC_VERSION)
            putJsonArray("stac_extensions") { EXTENSIONS.filter { fixed || it != GRID_EXTENSION }.forEach { add(it) } }
            put("id", id)
            put("collection", thing)
            put("geometry", geometry?.geoJson() ?: JsonNull)
            if (geometry != null) put("bbox", geometry.bbox())
            putJsonObject("properties") {
                put("datetime", JsonNull)
                put("start_datetime", rfc3339(startNs))
                put("end_datetime", rfc3339(endNs))
                put("opensensor:mobility", mobility.wire)
                footer.sampleIntervalMs?.let { put("opensensor:sample_interval_s", jsonNumber(it / 1000.0)) }
                if (geometry != null) {
                    if (fixed) put("grid:code", "H3-${H3Index.toHex(cells.single())}")
                    put("anon:size", ANON_SIZE)
                    put("anon:warning", if (fixed) FIXED_WARNING else MOVING_WARNING)
                }
            }
            putJsonArray("links") {
                link("root", ROOT_HREF)
                link("parent", form.parentHref)
                link("collection", COLLECTION_HREF)
            }
            putJsonObject("assets") {
                putJsonObject("data") {
                    put("href", "./$fileName")
                    put("type", PARQUET_MEDIA_TYPE)
                    putJsonArray("roles") { add("data") }
                    if (form == ItemForm.I2_CATALOG_PARENT) {
                        put("title", DATA_TITLE)
                        put("description", DATA_DESCRIPTION)
                    }
                    put("file:size", reader.size)
                    put("file:checksum", FileChecksum.multihash(sha256Hex(reader)))
                    put("table:row_count", rows)
                    ColumnStatistics.of(file, template).takeIf { it.isNotEmpty() }?.let { put("table:columns", it) }
                }
            }
        }
        return FileItemResult.Item(id, sidecarPath(thing, windowS, id), json.toString())
    }

    /**
     * The UTC start, in seconds, of the rotation window of [rotationS] seconds that holds the row at
     * [ns], floor(seconds ÷ window) × window as the firmware logger computes it. The file name `HHMM`
     * and the partition date come from it. `scripts/canonical.mjs` uses the truncating JS `%` and this
     * floors, so they differ only before 1970.
     */
    fun windowStart(ns: Long, rotationS: Long): Long {
        val seconds = ns.floorDiv(NS_PER_S)
        return seconds - seconds.mod(rotationS)
    }

    /** Where the Item of file [id] sits, beside the file: `thing=<uuid>/year=YYYY/month=MM/day=DD/<id>.json`. */
    fun sidecarPath(thing: String, windowS: Long, id: String): String = "${partition(thing, windowS)}/$id.json"

    /** The Hive partition of a file whose rotation window starts at [windowS], by the window's UTC date. */
    fun partition(thing: String, windowS: Long): String {
        val (y, m, d) = civil(windowS.floorDiv(86_400L))
        return "thing=$thing/year=$y/month=${pad2(m)}/day=${pad2(d)}"
    }

    /** `HHMM` of the UTC time [seconds], as a board file name carries it. */
    private fun hhmm(seconds: Long): String {
        val ofDay = seconds.mod(86_400L)
        return pad2((ofDay / 3600).toInt()) + pad2((ofDay / 60 % 60).toInt())
    }

    /** The distinct H3 cells of the located rows, sorted by their 15 character hex as the profile asks. */
    private fun visitedCells(file: ParquetFile): List<Long> {
        val leaf = file.metadata.leaf(H3_CELL_COLUMN) ?: return emptyList()
        if (leaf.type != ParquetType.INT64) return emptyList()
        val column = file.readColumn(leaf) as? ColumnValues.Int64 ?: return emptyList()
        val seen = LinkedHashSet<Long>()
        for (i in 0 until column.size) {
            if (column.isNull(i)) continue
            val cell = column.values[i]
            if (cell != 0L) seen += cell
        }
        return seen.sortedBy(H3Index::toHex)
    }

    private fun sha256Hex(reader: ByteReader): String {
        val hash = Sha256()
        var offset = 0L
        while (offset < reader.size) {
            val n = min(HASH_CHUNK.toLong(), reader.size - offset).toInt()
            hash.update(reader.read(offset, n), 0, n)
            offset += n
        }
        return hash.digest().toHex()
    }

    private fun kotlinx.serialization.json.JsonArrayBuilder.link(rel: String, href: String) = addJsonObject {
        put("rel", rel)
        put("href", href)
        put("type", "application/json")
    }

    /**
     * RFC 3339 UTC with `Z`. Whole seconds have no fraction, otherwise the microseconds with trailing
     * zeros removed, as the canonical form asks. Rows carry microseconds, so nothing finer is lost.
     */
    internal fun rfc3339(ns: Long): String {
        val seconds = ns.floorDiv(NS_PER_S)
        val micros = ns.mod(NS_PER_S) / NS_PER_US
        val days = seconds.floorDiv(86_400L)
        val secOfDay = seconds.mod(86_400L)
        val (y, m, d) = civil(days)
        val base = "${y.toString().padStart(4, '0')}-${pad2(m)}-${pad2(d)}T" +
            "${pad2((secOfDay / 3600).toInt())}:${pad2((secOfDay / 60 % 60).toInt())}:${pad2((secOfDay % 60).toInt())}"
        val fraction = if (micros == 0L) "" else "." + micros.toString().padStart(6, '0').trimEnd('0')
        return "${base}${fraction}Z"
    }

    private fun pad2(v: Int): String = v.toString().padStart(2, '0')

    /** Year, month and day of [days] since 1970-01-01, the proleptic Gregorian calendar. */
    private fun civil(days: Long): Triple<Int, Int, Int> {
        val z = days + 719_468
        val era = z.floorDiv(146_097L)
        val doe = z - era * 146_097
        val yoe = (doe - doe / 1460 + doe / 36_524 - doe / 146_096) / 365
        val doy = doe - (365 * yoe + yoe / 4 - yoe / 100)
        val mp = (5 * doy + 2) / 153
        val d = (doy - (153 * mp + 2) / 5 + 1).toInt()
        val m = (if (mp < 10) mp + 3 else mp - 9).toInt()
        val y = (yoe + era * 400 + if (m <= 2) 1 else 0).toInt()
        return Triple(y, m, d)
    }
}

/**
 * An Item geometry built from H3 cells, polygons of closed rings in degrees. Every writer builds it
 * the same way, so a regenerated Item equals the board's. The sorted cells go through H3
 * `cellsToMultiPolygon`, each ring is closed on its first vertex, and one polygon is a Polygon while
 * more are a MultiPolygon. A fixed Thing follows the same steps with its one cell.
 */
internal class Geometry private constructor(
    /** Polygons, each its outer ring then its holes, every ring closed. */
    private val polygons: List<List<List<LatLng>>>,
) {
    fun geoJson(): JsonObject = buildJsonObject {
        if (polygons.size == 1) {
            put("type", "Polygon")
            put("coordinates", rings(polygons.single()))
        } else {
            put("type", "MultiPolygon")
            put("coordinates", JsonArray(polygons.map(::rings)))
        }
    }

    fun bbox(): JsonArray {
        val points = polygons.flatten().flatten()
        return buildJsonArray {
            add(points.minOf { it.lng })
            add(points.minOf { it.lat })
            add(points.maxOf { it.lng })
            add(points.maxOf { it.lat })
        }
    }

    private fun rings(polygon: List<List<LatLng>>): JsonArray = buildJsonArray {
        polygon.forEach { ring ->
            addJsonArray { ring.forEach { p -> addJsonArray { add(p.lng); add(p.lat) } } }
        }
    }

    companion object {
        /**
         * The geometry of [cells], already sorted, valid and all at one resolution. The polygons keep
         * the order H3 returns, as `scripts/canonical.mjs` does. Polygons of equal area may come back
         * in another order from another H3 build, a known spec issue (stac-opensensor #12, item N1).
         * A MultiPolygon that differs from the board's only in its order points there, not at the phone.
         */
        fun of(cells: List<Long>, h3: H3Grid): Geometry =
            Geometry(h3.cellsToMultiPolygon(cells).map { polygon -> polygon.map(::close) })

        private fun close(ring: List<LatLng>): List<LatLng> = if (ring.first() == ring.last()) ring else ring + ring.first()
    }
}
