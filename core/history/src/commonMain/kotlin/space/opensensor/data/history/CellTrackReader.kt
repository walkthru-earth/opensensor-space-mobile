package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.flowOn
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.storage.DatabaseGate

/**
 * Reads a Thing's [CellTrack] from the verified files on this phone (#263). Each row gives its own
 * `h3_cell_id` and `location_source`. A file without those columns gives rows with no fix, and a row
 * with no UTC time is left out. Pure reads, nothing here writes to the archive or the index.
 */
class CellTrackReader(
    private val store: ArchiveStore,
    private val index: ArchiveIndex,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    /** Reads inside a flow restart after a failed database opens again. Null reads without it. */
    private val gate: DatabaseGate? = null,
) {
    /**
     * The track of the rows in `[fromNs, toNs)`, from the days History has. A file that cannot be read costs only its own
     * rows. A day with too many rows ([DayLimits]) gives none, told from all files of its UTC day, and neither
     * do the days between the two ends of a file that is too long ([ThingDays.daysOf]).
     */
    suspend fun read(thing: String, fromNs: Long, toNs: Long): CellTrack {
        if (toNs <= fromNs) return CellTrack.EMPTY
        val rows = ArrayList<TrackRow>()
        val firstDay = ThingDays.dayOf(fromNs)
        val lastDay = ThingDays.dayOf(toNs - 1)
        val files = index.timeline(thing, ThingDays.startOf(firstDay), ThingDays.startOf(lastDay + 1))
        val refused = ThingDays.sourcesByDay(files) { it }.filterValues(DayLimits::tooManyRows).keys
        for (f in files) {
            if (!f.onTimeline(fromNs, toNs)) continue
            val days = ThingDays.daysOf(f.timelineFirstNs!!, f.timelineLastNs!!).filterTo(HashSet()) { it in firstDay..lastDay && it !in refused }
            if (days.isEmpty()) continue
            // A superseded read (mapLatest) stops between files instead of reading to the end.
            currentCoroutineContext().ensureActive()
            readFile(f, fromNs, toNs, days, rows)
        }
        return CellTrack.of(rows)
    }

    /**
     * The track of the last [spanNs] before [nowNs], read again when the Thing's timeline changes (a
     * synced or indexed file) and every [tickMs], so old rows leave the window with no new file. A
     * [tickMs] of 0 or less reads again only on a timeline change.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observe(thing: String, spanNs: Long, tickMs: Long = TICK_MS, nowNs: () -> Long): Flow<CellTrack> {
        val files = indexedFiles(thing)
        val ticks = if (tickMs > 0) {
            flow {
                while (true) {
                    emit(Unit)
                    delay(tickMs)
                }
            }
        } else {
            flowOf(Unit)
        }
        return combine(files, ticks) { _, _ -> }
            .mapLatest {
                val to = nowNs()
                read(thing, to - spanNs, to)
            }
            .distinctUntilChanged()
            .flowOn(io)
            .guarded()
    }

    /**
     * The track of the rows in the fixed window `[fromNs, toNs)`, such as a History day, read again
     * when the Thing's timeline changes.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun observeWindow(thing: String, fromNs: Long, toNs: Long): Flow<CellTrack> =
        indexedFiles(thing)
            .mapLatest { read(thing, fromNs, toNs) }
            .distinctUntilChanged()
            .flowOn(io)
            .guarded()

    private fun Flow<CellTrack>.guarded(): Flow<CellTrack> = gate?.whileOpen(this) ?: this

    /** The Thing's indexed files by name, checksum and first time, so only a timeline change reads again. */
    private fun indexedFiles(thing: String): Flow<List<Triple<String, Long, Long?>>> = index.observeThing(thing)
        .map { files -> files.filter { it.isIndexed }.map { Triple(it.name, it.crc32, it.timelineFirstNs) } }
        .distinctUntilChanged()

    private suspend fun readFile(f: ArchiveRecord, fromNs: Long, toNs: Long, days: Set<Long>, into: MutableList<TrackRow>) {
        try {
            ParquetFile.open(store.reader(f.key), f.name).use { pf ->
                val md = pf.metadata
                val utc = UtcColumns.readEventNs(pf)?.let(LongColumn::of) ?: return
                val cell = md.leaf(CELL)?.let { LongColumn.of(pf.readColumn(it)) }
                val source = md.leaf(SOURCE)?.let { LongColumn.of(pf.readColumn(it)) }
                for (i in 0 until utc.size) {
                    if (!utc.has(i)) continue
                    val ns = utc.values[i]
                    if (ns < fromNs || ns >= toNs || ThingDays.dayOf(ns) !in days) continue
                    val c = if (cell != null && cell.has(i)) cell.values[i] else null
                    val s = if (source != null && source.has(i)) source.values[i].toInt() else null
                    into += TrackRow(ns, c, s)
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            // A damaged or missing file leaves its rows out. The track never fills them in.
        }
    }

    companion object {
        /** The firmware row columns (table-and-observation-model.md). */
        const val CELL = "h3_cell_id"
        const val SOURCE = "location_source"

        /** How often [observe] moves its window on with no new file, a quarter hour. */
        const val TICK_MS: Long = 15L * 60 * 1_000
    }
}
