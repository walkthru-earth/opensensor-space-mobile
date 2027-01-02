package space.opensensor.discover

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import kotlinx.datetime.LocalDate
import space.opensensor.data.history.CellTrack
import space.opensensor.family.air.PublicSummary
import space.opensensor.family.air.ThingSummary
import space.opensensor.map.CameraRest
import space.opensensor.map.CountryLookup
import space.opensensor.map.nearMeTarget
import space.opensensor.publicfeed.CellFreshness
import space.opensensor.publicfeed.CellGeoJson
import space.opensensor.publicfeed.CellRow
import space.opensensor.publicfeed.CellScale
import space.opensensor.publicfeed.FeedPartition
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.GeoBounds
import space.opensensor.publicfeed.H3Grid
import space.opensensor.publicfeed.H3Index
import space.opensensor.publicfeed.LatLng
import space.opensensor.publicfeed.PropertyRanking
import space.opensensor.publicfeed.PublicFeed
import space.opensensor.publicfeed.TimeZoneRegions
import space.opensensor.publicfeed.ViewportCover
import space.opensensor.storage.MemoryTrimmable
import space.opensensor.storage.trimOnMemoryPressure
import kotlin.math.PI
import kotlin.math.asin
import kotlin.math.cos
import kotlin.math.pow
import kotlin.math.sin
import kotlin.math.sqrt

/** A camera worth restoring: where the map was last left. */
data class SavedCamera(val lat: Double, val lng: Double, val zoom: Double)

/** What Discover remembers between launches. Never a location fix, only the map camera. */
data class DiscoverSaved(
    val camera: SavedCamera? = null,
    val property: String? = null,
    val window: FeedWindow = FeedWindow.DAY,
    val firstRunDone: Boolean = false,
)

/** Persistence for [DiscoverSaved]. Android uses DataStore, iOS uses NSUserDefaults. */
interface DiscoverPrefs {
    suspend fun load(): DiscoverSaved

    suspend fun save(saved: DiscoverSaved)
}

/** Where the map opens. A saved camera wins, then the time zone region. */
sealed interface StartView {
    data class Camera(val camera: SavedCamera) : StartView

    data class Region(val bounds: GeoBounds) : StartView
}

/** Everything the Discover screen draws. */
data class DiscoverUiState(
    val start: StartView? = null,
    /** False on a platform that cannot read the feed or compute H3 yet (iOS until W8). */
    val available: Boolean = true,
    val loading: Boolean = true,
    /**
     * The Settings switch "Show public sensors" as the host last reported it, null until then. The
     * feed is read only while it is true. False shows that it is off, with a way to turn it on.
     */
    val publicSensors: Boolean? = null,
    val window: FeedWindow = FeedWindow.DAY,
    val dictionary: List<FeedProperty> = emptyList(),
    /** Properties reported in view, most reported first. */
    val ranked: List<FeedProperty> = emptyList(),
    val chips: List<FeedProperty> = emptyList(),
    val property: FeedProperty? = null,
    /** WHO steps for PM2.5 and PM10, the percentile ramp for the rest. */
    val scale: CellScale? = null,
    val rows: List<CellRow> = emptyList(),
    val geoJson: String = EMPTY_GEOJSON,
    val selected: CellRow? = null,
    /**
     * The selected cell in each window that has been read. The current window comes with the
     * selection, the other two follow from one read each, for that one cell.
     */
    val selectedWindows: Map<FeedWindow, CellRow?> = emptyMap(),
    /**
     * Windows of the selected cell whose read failed after its retries. Never in [selectedWindows].
     * Cleared by a new cell, window or resolution, and by a later read that succeeds.
     */
    val failedWindows: Set<FeedWindow> = emptySet(),
    /** The windows the feed offers. The OpenAQ aggregates have no last hour. */
    val windows: List<FeedWindow> = FeedWindow.entries,
    /** The local day the data runs to, for the feed label. Null until a read answered. */
    val dataDate: LocalDate? = null,
    /** True when each row is a daily mean. Freshness is then read against [dataDate], never the clock. */
    val daily: Boolean = false,
    /** True when the feed could not be read. The sheet shows an error with Retry, never a stand in value. */
    val loadFailed: Boolean = false,
    val newestUpdateEpochMs: Long? = null,
    val firstRun: Boolean = false,
    /**
     * The countries the feed has data in, ISO codes, most cells first, while the view is empty, so an
     * empty map says where the data is. From cells already in memory. Empty while not known.
     */
    val covered: List<String> = emptyList(),
    /** The nearest area with public data while the view has none. Null while none is known. */
    val dataAt: LatLng? = null,
    /** True when an area in view is within [DiscoverController.NEAR_KM] of where "Near me" last moved the map. */
    val nearYou: Boolean = false,
    val res: Int = ViewportCover.MIN_RES,
    /** The user's own placed Things, sorted by name, each at its cell centre. The sheet lists them. */
    val own: List<OwnPin> = emptyList(),
    /** The own Things point source. Separate from [geoJson], which never carries them. */
    val ownGeoJson: String = EMPTY_GEOJSON,
    /** The cells the moving own Things' rows reported, outlines with no keys (#263). */
    val ownTrackGeoJson: String = EMPTY_GEOJSON,
    /** What the phone knows of each own Thing, by Thing UUID. Local only, never part of [rows]. */
    val ownStatus: Map<String, OwnStatus> = emptyMap(),
    /**
     * When the feed's index on screen was read, set only while the network failed and the feed
     * answered its kept copy. The feed label then says "cached" with its age. Null when live.
     */
    val cachedAtEpochMs: Long? = null,
    /** True when the feed on screen folds in sensors their owners share ([PublicFeed.foldsSharedSensors]). */
    val foldsShared: Boolean = false,
) {
    companion object {
        const val EMPTY_GEOJSON = "{\"type\":\"FeatureCollection\",\"features\":[]}"
    }
}

