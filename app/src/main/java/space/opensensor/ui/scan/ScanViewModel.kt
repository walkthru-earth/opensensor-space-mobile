package space.opensensor.ui.scan

import android.content.Context
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.DeviceOwnership
import space.opensensor.data.DeviceSnapshot
import space.opensensor.data.TransportPreference
import space.opensensor.data.anyCollectionActive
import space.opensensor.data.background.AutoSyncScheduler
import space.opensensor.data.ble.BleScanner
import space.opensensor.data.ble.BluetoothStatus
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.ScannedDevice
import space.opensensor.data.demo.DemoDevices
import space.opensensor.data.demo.DemoEntry
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.LatestDay
import space.opensensor.data.history.LatestDays
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.TierBucket
import space.opensensor.data.local.database.ArchivedFileDao
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.local.database.MetricBucket
import space.opensensor.data.local.database.MetricBucketDao
import space.opensensor.data.local.database.ThingTemplateKey
import space.opensensor.data.local.database.newestTemplates
import space.opensensor.data.settings.AppSettings
import space.opensensor.data.settings.DetailLevel
import space.opensensor.data.sync.ThingSetupWatch
import space.opensensor.devices.ActiveLink
import space.opensensor.devices.ArchiveGlance
import space.opensensor.devices.CollectAllPort
import space.opensensor.devices.DeviceRadio
import space.opensensor.devices.DevicesAction
import space.opensensor.devices.DevicesController
import space.opensensor.devices.DevicesUiState
import space.opensensor.devices.KnownDeviceStore
import space.opensensor.devices.KnownSensor
import space.opensensor.devices.LinkPhase
import space.opensensor.devices.NearbySensor
import space.opensensor.devices.ScanProblem
import space.opensensor.devices.SetupRequest
import space.opensensor.devices.WifiSensor
import space.opensensor.model.BoardTemplate
import space.opensensor.storage.DatabaseGate
import space.opensensor.ui.permissions.LanPermission
import space.opensensor.ui.permissions.hasBluetoothPermissions
import javax.inject.Inject

/**
 * The [LatestDays.latest] day of each thing, from every thing's day buckets of each of [metrics]
 * (one list per metric, in that order), so My devices shows each thing's main metric (#221). Each thing
 * reads [metrics] as its own board of [templates] shows them, so the line names the right sensor.
 */
internal fun latestDays(rows: List<List<MetricBucket>>, metrics: List<MetricSpec>, templates: Map<String, BoardTemplate> = emptyMap()): Map<String, LatestDay> {
    val byThing = HashMap<String, MutableMap<String, MutableList<TierBucket>>>()
    for (list in rows) {
        for (b in list) {
            byThing.getOrPut(b.thing) { HashMap() }.getOrPut(b.metricId) { ArrayList() } +=
                TierBucket(b.startEpochS, b.rows, b.validRows, b.estimatedRows, b.mean, b.min, b.max, b.sampleIntervalMs)
        }
    }
    return byThing.mapNotNull { (thing, buckets) -> LatestDays.latest(buckets, Metrics.pickerOrder(metrics, templates[thing]))?.let { thing to it } }.toMap()
}

/** [latestDays] of the metrics of [catalog] over their [days], each thing by the board its file [keys] name in [templates]. */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun observeLatestDays(
    catalog: MetricCatalog,
    templates: FileTemplates,
    days: (metricId: String) -> Flow<List<MetricBucket>>,
    keys: Flow<List<ThingTemplateKey>>,
): Flow<Map<String, LatestDay>> = catalog.unionOver(templates).flatMapLatest { metrics ->
    if (metrics.isEmpty()) {
        flowOf(emptyMap())
    } else {
        combine(combine(metrics.map { days(it.id) }) { it.toList() }, keys) { rows, files -> latestDays(rows, metrics, files.newestTemplates(templates)) }
    }
}

