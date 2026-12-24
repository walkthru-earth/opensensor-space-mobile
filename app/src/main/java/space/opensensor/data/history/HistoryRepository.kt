package space.opensensor.data.history

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.withContext
import space.opensensor.data.archive.FileArchiveStore
import space.opensensor.data.archive.RoomArchiveIndex
import space.opensensor.data.archive.RoomHistoryTiers
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetFormatException
import space.opensensor.data.local.database.ArchivedFile
import space.opensensor.data.local.database.ArchivedFileDao
import space.opensensor.data.local.database.MetricBucketDao
import space.opensensor.data.sync.FileArchive
import space.opensensor.model.BoardTemplate
import space.opensensor.storage.DatabaseGate
import javax.inject.Inject
import javax.inject.Singleton

/**
 * Android's History source: the shared [HistorySeriesReader] over Room (`archived_file`,
 * `metric_bucket`) and the files in `filesDir`. Week, Month and Year read the tiers, Day the current
 * derived day files ([DerivedDayReader]) and the raw rows of the other days.
 * Reactive and read only. [fileSummaries] serves the Android Files screen.
 */
@Singleton
class HistoryRepository internal constructor(
    private val archive: FileArchive,
    archivedFileDao: ArchivedFileDao,
    bucketDao: MetricBucketDao,
    derived: DerivedDayFiles,
    /** Coverage counts only the elapsed part of a window holding now. Tests pin it. */
    nowEpochS: () -> Long,
    /** Resolves each file's board template from its footer. Tests read old fixtures through their own. */
    private val templates: FileTemplates = FileTemplates.SERVED,
    gate: DatabaseGate? = null,
) {
    @Inject constructor(archive: FileArchive, archivedFileDao: ArchivedFileDao, bucketDao: MetricBucketDao, derived: DerivedDayFiles, gate: DatabaseGate) :
        this(archive, archivedFileDao, bucketDao, derived, { System.currentTimeMillis() / 1_000 }, gate = gate)

    val index = RoomArchiveIndex(archivedFileDao)
    val store = FileArchiveStore(archive, Dispatchers.IO)
    val tiers: HistoryTiers = RoomHistoryTiers(bucketDao)
    val reader = HistorySeriesReader(store, index, tiers, Dispatchers.IO, derived, nowEpochS = nowEpochS, templates = templates, gate = gate)

    /** The rows' own cells, for the track of a History window. */
    val tracks = CellTrackReader(store, index, Dispatchers.IO, gate)

    fun observe(thing: String, metric: MetricSpec, range: HistoryRange, window: HistoryWindow): Flow<HistorySeries> =
        reader.observe(thing, metric, range, window)

    /** Today card, the same exact local-day bounds from hourly tiers plus raw boundary rows. */
    fun observeHourlyDay(thing: String, metric: MetricSpec, window: HistoryWindow): Flow<HistorySeries> =
        reader.observeHourlyDay(thing, metric, window)

    /**
     * "Chart by file", one [FileSummary] per archived telemetry file of [thing], oldest first. Timed
     * files by their first row, then the untimed ones by name. Reads every file
     * once (about 40 KB each, footer and a few columns). Files are immutable, so the result is cached
     * by `(thing, name, crc32)` for the life of the process, as long as the file's board template and the
     * metrics it is read with stay the same.
     */
    suspend fun fileSummaries(thing: String, files: List<ArchivedFile>): List<FileSummary> = withContext(Dispatchers.IO) {
        val telemetry = files.filter { it.isIndexed && (it.purpose == null || it.purpose == "telemetry") }
        val ordered = telemetry.sortedWith(compareBy<ArchivedFile> { it.timelineFirstNs == null }.thenBy { it.timelineFirstNs ?: 0L }.thenBy { it.name })
        val metrics = templates.metrics
        ordered.mapNotNull { f ->
            val key = Triple(f.thing, f.name, f.crc32)
            val template = templates.template(f.dictionarySha256, f.templateSha256)
            synchronized(summaryCache) { summaryCache[key] }?.takeIf { it.template == template && it.metrics == metrics }?.let { return@mapNotNull it.summary }
            val file = archive.fileFor(f.thing, f.name)
            if (!file.isFile) return@mapNotNull null
            try {
                ParquetFile.open(file).use { FileSummary.of(f.name, it, FileTemplates { _, _ -> template }, metrics) }
                    .also { synchronized(summaryCache) { summaryCache[key] = CachedSummary(template, metrics, it) } }
            } catch (e: ParquetFormatException) {
                null
            }
        }
    }

    /** A [summary] with what it was read by. An immutable file still reads otherwise under another [template] or more [metrics]. */
    private class CachedSummary(val template: BoardTemplate?, val metrics: List<MetricSpec>, val summary: FileSummary)

    private val summaryCache = HashMap<Triple<String, String, Long>, CachedSummary>()

    companion object {
        /** Above this many rows the day view bins to minutes. */
        const val RAW_POINT_CAP = HistorySeriesReader.RAW_POINT_CAP
    }
}