/** The selected cell's summary for [property], three windows, headline the 24 hour mean. Null with no selection. */
fun DiscoverUiState.selectedSummary(property: FeedProperty): ThingSummary? {
    selected ?: return null
    return PublicSummary.of(property, selectedWindows, offered = windows)
}

/**
 * What the Simple cell sheet shows under the headline, all from the 24 hour row like the headline.
 * The row of the window on screen can still be the previous window's during a switch, so it is
 * never read for values. Null [devices] and [updatedEpochMs] until the 24 hour row lands.
 */
internal data class SimpleCellFacts(
    val devices: Int?,
    val updatedEpochMs: Long?,
    val others: List<Pair<FeedProperty, Double?>>,
    /** True until the 24 hour row is read. The sheet then shows a neutral loading line, no values. */
    val loading: Boolean,
)

/** What the Simple cell sheet leads with. */
internal enum class SimpleHeadline {
    /** The 24 hour row is not read yet. No mood, no "No reading", no "Not measured". */
    LOADING,

    /** A read failed after its retries, the 24 hour one or one that could still hold the property. */
    FAILED,

    /** Read, and no window read so far reports the property. */
    NOT_MEASURED,

    /** Read. The headline shows the 24 hour mean, or "n/a" when that row lacks it. */
    SHOWN,
}

/**
 * A window key that is absent was not read yet, or is in [DiscoverUiState.failedWindows] when its
 * read failed after the retries. A key that is present was read, its row null when the cell has
 * nothing in that window. A failure is never taken as "not measured".
 */
internal fun DiscoverUiState.simpleHeadline(): SimpleHeadline {
    val p = property ?: return SimpleHeadline.NOT_MEASURED
    if (selected == null) return SimpleHeadline.NOT_MEASURED
    if (FeedWindow.DAY !in selectedWindows) {
        return if (FeedWindow.DAY in failedWindows) SimpleHeadline.FAILED else SimpleHeadline.LOADING
    }
    val measured = selectedWindows.values.any { it?.stats?.containsKey(p.id) == true }
    return when {
        measured -> SimpleHeadline.SHOWN
        failedWindows.isNotEmpty() -> SimpleHeadline.FAILED
        else -> SimpleHeadline.NOT_MEASURED
    }
}

/**
 * The selected cell's 24 hour facts. [SimpleCellFacts.others] lists every other measurement the
 * cell reports, its 24 hour mean or null ("n/a") while that row is missing or lacks it.
 */
