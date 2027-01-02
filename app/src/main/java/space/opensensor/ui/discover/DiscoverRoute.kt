package space.opensensor.ui.discover

import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.ui.Modifier
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.ViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import okhttp3.OkHttpClient
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveStore
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.coroutines.IoDispatcher
import space.opensensor.data.history.CellTrackReader
import space.opensensor.data.history.HistoryRepository
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.settings.AppSettings
import space.opensensor.data.settings.DetailLevel
import space.opensensor.data.settings.DiscoverStore
import space.opensensor.data.sync.ThingPlaces
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.discover.DiscoverController
import space.opensensor.discover.DiscoverPorts
import space.opensensor.discover.DiscoverScreen
import space.opensensor.discover.followPhone
import space.opensensor.net.BlockCache
import space.opensensor.net.OkHttpRangeEngine
import space.opensensor.publicfeed.OpenAqAggregatesFeed
import space.opensensor.publicfeed.platformH3Grid
import space.opensensor.settings.nicknameOf
import space.opensensor.storage.DatabaseGate
import space.opensensor.ui.components.LocalUnits
import space.opensensor.ui.device.SensorOpener
import java.util.TimeZone
import javax.inject.Inject

/** Owns the shared [DiscoverController] for the Discover entry, so it survives rotation. */
@HiltViewModel
class DiscoverViewModel @Inject constructor(
    store: DiscoverStore,
    settings: AppSettings,
    blocks: BlockCache,
    places: ThingPlaces,
    known: KnownDeviceDao,
    history: HistoryRepository,
    connections: DeviceConnectionManager,
    index: ArchiveIndex,
    archive: ArchiveStore,
    database: DatabaseGate,
    private val opener: SensorOpener,
    @IoDispatcher io: CoroutineDispatcher,
) : ViewModel() {
    val controller = DiscoverController(
        scope = viewModelScope,
        // Read only while public sensors is on. Anonymous GETs, no identifiers.
        feed = OpenAqAggregatesFeed(OkHttpRangeEngine(publicFeedClient), blocks = blocks),
        h3 = platformH3Grid(),
        prefs = store,
        timeZoneId = TimeZone.getDefault().id,
        now = System::currentTimeMillis,
        savePublicSensorsOn = { settings.setShowPublicSensors(true) },
    )

    init {
        // Every source is local. The public feed stays inside the controller (#303).
        val linked = combine(connections.snapshots, known.observeAll()) { snapshots, devices ->
            val ready = snapshots.filter { it.connection is ConnectionState.Ready }.mapTo(mutableSetOf()) { it.address }
            devices.filter { it.address in ready }.mapNotNullTo(mutableSetOf()) { it.thing }
        }.distinctUntilChanged()
        val ports = DiscoverPorts(
            publicSensors = settings.showPublicSensors,
            places = places,
            knownNames = combine(known.observeAll(), settings.nicknames) { devices, called ->
                devices.mapNotNull { d -> d.thing?.let { it to (called.nicknameOf(d.address) ?: d.name) } }.toMap()
            },
            linked = linked,
            tiers = history.tiers,
            uploaded = index.observeUploadedThings(),
            tracks = CellTrackReader(archive, index, io),
            nowNs = { System.currentTimeMillis() * 1_000_000 },
            metrics = { thing -> MetricCatalog.shared.observe(thing, index) },
        )
        followPhone(controller, viewModelScope, ports, database)
    }

    private val devices = known.observeAll().stateIn(viewModelScope, SharingStarted.Eagerly, emptyList())

    /**
     * Opens the page of the own sensor [thing] through [show], which says whether it opened, and connects it like a
     * tap on My devices. The map asks for no permission for it.
     */
    fun openSensor(thing: String, show: (address: String) -> Boolean) {
        val device = devices.value.firstOrNull { it.thing == thing } ?: return
        if (show(device.address)) viewModelScope.launch { opener.connect(device.address, device.name, opener.bluetoothReady) }
    }

    /** Simple until the saved level is read, so nothing more technical flashes first. */
    val level: StateFlow<DetailLevel> = settings.detailLevel.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailLevel.SIMPLE)
}

/**
 * Discover, always the start tab. The map and its copy are shared Compose (`:feature:discover`).
 * This route supplies the app's info button. The shared screen takes Back first while a sheet is open. The bottom bar belongs to the shared shell
 * (`:feature:shell`).
 */
@Composable
fun DiscoverRoute(onAddSensor: () -> Unit, onOpenSensor: (address: String) -> Boolean, viewModel: DiscoverViewModel = hiltViewModel()) {
    val level by viewModel.level.collectAsStateWithLifecycle()
    DiscoverScreen(
        controller = viewModel.controller,
        level = level,
        onAddSensor = onAddSensor,
        modifier = Modifier.fillMaxSize(),
        infoButton = { info, modifier -> InfoButton(InfoContent(info.title, info.body), modifier) },
        units = LocalUnits.current.system,
        onOpenSensor = { thing -> viewModel.openSensor(thing, onOpenSensor) },
    )
}

/** One HTTP client for the public feed in the process, so connections are reused across entries. */
private val publicFeedClient: OkHttpClient by lazy { OkHttpRangeEngine.newClient() }
