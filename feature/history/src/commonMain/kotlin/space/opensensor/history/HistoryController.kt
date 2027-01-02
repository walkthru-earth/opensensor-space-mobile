package space.opensensor.history

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.datetime.TimeZone
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.ArchiveSeriesQuery
import space.opensensor.data.history.CellTrack
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.data.history.HistorySeriesReader
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.HistoryWindow
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.archiveQueryResults
import kotlin.time.Clock

/** What the History screen shows. Every value comes from the phone archive, so it works offline. */
data class HistoryUiState(
    /** The first archive reads for the selected query have not finished yet. */
    val initializing: Boolean = true,
    val thing: String? = null,
    /** Thing generations to choose from, oldest first, the last one is the current thing. Or different sensors, see [boards]. */
    val things: List<String> = emptyList(),
    /** The charted metric. History opens on the thing's `opensensor:primary` ([thingMetrics]). */
    val metric: MetricSpec,
    val availableMetrics: List<MetricSpec> = emptyList(),
    val range: HistoryRange = HistoryRange.DAY,
    val zone: TimeZone = TimeZone.UTC,
    /** End of the visible span (epoch seconds), the next local midnight unless the user paged back. */
    val toS: Long = 0,
    /** The end of the span holding "now", for [canPageForward] and the day ring's now tick. */
    val nowToS: Long = 0,
    val series: HistorySeries? = null,
    val files: HistoryFileCounts = HistoryFileCounts(),
    val days: DaySpan = DaySpan(),
    /** The board of each of [things], null where it is not known. Null as a whole when [things] are generations of one sensor. */
    val boards: Map<String, String?>? = null,
    /** The saved sensors of [things] by Thing, used only with [boards]. */
    val sensorNames: Map<String, SensorName> = emptyMap(),
) {
    val window: HistoryWindow get() = HistoryWindow.endingAt(toS, range, zone)
    val canPageForward: Boolean get() = toS < nowToS

    /**
     * True while the visible span starts after the first archived day, so "Earlier" can still reach
     * a reading. [DaySpan.firstDayS] is a UTC midnight, the earliest a reading can be. It comes
     * from the derived day tiers, so while the tiers still catch up after a big sync Earlier can stay
     * off for a moment, and it turns on once they reach the first archived day.
     */
    val canPageBack: Boolean get() = days.firstDayS?.let { window.fromS > it } ?: false
}

/**
 * State and actions behind [HistoryScreen], free of Android, Hilt and Room (the SettingsController
 * pattern). Android wraps it in a Hilt ViewModel over Room's tiers and index, iOS builds it in
 * `AppRoot` over the receipt index and the in-memory tiers.
 *
 * [currentThing] is the thing History opens on (Android, the known device's thing, iOS, the
 * archived thing with the latest reading). [things] are the generations its chips offer.
 * [trackWindow] reads the rows' own cells of one thing between two instants in ns, again on each
 * new file (`CellTrackReader.observeWindow`), for [track]. Without it History shows no track.
 * [severalSensors] says that [things] are different sensors, so the chips name each one by its own
 * name in [sensorNames], else by its board ([boardNames]). A caller that knows no names leaves [sensorNames] out.
 * Otherwise they are the generations of one sensor, the current and the earlier ones.
 * [own] are the generations of the sensor whose page this is. History opens on one of them and never on another sensor by itself.
 * [catalog] gives the metrics the tiers hold, and its union of every known template grows as boards
 * serve theirs. [templates] resolves a thing's files to their template, so History opens on that
 * template's `opensensor:primary` until the user picks another metric.
 */
