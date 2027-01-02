package space.opensensor.ui.files

import android.content.Context
import androidx.compose.runtime.Immutable
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.flow.stateIn
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.FileExportSpace
import space.opensensor.archive.directoryEntries
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.DeviceOwnership
import space.opensensor.data.ManifestState
import space.opensensor.data.ReconnectState
import space.opensensor.data.SyncProgress
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.ThingStatus
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.ArchiveQueryResult
import space.opensensor.data.history.DerivedStore
import space.opensensor.data.history.FileSummary
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistoryDeriver
import space.opensensor.data.history.HistoryRepository
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.archiveQueryResults
import space.opensensor.data.local.database.ArchivedFile
import space.opensensor.data.local.database.ArchivedFileDao
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.settings.AppSettings
import space.opensensor.data.settings.DetailLevel
import space.opensensor.files.DeviceFiles
import space.opensensor.files.FileMetricsController
import space.opensensor.files.FilesController
import space.opensensor.model.Basis
import space.opensensor.model.BoardTemplate
import space.opensensor.storage.DerivedQuota
import space.opensensor.ui.components.ScreenMessage
import java.io.File
import javax.inject.Inject

/**
 * The device side of the Files screen. The archive list and every export live in the shared
 * [FilesController]. The listing, plan and transfer progress are in [FilesViewModel.deviceFiles], so a
 * progress tick never rebuilds this state (#63).
 */
@Immutable
data class FilesUiState(
    val connection: ConnectionState = ConnectionState.Disconnected,
    /** A transfer is running. */
    val syncRunning: Boolean = false,
    val reconnecting: ReconnectState? = null,
    /** A background worker or Collect all holds this device right now, see [ThingStatus]. */
    val heldInBackground: Boolean = false,
    /** Active pipe, for the top-bar chip (same source as Today / Device). */
    val transport: TransportKind? = null,
    /** Simple shows times, sizes and states in words. Detailed adds the chart and inspector, Developer file names and transfer internals. */
    val detailLevel: DetailLevel = DetailLevel.SIMPLE,
    /** "Chart by file": one column per archived file of the connected thing (null while off). */
    val fileChart: FileChartState? = null,
) {
    /** The status every thing page reads, the same rule Today and Device use. */
    val thing: ThingStatus get() = ThingStatus(connection, reconnecting != null, syncRunning, heldInBackground)
}

/** The strip of per-file columns: the window shown, of how many files, for which metric. */
@Immutable
data class FileChartState(
    val metric: MetricSpec,
    /** The chips offered, from [fileChartMetrics]. */
    val metrics: List<MetricSpec>,
    /** Every telemetry file of the thing, oldest first (timed by first row, then untimed by name). */
    val total: Int,
    /** Index of the first column shown into the full list. */
    val offset: Int,
    val page: List<FileSummary>,
    val loading: Boolean,
) {
    val canPageBack: Boolean get() = offset > 0
    val canPageForward: Boolean get() = offset + page.size < total
}

/** Ties an asynchronous chart read to both its storage owner and the exact archive snapshot. */
internal data class FileSummaryRequest(val thing: String, val files: List<ArchivedFile>)

/**
 * #92. The metrics the Files chart offers, the same rule as History. A corrected view comes first and
 * is the default. Once the files are read and none has a value of it, the view is dropped and its raw
 * column leads. Simple never offers raw next to its corrected view, Detailed always does. Simple
 * offers only the primary metric and its corrected view, Detailed every metric of [catalog]
 * ([MetricCatalog.union]), in the stable order of the thing's own [template] ([Metrics.pickerOrder]).
 */
internal fun fileChartMetrics(summaries: List<FileSummary>, detailed: Boolean, catalog: List<MetricSpec>, template: BoardTemplate? = null): List<MetricSpec> {
    val ordered = Metrics.pickerOrder(catalog, template)
    val views = ordered.filter { m -> m.basis == Basis.CORRECTED && (summaries.isEmpty() || summaries.any { (it.agg(m)?.n ?: 0) > 0 }) }
    return ordered.filter { m ->
        when (m.basis) {
            Basis.CORRECTED -> m in views
            Basis.RAW -> detailed || (m.primary && views.none(m::sameSource))
            null -> detailed || m.primary
        }
    }
}