@HiltViewModel
class ScanViewModel @Inject constructor(
    @ApplicationContext private val context: Context,
    private val manager: DeviceConnectionManager,
    private val knownDeviceDao: KnownDeviceDao,
    archivedFileDao: ArchivedFileDao,
    bucketDao: MetricBucketDao,
    private val autoSyncScheduler: AutoSyncScheduler,
    settings: AppSettings,
    setupWatch: ThingSetupWatch,
    demoDevices: DemoDevices,
    private val database: DatabaseGate,
) : ViewModel() {

    /** Per-thing totals come from one grouped query, so the list never loads every archived row (#63). */
    private val summaries: Flow<Map<String, ArchiveGlance>> = combine(
        archivedFileDao.observeThingGlances(),
        observeLatestDays(MetricCatalog.shared, FileTemplates.SERVED, bucketDao::observeAllDays, archivedFileDao.observeThingTemplateKeys()),
    ) { glances, latestDay ->
        glances.associate { g -> g.thing to ArchiveGlance(g.files, g.lastSyncedMs, g.lastDataUtcNs, latestDay[g.thing]) }
    }

    private val scanning = MutableStateFlow(false)
    private val scanProblem = MutableStateFlow<ScanProblem?>(null)
    private val adverts = NearbyAdverts(touch = { knownDeviceDao.touch(it.address, it.name, it.lastSeenEpochMs) })
    private val seen: StateFlow<Map<String, ScannedDevice>> = adverts.seen

    val detailLevel: StateFlow<DetailLevel> = settings.detailLevel.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailLevel.SIMPLE)

    /** The demo sensor entries, empty in a release build. */
    val demoEntries: List<DemoEntry> = demoDevices.entries

    /** Room behind the shared known-device port. The token ciphertext never leaves this class. */
    private val knownStore = object : KnownDeviceStore {
        override val devices: Flow<List<KnownSensor>> = knownDeviceDao.observeAll().map { rows ->
            rows.map { KnownSensor(it.address, it.name, it.thing, it.lastSeenEpochMs, hasWifiAccess = it.hasLanToken) }
        }
    }

    private val radio = object : DeviceRadio {
        override val nearby: Flow<List<NearbySensor>> = combine(seen, knownDeviceDao.observeAll()) { m, known ->
            val saved = known.associate { it.address to it.name }
            m.values.map { it.toNearbySensor(saved[it.address]) }
        }
        override val scanning: Flow<Boolean> = this@ScanViewModel.scanning
        override val scanProblem: Flow<ScanProblem?> = this@ScanViewModel.scanProblem
        override val wifi: Flow<List<WifiSensor>> = manager.lanServices.map { list -> list.map { WifiSensor(it.serviceName, it.thing) } }
        override val active: Flow<List<ActiveLink>> = manager.snapshots.map { list -> list.filter { it.isActive() }.map { it.toActiveLink() } }
        override fun startScan() = this@ScanViewModel.startScan()
        override fun stopScan() = this@ScanViewModel.stopScan()
    }

    /** Android runs Collect all as one bounded background pass, sharing the two-transfer budget. */
    private val collect = object : CollectAllPort {
        // App-wide, so an interactive sync on any device also holds Collect all back.
        override val running: Flow<Boolean> = combine(autoSyncScheduler.observeAnyActive(), manager.snapshots, ::anyCollectionActive).distinctUntilChanged()
        override fun collectAll() {
            viewModelScope.launch { autoSyncScheduler.collectAll() }
        }
    }

    private val controller = DevicesController(viewModelScope, knownStore, radio, summaries, collect, setupWatch, settings.nicknames)
    val state: StateFlow<DevicesUiState> get() = controller.state

    /** The controller's one shot automatic setup opens (#272), collected by My devices while it shows. */
    val setupOpens: Flow<SetupRequest> get() = controller.setupOpens

    /** Shared actions go to the controller. Opening a sensor connects over any permitted link. */
    fun onAction(action: DevicesAction) {
        if (action is DevicesAction.Open) {
            if (action.connect) connect(action.id, action.name) else connectLanIfAvailable(action.id, action.name)
            return
        }
        controller.onAction(action)
    }

    private var scanJob: Job? = null
    private var lanScanJob: Job? = null
    private var scanGeneration = 0

    init {
        viewModelScope.launch {
            manager.lanDiscoveryError.collect { error ->
                if (error != null && lanScanJob?.isActive == true) scanProblem.value = ScanProblem.FAILED
            }
        }
    }

    fun startScan() {
        if (scanJob?.isActive == true) return
        // The shared screen can start a Wi-Fi search even when Bluetooth was declined. Never
        // collect the BLE scanner without both Android permissions and an enabled adapter.
        if (!hasBluetoothPermissions(context) || !BluetoothStatus.isEnabled(context)) return
        val generation = ++scanGeneration
        scanProblem.value = null
        scanning.value = true
        scanJob = viewModelScope.launch {
            try {
                adverts.collect(BleScanner.scan(context))?.let { ev ->
                    Log.w("ScanViewModel", "scan failed (${ev.errorCode}: ${ev.message})")
                    scanProblem.value = if (ev.errorCode == BleScanner.BLUETOOTH_OFF) ScanProblem.BLUETOOTH_OFF else ScanProblem.FAILED
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                Log.w("ScanViewModel", "scan failed (${e::class.simpleName}: ${e.message})")
                scanProblem.value = ScanProblem.FAILED
            } finally {
                // A stopped run can finish after a new run starts. Only its own generation may
                // clear the current button state. The timebox ends a run here too, and the Scan
                // button then starts a fresh one.
                if (scanGeneration == generation) {
                    scanning.value = lanScanJob?.isActive == true
                    scanJob = null
                }
            }
        }
    }

    fun stopScan() {
        scanGeneration++
        scanJob?.cancel()
        scanJob = null
        lanScanJob?.cancel()
        lanScanJob = null
        scanning.value = false
    }

    /** A Scan tap may grant Local Network without leaving the page or restarting the activity. */
    fun startLanDiscoveryIfAllowed() {
        if (LanPermission.isGranted(context)) {
            if (scanProblem.value == ScanProblem.LOCAL_NETWORK_DENIED) scanProblem.value = null
            manager.setLanDiscoveryActive(true)
            // Discovery itself stays active in the foreground for AUTO connections. The
            // explicit search has a bounded visible window when Bluetooth is unavailable.
            lanScanJob?.cancel()
            scanning.value = true
            lanScanJob = viewModelScope.launch {
                delay(LAN_SCAN_WINDOW_MS)
                lanScanJob = null
                if (scanJob?.isActive != true) scanning.value = false
            }
        }
    }

    fun onLocalNetworkDeclined() {
        scanProblem.value = ScanProblem.LOCAL_NETWORK_DENIED
    }

    fun connect(address: String, name: String?) {
        connectIfIdle(address, name, demo = false)
    }

    private fun connectLanIfAvailable(address: String, name: String?) {
        stopScan()
        if (!LanPermission.isGranted(context)) return
        viewModelScope.launch {
            database.attempt {
                val known = knownDeviceDao.get(address) ?: return@attempt
                val thing = known.thing ?: return@attempt
                if (!known.hasLanToken || thing !in manager.lanDevices.value) return@attempt
                connectIfIdle(address, name, demo = false, preference = TransportPreference.LAN_ONLY)
            }
        }
    }

    fun connectDemo(entry: DemoEntry) {
        connectIfIdle(entry.address, entry.name, demo = true)
    }

    /** Opening a device observes an existing owner; it never interrupts its connection or transfer. */
    private fun connectIfIdle(address: String, name: String?, demo: Boolean, preference: TransportPreference = TransportPreference.AUTO) {
        stopScan()
        val controller = manager.controller(address)
        val connection = controller.connectionState.value
        if (connection.isReady || connection.isBusy || controller.reconnecting.value != null || controller.backgroundOwner.value != null) return
        controller.connect(address, name, demo = demo, preference = preference)
    }

    override fun onCleared() {
        stopScan()
    }

    companion object {
        const val LAN_SCAN_WINDOW_MS = 40_000L
    }
}

private fun DeviceSnapshot.isActive(): Boolean = connection != ConnectionState.Disconnected || backgroundOwner != null || reconnect != null

/** A live link as the shared list shows it. A failure reason stays here, the screen shows a phase. */
private fun DeviceSnapshot.toActiveLink(): ActiveLink = ActiveLink(
    id = address,
    name = name,
    phase = when {
        reconnect != null -> LinkPhase.RECONNECTING
        connection is ConnectionState.Ready -> LinkPhase.CONNECTED
        connection is ConnectionState.Bonding -> LinkPhase.PAIRING
        connection is ConnectionState.Failed -> LinkPhase.FAILED
        else -> LinkPhase.CONNECTING
    },
    collecting = progress.running,
    filesDone = progress.filesDone,
    filesTotal = progress.filesTotal,
    background = ownership == DeviceOwnership.BACKGROUND,
    failure = (connection as? ConnectionState.Failed)?.message,
)

/** One scan result as a My devices row input, with its advert flags and when it was heard (#272), and the name to show. */
internal fun ScannedDevice.toNearbySensor(savedName: String?): NearbySensor = NearbySensor(address, shownName(savedName), rssi, bonded, advertFlags, lastSeenEpochMs)