class HistoryController(
    private val scope: CoroutineScope,
    private val reader: HistorySeriesReader,
    private val tiers: HistoryTiers,
    private val index: ArchiveIndex,
    private val catalog: MetricCatalog,
    private val templates: FileTemplates,
    currentThing: Flow<String?>,
    things: Flow<List<String>>,
    private val zone: TimeZone = TimeZone.currentSystemDefault(),
    private val clock: Clock = Clock.System,
    tickMs: Long = 60_000,
    private val trackWindow: ((thing: String, fromNs: Long, toNs: Long) -> Flow<CellTrack>)? = null,
    severalSensors: Boolean = false,
    sensorNames: Flow<Map<String, SensorName>> = flowOf(emptyMap()),
    own: Flow<List<String>>? = null,
) {
    private val selectedThing = MutableStateFlow<String?>(null)
    private val metric = MutableStateFlow(checkNotNull(Metrics.defaultOf(catalog.union.value)) { "no template is known" })

    /** True once the user picks a metric. Until then History follows the thing's primary. */
    private var userPicked = false
    private val range = MutableStateFlow(HistoryRange.DAY)
    private val toS = MutableStateFlow(nowRounded(HistoryRange.DAY))
    private val nowToS = MutableStateFlow(toS.value)

    /**
     * True until the user pages back. The span then follows "now", so a screen left open across local
     * midnight moves to the new day instead of showing yesterday as today.
     */
    private val followsNow = MutableStateFlow(true)

    private val thingList = things.distinctUntilChanged()

    private val thing: Flow<String?> = combine(currentThing, thingList, own ?: thingList, index.observeLatestTimed(), selectedThing) { current, list, openable, latest, selected ->
        if (selected != null && selected in list) selected else preferredHistoryThing(current, openable, latest, null)
    }.distinctUntilChanged()

    /** The span a day was opened from, for the way back. */
    private data class Span(val range: HistoryRange, val toS: Long, val followsNow: Boolean)

    private val cameFrom = MutableStateFlow<Span?>(null)

    /** The range a day on screen was opened from ([openDay]), null when back leaves the page. */
    val openedFrom: StateFlow<HistoryRange?> = cameFrom.map { it?.range }.stateIn(scope, SharingStarted.Eagerly, null)

    init {
        scope.launch {
            while (true) {
                delay(tickMs)
                nowToS.value = nowRounded(range.value)
                if (followsNow.value) toS.value = nowToS.value
            }
        }
        scope.launch {
            thing.collectLatest { s ->
                // A tap on a chip compares, so the span stays. Only the sensor History opens on brings its latest day.
                if (s == null || s == selectedThing.value) return@collectLatest
                showLatestOf(s)
            }
        }
    }

    private suspend fun showLatestOf(thing: String) {
        val latest = latestHistoryDayEnd(index.observeThing(thing).first(), zone)
        val now = nowRounded(range.value)
        nowToS.value = now
        toS.value = minOf(latest ?: now, now)
        followsNow.value = toS.value == now
    }

    private val availableMetrics = thing.archiveQueryResults { s ->
        if (s == null) {
            flowOf(ThingMetrics())
        } else {
            combine(tiers.observeMetricsWithData(s), index.observeThing(s), catalog.unionOver(templates)) { ids, records, union ->
                thingMetrics(union.filter { it.id in ids }, records, templates)
            }
        }
    }.onEach { result ->
        val metrics = result.value ?: return@onEach
        val opening = metrics.opening ?: return@onEach
        val available = metrics.available
        // The picked metric by id, since a newer template may name it otherwise.
        metric.value = available.takeIf { userPicked }?.firstOrNull { it.id == metric.value.id } ?: opening
    }

    private val series = combine(thing, metric, range, toS) { s, m, r, t -> ArchiveSeriesQuery(s, m, r, HistoryWindow.endingAt(t, r, zone)) }
        .distinctUntilChanged()
        .archiveQueryResults { q -> q.thing?.let { reader.observe(it, q.metric, q.range, q.window) } ?: flowOf(null) }

    private val fileCounts = thing.archiveQueryResults { s ->
        if (s == null) flowOf(HistoryFileCounts()) else index.observeThing(s).map(::countHistoryFiles)
    }

    /**
     * The places the rows of the visible Day or Week put the thing (#263), read again on a new file.
     * Null while it loads, for Month and Year, and when there is nothing to draw ([HistoryTrack.of]).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    val track: StateFlow<HistoryTrack?> = combine(thing, range, toS) { s, r, t ->
        if (s == null || trackWindow == null || r !in HistoryTrack.RANGES) null else s to HistoryWindow.endingAt(t, r, zone)
    }
        .distinctUntilChanged()
        .flatMapLatest { key ->
            val read = trackWindow
            if (key == null || read == null) {
                flowOf(null)
            } else {
                val (s, w) = key
                read(s, w.fromS * NS_PER_S, w.toS * NS_PER_S)
                    .map { HistoryTrack.of(s, w, it) }
                    .onStart { emit(null) }
                    // An index that fails to read hides the track. The archive card reports the files.
                    .catch { emit(null) }
            }
        }
        .stateIn(scope, SharingStarted.Eagerly, null)

    private val days = thing.archiveQueryResults { s -> if (s == null) flowOf(DaySpan()) else tiers.observeDays(s) }

    private val boards: Flow<Map<String, String?>?> = if (severalSensors) {
        // Without a board the chips of sensors with no name show the start of the id.
        chipBoards(thingList, sensorNames, index, templates, catalog)
    } else {
        flowOf(null)
    }

    private data class Selection(val thing: String?, val things: List<String>, val boards: Map<String, String?>?, val sensorNames: Map<String, SensorName>, val metric: MetricSpec, val range: HistoryRange, val toS: Long, val nowToS: Long)

    private val selection = combine(
        combine(thing, thingList, ::Pair),
        combine(boards, sensorNames.distinctUntilChanged(), metric, ::Triple),
        range,
        toS,
        nowToS,
    ) { (s, list), (boards, names, m), r, t, now -> Selection(s, list, boards, names, m, r, t, now) }

    val state: StateFlow<HistoryUiState> = combine(selection, series, fileCounts, days, availableMetrics) { sel, seriesResult, countsResult, daysResult, availableResult ->
        val query = ArchiveSeriesQuery(sel.thing, sel.metric, sel.range, HistoryWindow.endingAt(sel.toS, sel.range, zone))
        val result = seriesResult.forQuery(query)
        val counts = countsResult.forQuery(sel.thing)
        val dayResult = daysResult.forQuery(sel.thing)
        val metrics = availableResult.forQuery(sel.thing)
        // The list may arrive before the metric it opens on, so the metric of before never counts as loaded.
        val opened = metrics != null && (userPicked || metrics.opening == null || sel.metric == metrics.opening)
        HistoryUiState(
            initializing = sel.thing != null && (result == null || counts == null || dayResult == null || !opened),
            thing = sel.thing,
            things = sel.things,
            metric = sel.metric,
            availableMetrics = metrics?.available.orEmpty(),
            range = sel.range,
            zone = zone,
            toS = sel.toS,
            nowToS = sel.nowToS,
            series = result,
            files = counts ?: HistoryFileCounts(),
            days = dayResult ?: DaySpan(),
            boards = sel.boards,
            sensorNames = sel.sensorNames,
        )
    }.stateIn(scope, SharingStarted.Eagerly, HistoryUiState(metric = metric.value, zone = zone, toS = toS.value, nowToS = nowToS.value))

    /** The same span of another sensor. Null goes back to the sensor History opens on, at its latest readings. */
    fun selectThing(thing: String?) {
        selectedThing.value = thing
    }

    fun setMetric(m: MetricSpec) {
        userPicked = true
        metric.value = m
    }

    fun setRange(r: HistoryRange) {
        cameFrom.value = null
        val followedNow = followsNow.value
        val now = nowRounded(r)
        range.value = r
        nowToS.value = now
        toS.value = if (followedNow) now else minOf(toS.value, now)
        followsNow.value = toS.value == now
    }

    fun page(direction: Int) {
        val r = range.value
        val next = HistoryWindow.endingAt(toS.value, r, zone).page(r, direction).toS
        val now = nowRounded(r)
        nowToS.value = now
        toS.value = minOf(next, now)
        followsNow.value = toS.value == now
    }

    /** Back to the span that holds "now", which then follows the clock again. */
    fun showNow() {
        val now = nowRounded(range.value)
        nowToS.value = now
        toS.value = now
        followsNow.value = true
    }

    /** The newest readings of the sensor on screen, in the range on screen. */
    fun showLatest() {
        val thing = state.value.thing ?: return
        scope.launch { showLatestOf(thing) }
    }

    /** Back to the month or year a day was opened from. False when there is none, and the page closes instead. */
    fun back(): Boolean {
        val span = cameFrom.value ?: return false
        cameFrom.value = null
        range.value = span.range
        val now = nowRounded(span.range)
        nowToS.value = now
        toS.value = if (span.followsNow) now else minOf(span.toS, now)
        followsNow.value = toS.value == now
        return true
    }

    /** From a calendar cell or the highest reading, show its complete local day. [back] returns to where it was opened. */
    fun openDay(dayStartS: Long) {
        if (range.value != HistoryRange.DAY) cameFrom.value = Span(range.value, toS.value, followsNow.value)
        range.value = HistoryRange.DAY
        val now = nowRounded(HistoryRange.DAY)
        nowToS.value = now
        toS.value = minOf(HistoryWindow.dayContaining(dayStartS, zone).toS, now)
        followsNow.value = toS.value == now
    }

    /** The end of the span that contains "now", the next local midnight. */
    private fun nowRounded(r: HistoryRange): Long = HistoryWindow.current(r, zone, clock).toS

    /** The current time in epoch seconds, for the day ring's now tick. */
    fun nowS(): Long = clock.now().epochSeconds

    private companion object {
        const val NS_PER_S = 1_000_000_000L
    }
}

/** The metrics with tier data for one thing, and the one History opens on, null while there are none. */
internal data class ThingMetrics(val available: List<MetricSpec> = emptyList(), val opening: MetricSpec? = null)

/**
 * The picker list and the opening metric of a Thing from the [withData] metrics its tiers hold. The
 * template is the one the newest resolvable of [records] names. The list keeps [Metrics.pickerOrder]
 * for that template, its own metrics first. The opening metric is its `opensensor:primary`
 * ([Metrics.defaultOf], the corrected view where the template derives one), else the first primary
 * of the list. No opening metric when [withData] is empty.
 */
internal fun thingMetrics(withData: List<MetricSpec>, records: List<ArchiveRecord>, templates: FileTemplates): ThingMetrics {
    val template = templates.newestOf(records)
    val available = Metrics.pickerOrder(withData, template)
    if (available.isEmpty()) return ThingMetrics()
    val ids = available.mapTo(HashSet()) { it.id }
    val own = template?.let { t -> Metrics.defaultOf(Metrics.of(t).filter { it.id in ids }) }
    val opening = own?.let { o -> available.firstOrNull { it.id == o.id } } ?: Metrics.defaultOf(available) ?: available.first()
    return ThingMetrics(available, opening)
}
