package space.opensensor.publicfeed

import kotlinx.datetime.LocalDate
import kotlinx.serialization.Serializable
import kotlinx.serialization.Transient
import kotlinx.serialization.json.Json
import space.opensensor.data.history.parquet.RangeSource
import space.opensensor.model.Scale

/** The averaging window of a cells file. Public values are hourly means, never "now". */
enum class FeedWindow(val key: String) {
    LAST_HOUR("1h"),
    DAY("24h"),
    WEEK("7d"),
    ;

    fun next(): FeedWindow = entries[(ordinal + 1) % entries.size]
}

/**
 * One `date=`/`hour=` partition of the feed, the newest complete hour. [generation] is the manifest
 * `generation` of a feed that republishes files in place under the same date, null otherwise. A
 * republish is a new partition, so what was read from the old files is read again.
 */
@Serializable
data class FeedPartition(val date: String, val hour: Int, val generation: String? = null)

/**
 * The answer of [PublicFeed.snapshot]. [partition] as [PublicFeed.latest] gives it. [cachedAtEpochMs]
 * is null when the index was read from the network now, else when the kept copy was read, so the map
 * says "cached" with its age.
 */
data class FeedSnapshot(val partition: FeedPartition?, val cachedAtEpochMs: Long? = null)

/**
 * One property from the dictionary named in the file's key value metadata. [label] is the discover
 * Collection's column title when it has one ([DiscoverCollection.describe]). [scale] is the scale
 * the Collection gives the property, null for the neutral ramp. [property] is the `opensensor:property`
 * URI the Collection ties it to, for its registry label. Neither is ever read from the file.
 */
@Serializable
data class FeedProperty(
    val id: String,
    val label: String,
    val unit: String,
    val category: String,
    val precision: Double? = null,
    @Transient val scale: Scale? = null,
    @Transient val property: String? = null,
)

@Serializable
internal data class FeedDictionary(val version: Int = 1, val properties: List<FeedProperty> = emptyList())

/** Statistics of one property in one cell. Null fields stay null, never zero. */
data class CellStat(val n: Int?, val mean: Double?, val min: Double?, val max: Double?)

/** One published cell, or one day of a cell in a daily file (then [date] is set). */
data class CellRow(
    val h3: Long,
    /**
     * Things or devices behind the row. 3 or more for opensensor cells (the publisher applies the
     * crowd rule), 1 or more for public licensed things such as OpenAQ, which carry no crowd rule.
     */
    val devices: Int,
    /**
     * End of the newest hour that holds a value, epoch milliseconds UTC. For a daily row, and for a
     * cell folded from daily rows, the UTC midnight after the newest day used.
     */
    val updatedEpochMs: Long,
    val stats: Map<String, CellStat>,
    /** The thing local day of a daily file row, null for an hourly cells file and for a folded cell. */
    val date: LocalDate? = null,
    /**
     * For a cell folded from daily rows, whose properties can be measured on different days. Per
     * property last measured before the newest day used, the UTC midnight after its own newest day.
     * A property not listed is dated by [updatedEpochMs]. Empty for other rows.
     */
    val updatedByProperty: Map<String, Long> = emptyMap(),
) {
    fun mean(property: String): Double? = stats[property]?.mean

    /**
     * When [property] was last measured, so an old reading is never dated by a newer one of another
     * property. The row's [updatedEpochMs] when no property date is known.
     */
    fun updatedEpochMs(property: String?): Long = property?.let { updatedByProperty[it] } ?: updatedEpochMs
}

/** The facts of one cells file the screen needs. */
data class CellsFileInfo(
    val window: String?,
    val h3Res: Int?,
    val properties: List<FeedProperty>,
)

/** Rows read from one cells file, plus how much of it was read. */
data class CellsTable(
    val info: CellsFileInfo,
    val rows: List<CellRow>,
    val rowGroupsRead: Int,
    val rowGroupsTotal: Int,
    /** Data pages decoded, of the pages in the row groups that were read. */
    val pagesRead: Int = 0,
    val pagesTotal: Int = 0,
) {
    companion object {
        val EMPTY = CellsTable(CellsFileInfo(window = null, h3Res = null, properties = emptyList()), emptyList(), 0, 0)
    }
}

/**
 * The narrow Parquet port of the feed. One cells file in, matching rows out. [ParquetFeedReader]
 * implements it in common code over the portable `:core:parquet` reader, whatever the byte source.
 */
interface FeedReader {
    /** False when this platform cannot read Parquet. */
    val available: Boolean get() = true

    /**
     * Rows whose `h3_index` falls in [ranges] (all rows when null). Row groups and pages whose
     * `h3_index` statistics miss every range are skipped without fetching them. Closes [source].
     */
    suspend fun readCells(source: RangeSource, ranges: List<LongRange>?): CellsTable
}

/** The public feed port, real readings only. [OpenAqAggregatesFeed] implements it. The app ships no made up feed. */
interface PublicFeed {
    /**
     * True when each row is a daily mean dated by its day, not an hourly one. Its freshness is then
     * read against the partition date ([CellFreshness.isStaleDaily]), never against the clock.
     */
    val isDaily: Boolean get() = false

    /** The windows this feed can answer, in [FeedWindow] order. Every window unless a feed says less. */
    val windows: List<FeedWindow> get() = FeedWindow.entries

    /** False when this platform cannot read the feed at all yet. */
    val available: Boolean

    /** The newest complete partition, or null when nothing is published. */
    suspend fun latest(): FeedPartition?

    /**
     * [latest] with where it came from. A feed that keeps its last index answers it with
     * [FeedSnapshot.cachedAtEpochMs] when the network fails, so a cold offline start still shows the
     * last cells it read. Other feeds answer [latest] as read now.
     */
    suspend fun snapshot(): FeedSnapshot = FeedSnapshot(latest())

    /**
     * True only for a feed whose cells fold in the files owners chose to share from this app. A cell
     * of such a feed can include an own sensor once it uploaded. OpenAQ never does.
     */
    val foldsSharedSensors: Boolean get() = false

    suspend fun cells(partition: FeedPartition, window: FeedWindow, res: Int, ranges: List<LongRange>?): CellsTable

    /**
     * Every cell of [partition] at [res] when an earlier [cells] left them in memory, else null. It
     * never makes a request, so a caller may ask at any time.
     */
    suspend fun heldCells(partition: FeedPartition, window: FeedWindow, res: Int): List<CellRow>? = null

    /**
     * The resolution to read for a zoom that asks for [res]. [res] itself unless the feed lists only
     * some resolutions, then the nearest listed one. Read after [latest].
     */
    suspend fun resolutionFor(res: Int): Int = res
}

/** How the feed's JSON is read, the index files and the property dictionary. */
internal object FeedJson {
    val json = Json { ignoreUnknownKeys = true }

    /** Parses the `dictionary` key value metadata. A missing or broken dictionary yields no properties. */
    fun parseDictionary(text: String?): List<FeedProperty> =
        text?.let { runCatching { json.decodeFromString<FeedDictionary>(it).properties }.getOrNull() }.orEmpty()
}