/** The summaries [read] gives for the files of each of [requests], read again when [templates] may resolve a file otherwise. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeFileSummaries(
    requests: Flow<FileSummaryRequest?>,
    catalog: MetricCatalog,
    templates: FileTemplates,
    read: suspend (thing: String, files: List<ArchivedFile>) -> List<FileSummary>,
): Flow<ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>> = requests.archiveQueryResults { request ->
    if (request == null) flowOf(null) else catalog.unionOver(templates).mapLatest { read(request.thing, request.files) }
}

/** [fileChartState] as the user's picks, the [summaries] and the boards of [templates] change. */
internal fun observeFileChart(
    choice: Flow<MetricSpec?>,
    detailed: Flow<Boolean>,
    offset: Flow<Int?>,
    requests: Flow<FileSummaryRequest?>,
    summaries: Flow<ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>>,
    catalog: MetricCatalog,
    templates: FileTemplates,
): Flow<FileChartState> = combine(combine(choice, detailed, ::Pair), offset, requests, summaries, catalog.unionOver(templates)) { (metric, all), at, request, result, metrics ->
    fileChartState(metric, all, at, request, result, metrics, templates)
}

internal fun fileChartState(
    choice: MetricSpec?,
    detailed: Boolean,
    offset: Int?,
    request: FileSummaryRequest?,
    result: ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>,
    catalog: List<MetricSpec>,
    templates: FileTemplates = FileTemplates.SERVED,
): FileChartState {
    val list = result.forQuery(request).orEmpty()
    val lastPageStart = maxOf(0, list.size - FilesViewModel.FILE_CHART_PAGE)
    val start = (offset ?: lastPageStart).coerceIn(0, lastPageStart)
    // The newest file's template orders the chips, as History does.
    val template = request?.files.orEmpty().sortedByDescending { it.lastUtcNs ?: Long.MIN_VALUE }
        .firstNotNullOfOrNull { templates.template(it.dictionarySha256, it.templateSha256) }
    val metrics = fileChartMetrics(list, detailed, catalog, template)
    return FileChartState(
        // A choice the level no longer offers (raw after switching to Simple) falls back to the default.
        metric = choice?.takeIf { it in metrics } ?: metrics.first(),
        metrics = metrics,
        total = list.size,
        offset = start,
        page = list.drop(start).take(FilesViewModel.FILE_CHART_PAGE),
        loading = request != null && (result.query != request || result.value == null),
    )
}

/**
 * True only while the sensor is connected and its newest STATUS says it saves its rows. The app keeps
 * the last good [status] over a disconnect and an unreadable STATUS, so [connection] and the newest
 * [raw] text decide too.
 */
internal fun savesRowsNow(connection: ConnectionState, status: DeviceStatus?, raw: String?): Boolean =
    connection.isReady && status?.savesRows == true && (raw == null || runCatching { DeviceStatus.parse(raw) }.isSuccess)