internal fun DiscoverUiState.simpleCellFacts(): SimpleCellFacts {
    if (selected != null && FeedWindow.DAY !in selectedWindows) return SimpleCellFacts(null, null, emptyList(), loading = true)
    val day = if (selected == null) null else selectedWindows[FeedWindow.DAY]
    val others = dictionary
        .filter { p -> p.id != property?.id && (day?.mean(p.id) != null || selected?.mean(p.id) != null) }
        .map { p -> p to day?.mean(p.id) }
    return SimpleCellFacts(day?.devices, day?.updatedEpochMs(property?.id), others, loading = false)
}

/**
 * State holder of the Discover screen. Android keeps it in a ViewModel, iOS in the composition.
 * Reads run on [io], never on the main thread, and only after the camera rests for 400 ms.
 * [feed] is read only while the host reports public sensors on ([onPublicSensors]). Before that report
 * and while it is off, no request is made.
 */
class DiscoverController(
    private val scope: CoroutineScope,
    private val feed: PublicFeed,
    private val h3: H3Grid,
    private val prefs: DiscoverPrefs,
    private val timeZoneId: String,
    private val now: () -> Long,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    /** Turns the "Show public sensors" switch on. The host's settings flow then reports it back. */
    private val savePublicSensorsOn: suspend () -> Unit = {},
    /** The country a point is in, from the outlines bundled with the app. Null at sea or on a border. */
    private val countryAt: suspend (LatLng) -> String? = { CountryLookup.index().countryFor(it.lat, it.lng) },
) {
    private val _state = MutableStateFlow(DiscoverUiState(available = feed.available && h3.available, daily = feed.isDaily, windows = feed.windows, foldsShared = feed.foldsSharedSensors))
    val state: StateFlow<DiscoverUiState> = _state.asStateFlow()

    private val rest = MutableStateFlow<CameraRest?>(null)
    private val reload = MutableStateFlow(0)
    private val ownThings = MutableStateFlow<List<OwnThing>>(emptyList())
    private val ownTracks = MutableStateFlow<Map<String, CellTrack>>(emptyMap())
    private var saved = DiscoverSaved()

    /** Whether the feed may be read. False until the host reports the switch on. */
    private val publicSensors: Boolean get() = _state.value.publicSensors == true
    private var partition: FeedPartition? = null
    private var restyleJob: Job? = null
    private var windowsJob: Job? = null

    /** The coarse cell centre "Near me" last moved to. In memory only, never the fix. */
    private var nearMe: LatLng? = null

    /**
     * The cell, window, resolution and partition [windowsJob] read for, so a pan does not read them
     * again. A new partition, also a republish of the same date with a new generation, is a new
     * dataset, so every window is read again.
     */
    private var windowsFor: WindowsKey? = null

    /** The window the rows on screen were read for. It lags `state.window` until the reload lands. */
    private var rowsWindow: FeedWindow? = null

    init {
        // The own Things sources are built off the main thread, and only when the list or a moving
        // Thing's track changes. A StateFlow drops an equal value, so the same Things keep the same source.
        scope.launch {
            combine(ownThings, ownTracks, ::Pair).collectLatest { (things, tracks) ->
                val layer = withContext(io) { catching { OwnThingGeoJson.build(h3, things, tracks) }.getOrDefault(OwnLayer.EMPTY) }
                _state.update { it.copy(own = layer.pins, ownGeoJson = layer.geoJson, ownTrackGeoJson = layer.trackGeoJson) }
            }
        }
        // A feed that caches bytes in memory gives them back under memory pressure (#61).
        if (feed is MemoryTrimmable) scope.trimOnMemoryPressure(feed)
        scope.launch {
            saved = catching { prefs.load() }.getOrDefault(DiscoverSaved())
            val start = saved.camera?.let { StartView.Camera(it) } ?: StartView.Region(TimeZoneRegions.regionFor(timeZoneId))
            _state.update { it.copy(start = start, window = offered(saved.window, it.windows), firstRun = !saved.firstRunDone) }
            // One loader. A newer camera rest or a chip change cancels the read in flight.
            combine(rest.filterNotNull(), reload) { r, _ -> r }.collectLatest { r ->
                delay(REST_MS)
                load(r)
            }
        }
    }

    /**
     * Where a map built again should start, the last camera it showed, else [DiscoverUiState.start].
     * A rotation rebuilds the map, and it should not fit the region again over the user's view. While
     * the first fit is pending no camera is saved, so the map built again fits the region.
     */
    fun resumeStart(): StartView? = (lastView ?: saved.camera)?.let { StartView.Camera(it) } ?: _state.value.start

    /**
     * The user's own fixed Things, on every change of the host's list (#226). Each stands at the
     * centre of its saved cell. A Thing without a well formed cell shows no pin.
     */
    fun showOwnThings(things: List<OwnThing>) {
        ownThings.value = things
    }

    /**
     * The moving own Things' tracks by Thing UUID, on every change (#263). A moving pin follows its
     * newest fix, and the cells the rows reported are outlined beside the public cells, never in them.
     */
    fun showOwnTracks(tracks: Map<String, CellTrack>) {
        ownTracks.value = tracks
    }

    /**
     * The host's [OwnStatus] of each own Thing by Thing UUID, on every change (#273). It changes the
     * sheet's rows only. The pins, their source and the public cells stay as they are.
     */
    fun showOwnStatus(status: Map<String, OwnStatus>) {
        _state.update { if (it.ownStatus == status) it else it.copy(ownStatus = status) }
    }

    /** The last view the map showed, known before it is saved. */
    private var lastView: SavedCamera? = null

    /**
     * The camera to come back to. Null before the first fit, when it is no view of the person's. Saved, it
     * would open the map there after a rotation and on the next launch, and the region would never be fitted.
     */
    private fun viewOf(rest: CameraRest): SavedCamera? = if (rest.fitPending) null else SavedCamera(rest.lat, rest.lng, rest.zoom)

    /**
     * Called on every camera move. The read and the write to storage start once the camera has rested
     * for 400 ms. [resumeStart] knows the view at once, so a rotation inside that time keeps it.
     */
    fun onCamera(rest: CameraRest) {
        viewOf(rest)?.let { lastView = it }
        this.rest.value = rest
    }

    /** The coarse cell centre "Near me" moves the camera to, so the saved camera never holds the fix. */
    fun nearMeTarget(lat: Double, lng: Double): LatLng? = nearMeTarget(h3, lat, lng)?.also { nearMe = it }

    fun selectProperty(id: String) {
        if (_state.value.property?.id == id) return
        saved = saved.copy(property = id)
        persist()
        restyle(id)
    }

    /**
     * The host's "Show public sensors" switch, on every change. The feed is read only while it is on.
     * Off cancels a read in flight and clears every public value from the screen.
     */
    fun onPublicSensors(on: Boolean) {
        if (_state.value.publicSensors == on) return
        clear(on)
    }

    /** Turns the switch on from the sheet. The feed is read once the host reports it on. */
    fun turnOnPublicSensors() {
        if (_state.value.publicSensors != false) return
        scope.launch { catching { savePublicSensorsOn() } }
    }

    /** Reads the feed again after [DiscoverUiState.loadFailed], from the map's Retry. */
    fun retry() {
        if (!_state.value.loadFailed) return
        _state.update { it.copy(loadFailed = false, loading = true) }
        reload.value++
    }

    private fun clear(on: Boolean) {
        windowsJob?.cancel()
        windowsJob = null
        windowsFor = null
        rowsWindow = null
        partition = null
        restyleJob?.cancel()
        _state.update {
            it.copy(
                publicSensors = on,
                covered = emptyList(),
                dataAt = null,
                nearYou = false,
                dataDate = null,
                cachedAtEpochMs = null,
                loadFailed = false,
                loading = on,
                dictionary = emptyList(),
                ranked = emptyList(),
                chips = emptyList(),
                property = null,
                scale = null,
                rows = emptyList(),
                geoJson = DiscoverUiState.EMPTY_GEOJSON,
                selected = null,
                selectedWindows = emptyMap(),
                failedWindows = emptySet(),
                newestUpdateEpochMs = null,
            )
        }
        // Cancels the load in flight, and reads the feed again when the switch is on.
        reload.value++
    }

    fun selectWindow(next: FeedWindow) {
        if (next !in _state.value.windows) return
        if (_state.value.window == next) {
            // The window on screen may be a coerced one (a saved last hour shown as the 24 hours).
            // Choosing it is still the user's choice, so it is saved.
            if (saved.window != next) {
                saved = saved.copy(window = next)
                persist()
            }
            return
        }
        saved = saved.copy(window = next)
        persist()
        // Off, nothing is read, so nothing is loading.
        _state.update { it.copy(window = next, loading = it.publicSensors != false, failedWindows = emptySet()) }
        reload.value++
    }

    fun selectCell(hex: String?) {
        val row = hex?.let { h -> _state.value.rows.firstOrNull { H3Index.toHex(it.h3) == h } }
        if (row?.h3 == _state.value.selected?.h3) return
        // Rows still from the previous window are not this window's values. The reload fills them.
        val current = row != null && rowsWindow == _state.value.window
        // The selected outline is a filter on its own layer, so the GeoJSON is not rebuilt.
        _state.update { s -> s.copy(selected = row, selectedWindows = if (row != null && current) mapOf(s.window to row) else emptyMap(), failedWindows = emptySet()) }
        readWindows(row.takeIf { current })
    }

    /** Reads the selected cell's windows that are still missing, from the sheet's Retry. */
    fun retryWindows() {
        val s = _state.value
        val row = s.selected ?: return
        if (windowsJob?.isActive == true) return
        val missing = s.windows.filter { it !in s.selectedWindows }
        if (missing.isEmpty()) return
        _state.update { it.copy(failedWindows = emptySet()) }
        readWindows(row, missing)
    }

    fun dismissFirstRun() {
        if (!_state.value.firstRun) return
        saved = saved.copy(firstRunDone = true)
        persist()
        _state.update { it.copy(firstRun = false) }
    }

    private fun persist() {
        val snapshot = saved
        scope.launch { catching { prefs.save(snapshot) } }
    }

    private suspend fun load(r: CameraRest) {
        viewOf(r)?.let {
            saved = saved.copy(camera = it)
            persist()
        }
        val zoomRes = ViewportCover.resolutionForZoom(r.zoom)
        // Off, or not reported yet. Nothing is read, and [clear] already set what is shown.
        if (!publicSensors) {
            _state.update { it.copy(res = zoomRes) }
            return
        }
        if (!_state.value.available) {
            _state.update { it.copy(loading = false, res = zoomRes) }
            return
        }
        // Asked again on every load. The feed keeps its index for a while, so this is cheap, a new day
        // is picked up and a failed read is retried.
        val asked = withContext(io) { catching { feed.snapshot() }.getOrNull() }
        // The switch may have gone off while the index answered. Nothing more is read then.
        if (!publicSensors) return
        partition = asked?.partition ?: partition
        // A kept index read offline says when it was read. A live one clears it.
        if (asked != null) _state.update { it.copy(cachedAtEpochMs = asked.cachedAtEpochMs) }
        val p = partition
        if (p == null) {
            // Failed only when the read did. A feed that answered with nothing published is empty.
            _state.update { it.copy(loading = false, res = zoomRes, loadFailed = asked == null) }
            return
        }
        // A feed that lists only some resolutions answers the nearest one, never a silently empty map.
        val res = feed.resolutionFor(zoomRes)
        val current = _state.value
        val window = current.window
        val read = withContext(io) {
            catching {
                val cover = ViewportCover.cover(h3, r.bounds, res)
                feed.cells(p, window, res, cover.ranges)
            }
        }
        if (!publicSensors) return
        val table = read.getOrNull()
        if (table == null) {
            // An error with Retry. Rows of an earlier view are not left on the map as if current.
            windowsJob?.cancel()
            windowsFor = null
            rowsWindow = null
            _state.update {
                it.copy(
                    loading = false,
                    res = res,
                    dataAt = null,
                    loadFailed = true,
                    dataDate = partitionDate(p),
                    ranked = emptyList(),
                    chips = emptyList(),
                    scale = null,
                    rows = emptyList(),
                    geoJson = DiscoverUiState.EMPTY_GEOJSON,
                    selected = null,
                    selectedWindows = emptyMap(),
                    failedWindows = emptySet(),
                    newestUpdateEpochMs = null,
                )
            }
            return
        }
        val rows = table.rows
        val here = nearMe
        val near = here != null && withContext(io) { catching { rows.any { distanceKm(h3.cellToLatLng(it.h3), here) <= NEAR_KM } }.getOrDefault(false) }
        val covered = if (rows.isEmpty()) coveredCountries(p, res) else emptyList()
        val dataAt = if (rows.isEmpty()) nearestData(p, window, res, LatLng(r.lat, r.lng)) else null
        if (!publicSensors) return
        val dictionary = table.info.properties.ifEmpty { current.dictionary }
        val ranked = PropertyRanking.rank(rows, dictionary)
        val wanted = current.property?.id ?: saved.property
        val property = ranked.firstOrNull { it.id == wanted } ?: dictionary.firstOrNull { it.id == wanted && ranked.isEmpty() } ?: ranked.firstOrNull()
        // Read after the suspended feed read, so a tap made while it ran is not reverted.
        val selected = _state.value.selected?.let { s -> rows.firstOrNull { it.h3 == s.h3 } }
        val sameWindows = selected != null && windowsFor == WindowsKey(selected.h3, window, res, p)
        rowsWindow = window
        _state.update {
            it.copy(
                loading = false,
                loadFailed = false,
                dataDate = partitionDate(p),
                nearYou = near,
                covered = covered,
                dataAt = dataAt,
                dictionary = dictionary,
                ranked = ranked,
                rows = rows,
                selected = selected,
                selectedWindows = when {
                    selected == null -> emptyMap()
                    sameWindows -> it.selectedWindows + (window to selected)
                    else -> mapOf(window to selected)
                },
                failedWindows = if (sameWindows) it.failedWindows - window else emptySet(),
                res = res,
                newestUpdateEpochMs = rows.maxOfOrNull { row -> row.updatedEpochMs },
            )
        }
        if (!sameWindows) {
            readWindows(selected)
        } else if (windowsJob?.isActive != true) {
            // A window whose read failed has no key. The pan reads it again, only that one. It stays
            // failed on screen until the read lands, so the sheet never flips back to loading.
            val missing = _state.value.windows.filter { it !in _state.value.selectedWindows }
            if (missing.isNotEmpty()) readWindows(selected, missing)
        }
        restyle(property?.id)
    }

    /**
     * The countries [p] has data in, most cells first, from the table the view of [res] just left in
     * memory ([PublicFeed.heldCells]). It makes no request. Empty when that table is no longer held.
     */
    private suspend fun coveredCountries(p: FeedPartition, res: Int): List<String> = withContext(io) {
        catching {
            val window = if (FeedWindow.WEEK in feed.windows) FeedWindow.WEEK else FeedWindow.DAY
            feed.heldCells(p, window, res).orEmpty()
                .mapNotNull { countryAt(h3.cellToLatLng(it.h3)) }
                .groupingBy { it }.eachCount().entries
                .sortedWith(compareByDescending<Map.Entry<String, Int>> { it.value }.thenBy { it.key })
                .map { it.key }
        }.getOrDefault(emptyList())
    }

    /**
     * The centre of the area nearest to [from] that [p] has data for in [window]. Like [coveredCountries] it reads
     * only the table in memory and makes no request.
     */
    private suspend fun nearestData(p: FeedPartition, window: FeedWindow, res: Int, from: LatLng): LatLng? = withContext(io) {
        catching { feed.heldCells(p, window, res).orEmpty().map { h3.cellToLatLng(it.h3) }.minByOrNull { distanceKm(it, from) } }.getOrNull()
    }

    /**
     * Reads [row]'s cell in the other windows its feed offers, the 24 hours first, one small read each, the same anonymous
     * feed the map uses. A newer selection cancels it, and a result for an older cell, window,
     * resolution or partition is dropped, so it never lands on the cell selected since. Each window lands as soon
     * as it is read. A read that fails is tried again after 1 s and then 2 s. One that still fails
     * stays out of the map and goes into [DiscoverUiState.failedWindows], and the next pan or the
     * sheet's Retry reads [only] the missing windows again.
     */
    private fun readWindows(row: CellRow?, only: List<FeedWindow>? = null) {
        windowsJob?.cancel()
        windowsJob = null
        windowsFor = null
        row ?: return
        val current = _state.value
        val window = current.window
        val res = current.res
        // The 24 hours first. It is the headline, so a window that fails never delays it.
        val wanted = (only ?: current.windows.filter { it != window }).sortedBy { if (it == FeedWindow.DAY) 0 else 1 }
        val p = partition
        if (p == null) {
            // Nothing to read from. Fail now, so the sheet shows Retry instead of loading forever.
            _state.update { it.copy(failedWindows = it.failedWindows + wanted) }
            return
        }
        windowsFor = WindowsKey(row.h3, window, res, p)
        windowsJob = scope.launch {
            for (w in wanted) {
                val read = withContext(io) {
                    var result = catching { readCell(p, w, res, row.h3) }
                    for (wait in RETRY_DELAYS_MS) {
                        if (result.isSuccess) break
                        delay(wait)
                        result = catching { readCell(p, w, res, row.h3) }
                    }
                    result
                }
                ensureActive()
                _state.update {
                    if (!publicSensors || partition != p || it.selected?.h3 != row.h3 || it.window != window || it.res != res) return@update it
                    read.fold(
                        onSuccess = { r -> it.copy(selectedWindows = it.selectedWindows + (w to r), failedWindows = it.failedWindows - w) },
                        onFailure = { _ -> it.copy(failedWindows = it.failedWindows + w) },
                    )
                }
            }
        }
    }

    private suspend fun readCell(p: FeedPartition, w: FeedWindow, res: Int, cell: Long): CellRow? =
        feed.cells(p, w, res, listOf(cell..cell)).rows.firstOrNull { it.h3 == cell }

    /** Recomputes chips, scale and GeoJSON for [propertyId] from the rows already loaded. */
    private fun restyle(propertyId: String?) {
        val current = _state.value
        val property = current.ranked.firstOrNull { it.id == propertyId } ?: current.dictionary.firstOrNull { it.id == propertyId }
        val rows = current.rows
        restyleJob?.cancel()
        restyleJob = scope.launch {
            val nowMs = now()
            // A daily feed lags by days on purpose. Its cells are judged against the partition date.
            val asOf = current.dataDate?.takeIf { current.daily }
            val stale: (CellRow) -> Boolean = if (asOf != null) {
                { CellFreshness.isStaleDaily(it, asOf, property?.id) }
            } else {
                { CellFreshness.isStale(it, nowMs, property?.id) }
            }
            val (scale, json) = withContext(io) {
                val scale = property?.let { p -> CellScale.of(p, rows.mapNotNull { it.mean(p.id) }) }
                val json = if (current.available) {
                    CellGeoJson.build(h3, rows, property?.id, scale, stale)
                } else {
                    DiscoverUiState.EMPTY_GEOJSON
                }
                scale to json
            }
            _state.update {
                // A newer load may have replaced the rows meanwhile. Keep its result.
                if (it.rows !== rows) return@update it
                it.copy(
                    property = property,
                    chips = PropertyRanking.chips(it.ranked, property?.id),
                    scale = scale,
                    geoJson = json,
                )
            }
        }
    }

    private data class WindowsKey(val cell: Long, val window: FeedWindow, val res: Int, val partition: FeedPartition)

    internal companion object {
        private const val REST_MS = 400L

        /** An area this close to the phone's coarse cell is "near you". */
        const val NEAR_KM = 50.0

        /** The distance on a sphere, exact enough at [NEAR_KM]. */
        private fun distanceKm(a: LatLng, b: LatLng): Double {
            val rad = PI / 180
            val h = sin((b.lat - a.lat) * rad / 2).pow(2) + cos(a.lat * rad) * cos(b.lat * rad) * sin((b.lng - a.lng) * rad / 2).pow(2)
            return 2 * 6371.0 * asin(sqrt(h.coerceIn(0.0, 1.0)))
        }

        /** The waits before the second and third try of a failed window read. */
        private val RETRY_DELAYS_MS = longArrayOf(1_000L, 2_000L)

        /** [window] when [windows] offers it, else the 24 hours. */
        private fun offered(window: FeedWindow, windows: List<FeedWindow>): FeedWindow = if (window in windows) window else FeedWindow.DAY

        /** The partition's local day. Null when the date does not parse. */
        private fun partitionDate(p: FeedPartition): LocalDate? = try {
            LocalDate.parse(p.date)
        } catch (e: IllegalArgumentException) {
            null
        }

        /** [runCatching] that lets cancellation through, so a cancelled read stops instead of reading on. */
        private inline fun <T> catching(block: () -> T): Result<T> = try {
            Result.success(block())
        } catch (e: CancellationException) {
            throw e
        } catch (e: Throwable) {
            Result.failure(e)
        }
    }
}

/** [runCatching] for suspend calls in composables. Cancellation still ends the coroutine. */
internal inline fun <T> catchingNonCancel(block: () -> T): Result<T> = try {
    Result.success(block())
} catch (e: CancellationException) {
    throw e
} catch (e: Exception) {
    Result.failure(e)
}