@HiltViewModel(assistedFactory = FilesViewModel.Factory::class)
class FilesViewModel @AssistedInject constructor(
    @param:ApplicationContext private val context: Context,
    manager: DeviceConnectionManager,
    @Assisted deviceAddress: String,
    private val archivedFileDao: ArchivedFileDao,
    knownDeviceDao: KnownDeviceDao,
    private val history: HistoryRepository,
    store: ArchiveStore,
    index: ArchiveIndex,
    derived: DerivedStore,
    deriver: HistoryDeriver,
    quota: DerivedQuota,
    settings: AppSettings,
) : ViewModel() {
    private val repository = manager.controller(deviceAddress)
    private val enrolledDevice = knownDeviceDao.observeAll().map { devices -> devices.firstOrNull { it.address == deviceAddress } }

    /** Storage owner from INFO or enrollment, never the thing embedded in a retained SD pathname. */
    private val archiveThing = combine(repository.info, enrolledDevice) { info, enrolled -> info?.thing ?: enrolled?.thing }.distinctUntilChanged()

    @AssistedFactory
    interface Factory {
        fun create(deviceAddress: String): FilesViewModel
    }

    /**
     * The archive list and the exports, shared with iOS. Staged copies go to `cache/export/<run>`,
     * which the FileProvider serves. The daily zip reads the derived `derived/v1` tree, after
     * rebuilding the days the cache quota or the OS evicted. The quota waits until the zip is staged (#61).
     */
    val files = FilesController(
        scope = viewModelScope,
        store = store,
        index = index,
        space = FileExportSpace(File(context.cacheDir, "export")),
        owner = archiveThing,
        daily = {
            deriver.ensureDailyFiles()
            derived.shareable(directoryEntries(File(derived.root), "derived/v1"))
        },
        holdDaily = { block -> quota.holding { block() } },
    )

    /** What the page calls the sensor. */
    val sensor: StateFlow<String?> = combine(repository.displayName, settings.nickname(deviceAddress)) { own, called -> called ?: own }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val events: Flow<ScreenMessage> = repository.events.map(ScreenMessage::Device)

    private val fileChartOn = MutableStateFlow(false)

    /** The chip the user picked, null until then so the chart opens on the default of [fileChartMetrics]. */
    private val fileChartMetric = MutableStateFlow<MetricSpec?>(null)

    /** Null = the latest page; otherwise the offset the user paged to. */
    private val fileChartOffset = MutableStateFlow<Int?>(null)

    /**
     * Summaries follow the archive: whenever the connected thing's file list changes while the chart
     * is on, the missing files are read (cached per file and board template in the repository, so a new
     * sync costs only its new files).
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val fileSummaryRequest: StateFlow<FileSummaryRequest?> = combine(fileChartOn, archiveThing) { on, thing -> thing.takeIf { on } }
        .distinctUntilChanged()
        .flatMapLatest { thing ->
            // Only while the chart is on, and only the connected thing's rows.
            if (thing == null) flowOf(null) else archivedFileDao.observeForThing(thing).map { FileSummaryRequest(thing, it) }
        }
        .distinctUntilChanged()
        .stateIn(viewModelScope, SharingStarted.Eagerly, null)

    private val fileSummaries: StateFlow<ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>> =
        observeFileSummaries(fileSummaryRequest, MetricCatalog.shared, FileTemplates.SERVED, history::fileSummaries).stateIn(viewModelScope, SharingStarted.Eagerly, ArchiveQueryResult<FileSummaryRequest?, List<FileSummary>>(null, null))

    @OptIn(ExperimentalCoroutinesApi::class)
    private val fileChart: Flow<FileChartState?> = fileChartOn.flatMapLatest { on ->
        if (!on) {
            flowOf(null)
        } else {
            observeFileChart(fileChartMetric, settings.detailLevel.map { it.detailed }, fileChartOffset, fileSummaryRequest, fileSummaries, MetricCatalog.shared, FileTemplates.SERVED)
        }
    }

    val uiState: StateFlow<FilesUiState> = combine(
        repository.connectionState,
        repository.sync.map { it.running }.distinctUntilChanged(),
        repository.reconnecting,
        repository.activeTransport,
        settings.detailLevel,
        fileChart,
        repository.ownership,
    ) { values ->
        FilesUiState(
            connection = values[0] as ConnectionState,
            syncRunning = values[1] as Boolean,
            reconnecting = values[2] as ReconnectState?,
            transport = values[3] as TransportKind?,
            detailLevel = values[4] as DetailLevel,
            fileChart = values[5] as FileChartState?,
            heldInBackground = values[6] == DeviceOwnership.BACKGROUND,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), FilesUiState())

    /** Transfer bytes are collected inside the shared progress card, without invalidating the screen. */
    val syncProgress: StateFlow<SyncProgress> = repository.sync

    private val syncControls = repository.sync.map { SyncProgress(running = it.running, outcomes = it.outcomes) }.distinctUntilChanged()

    private val savesRows = combine(repository.connectionState, repository.status, repository.statusRaw) { connection, status, raw ->
        savesRowsNow(connection, status?.status, raw)
    }.distinctUntilChanged()

    /** The listing, sampled plan and sync control flags, read by the shared device file list. */
    val deviceFiles: StateFlow<DeviceFiles> = combine(repository.connectionState, repository.manifest, repository.plan, syncControls, savesRows) { connection, manifest, plan, sync, saves ->
        DeviceFiles(ready = connection.isReady, manifest = manifest, plan = plan, sync = sync, savesRows = saves)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceFiles(ready = false, manifest = ManifestState.Idle, plan = null, sync = SyncProgress()))

    fun setFileChart(on: Boolean) {
        fileChartOn.value = on
        if (!on) fileChartOffset.value = null
    }
    fun setFileChartMetric(metric: MetricSpec) {
        fileChartMetric.value = metric
    }

    /** Page the strip by one window; forward past the end snaps back to "latest". */
    fun pageFileChart(direction: Int) {
        val st = uiState.value.fileChart ?: return
        val next = st.offset + direction * FILE_CHART_PAGE
        fileChartOffset.value = if (next + FILE_CHART_PAGE >= st.total) null else next.coerceAtLeast(0)
    }

    fun refresh() = repository.refreshManifest()
    fun syncAll() = repository.syncAll()

    fun syncOne(name: String) = repository.syncOne(name)
    fun cancelSync() = repository.cancelSync()
    fun disconnect() = repository.disconnect()

    companion object {
        /** Columns per page of the "chart by file" strip: a day of 15-min files, tappable at phone width. */
        const val FILE_CHART_PAGE = 96
    }
}

/** The shared inspector of one archived file, read through `:core:parquet` like iOS. */
@HiltViewModel
class FileMetricsViewModel @Inject constructor(store: ArchiveStore, settings: AppSettings) : ViewModel() {
    val metrics = FileMetricsController(viewModelScope, store)

    /** Detailed shows rows, time span and columns. Developer adds footer, codec, schema, row groups and metadata. */
    val detailLevel: StateFlow<DetailLevel> = settings.detailLevel.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailLevel.DETAILED)
}
