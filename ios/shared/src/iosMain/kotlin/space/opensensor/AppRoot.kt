package space.opensensor

import androidx.compose.foundation.isSystemInDarkTheme
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshotFlow
import androidx.compose.ui.Modifier
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import platform.Foundation.NSBundle
import platform.Foundation.NSCurrentLocaleDidChangeNotification
import platform.Foundation.NSDate
import platform.Foundation.NSNotificationCenter
import platform.Foundation.NSOperationQueue
import platform.Foundation.NSTimeZone
import platform.Foundation.NSUserDefaults
import platform.Foundation.localTimeZone
import platform.Foundation.timeIntervalSince1970
import space.opensensor.archive.IosExportSpace
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.MetricCatalog
import space.opensensor.debug.DebugController
import space.opensensor.debug.DebugScreen
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.ConnectionBanner
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.designsystem.labelText
import space.opensensor.device.DeviceConfigAction
import space.opensensor.device.DeviceConfigController
import space.opensensor.device.DeviceConfigScreen
import space.opensensor.device.LanAccess
import space.opensensor.device.RefusedConfirmations
import space.opensensor.device.SensorNameController
import space.opensensor.devices.DevicesAction
import space.opensensor.devices.DevicesPlatform
import space.opensensor.devices.MyDevicesScreen
import space.opensensor.devices.bluetoothAccessTexts
import space.opensensor.discover.DiscoverController
import space.opensensor.discover.DiscoverPorts
import space.opensensor.discover.DiscoverScreen
import space.opensensor.discover.UserDefaultsDiscoverPrefs
import space.opensensor.discover.followPhone
import space.opensensor.files.FileMetricsController
import space.opensensor.files.FileMetricsScreen
import space.opensensor.files.FilesController
import space.opensensor.files.FilesScreen
import space.opensensor.files.filesTitle
import space.opensensor.history.HistoryScreen
import space.opensensor.history.HistoryTopBar
import space.opensensor.history.historyTitle
import space.opensensor.history.observeBoards
import space.opensensor.history.sensorLabels
import space.opensensor.ios.resources.Res
import space.opensensor.map.LocalMapNetwork
import space.opensensor.net.UrlSessionRangeEngine
import space.opensensor.permissions.AccessDialogs
import space.opensensor.permissions.AccessHooks
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.AccessStatus
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.permissions.rememberOpenAppSettings
import space.opensensor.permissions.rememberPermissionStates
import space.opensensor.publicfeed.OpenAqAggregatesFeed
import space.opensensor.publicfeed.platformH3Grid
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.SettingsController
import space.opensensor.settings.SettingsRepository
import space.opensensor.settings.SettingsScreen
import space.opensensor.settings.ThemeChoice
import space.opensensor.settings.iosSettingsRepository
import space.opensensor.settings.nicknameOf
import space.opensensor.setup.SetupCandidate
import space.opensensor.shell.AppShell
import space.opensensor.shell.DebugKey
import space.opensensor.shell.DeviceKey
import space.opensensor.shell.DiscoverKey
import space.opensensor.shell.FileMetricsKey
import space.opensensor.shell.FilesKey
import space.opensensor.shell.HistoryKey
import space.opensensor.shell.ScanKey
import space.opensensor.shell.SettingsKey
import space.opensensor.shell.SetupKey
import space.opensensor.shell.ShellBottomBar
import space.opensensor.shell.TodayKey
import space.opensensor.shell.rememberFirstTab
import space.opensensor.storage.DatabaseState
import space.opensensor.today.TodayAction
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import space.opensensor.units.systemUnitSystem

/**
 * The one settings store for the process. DataStore allows one instance per file, so it lives
 * outside composition. The first read imports the two settings older builds kept in UserDefaults.
 */
internal val settingsRepository: SettingsRepository by lazy { iosSettingsRepository() }

/**
 * The Discover feed, OpenAQ aggregates on source.coop, one for the process so its session and
 * kept rows are shared. Built here, read only while public sensors is on.
 */
private val openAqFeed: OpenAqAggregatesFeed by lazy {
    OpenAqAggregatesFeed(UrlSessionRangeEngine.create(allowsExpensive = true, allowsConstrained = true), blocks = IosArchive.feedBlocks)
}

/**
 * Holds the Discover controller for the Discover entry, so it survives tab switches and is cleared
 * only when its entry leaves the back stack (the ViewModel entry decorator of the shell).
 */
private class DiscoverHolder(known: Flow<List<KnownRecord>>, linked: Flow<Set<String>>) : ViewModel() {
    val controller = DiscoverController(
        scope = viewModelScope,
        feed = openAqFeed,
        h3 = platformH3Grid(),
        prefs = UserDefaultsDiscoverPrefs(NSUserDefaults.standardUserDefaults),
        timeZoneId = NSTimeZone.localTimeZone.name,
        now = { (NSDate().timeIntervalSince1970 * 1000.0).toLong() },
        savePublicSensorsOn = { settingsRepository.setShowPublicSensors(true) },
    )

    init {
        // Every source is local. The public feed stays inside the controller (#303).
        val ports = DiscoverPorts(
            publicSensors = settingsRepository.showPublicSensors,
            places = IosArchive.places,
            knownNames = combine(known, settingsRepository.nicknames) { records, called ->
                records.filter { it.thing.isNotBlank() }.associate { it.thing to (called.nicknameOf(it.peripheral) ?: it.name) }
            },
            linked = linked,
            tiers = IosArchive.tiers,
            uploaded = IosArchive.index.observeUploadedThings(),
            tracks = IosArchive.tracks,
            nowNs = { (NSDate().timeIntervalSince1970 * 1e9).toLong() },
            metrics = { thing -> MetricCatalog.shared.observe(thing, IosArchive.index) },
        )
        followPhone(controller, viewModelScope, ports, IosArchive.gate)
    }
}

/** One page's hold on a Bluetooth sensor, released when its navigation entry is removed. */
private class PageLease(private val leases: PeripheralLeases, private val id: String) : ViewModel() {
    init {
        leases.acquire(id)
    }

    override fun onCleared() = leases.release(id)
}

/** Holds this entry's lease on [id], so popping the last page for the sensor offers its link back. */
@Composable
private fun LeasePeripheral(leases: PeripheralLeases, id: String) {
    viewModel(key = "page-lease-$id") { PageLease(leases, id) }
}

/** Holds the My devices controller for its entry, cleared when the entry leaves the back stack. */
private class DevicesHolder(bridge: DevicesBridge) : ViewModel() {
    val controller = bridge.controller(viewModelScope)
}

/** iOS collects while the app is open. */
private val IosDevices = DevicesPlatform(collectInBackground = false, turnsBluetoothOn = false)

/** Holds the Debug controller for one Debug entry, cleared when the entry leaves the back stack. */
private class DebugHolder(address: String, state: CompanionState, openLink: (String) -> IosLink?) : ViewModel() {
    val controller = DebugController(viewModelScope, IosDebugSource(address, state, openLink, viewModelScope))
}

/** Holds the Device settings controller of one sensor for its entry, cleared when the entry leaves the back stack. */
private class DeviceSettingsHolder(address: String, devices: DevicesBridge, links: DeviceConfigLinks) : ViewModel() {
    val controller = DeviceConfigController(
        scope = viewModelScope,
        source = IosDeviceConfigSource(address, devices.state, devices, links, viewModelScope, IosArchive.places),
        detailLevel = settingsRepository.detailLevel,
        // Nothing else reads the config on iOS, so the page reads it once the link is ready.
        readOnReady = true,
        refusals = RefusedConfirmations(settingsRepository::refusedConfirmed, settingsRepository::setRefusedConfirmed),
        place = HostedPlaceIos.ports,
        receipts = HostedPlaceIos.receipts,
    )
    val naming = SensorNameController(viewModelScope, settingsRepository.nickname(address)) { settingsRepository.setNickname(address, it) }

    override fun onCleared() = naming.leave(nameScope)
}

/** Saves a name that was typed when its page is left, so it outlives the page. */
private val nameScope = CoroutineScope(SupervisorJob() + Dispatchers.Main)

/**
 * The iOS root hosts the shared shell ([AppShell], `:feature:shell`), the same bottom bar, per-tab
 * back stacks and Back rules as Android. The start edge swipe is Back. It opens on My devices when this phone
 * has a sensor, else on Discover ([rememberFirstTab]). No other screen draws a bar. The My devices root is the shared
 * [MyDevicesScreen] over [devices]. Opening a sensor calls [openSensor] (Bluetooth is allowed by
 * then) and pushes the shared Today over [today], with the display units (METRIC or IMPERIAL) and the
 * detail level from the shared Settings (`:feature:settings`, `:core:settings`). Today is the one
 * home of Smart Sync, Stop, Reconnect, Files, History and, at the Developer level, Debug. The shared
 * Debug screen (`:feature:debug`) takes leases of the connection's link from Swift through
 * [openDebugLink]. Today's Device section is the shared Device settings (`:feature:device`), led by
 * the Auto-sync switch over [autoSync] for an enrolled sensor. They take leases of the connection's
 * link through [configLinks]. Today and Device each hold a lease on that sensor, and popping the
 * last of them calls [closeIdle] once.
 */
@Composable
internal fun AppRoot(
    devices: DevicesBridge,
    today: CompanionToday,
    requestBluetooth: () -> Unit,
    openSensor: (String) -> Unit,
    openLanOnly: (String) -> Unit,
    openDebugLink: (String) -> IosLink?,
    closeIdle: (String) -> Unit,
    disconnectSensor: (String) -> Unit,
    configLinks: DeviceConfigLinks,
    filesActions: DeviceFilesActions,
    autoSync: AutoSyncSettings,
) {
    val scope = rememberCoroutineScope()
    val settings = remember { SettingsController(scope, settingsRepository, IosArchive.storageControls, IosArchive.gate.state.map { it == DatabaseState.Open }, log = ::println) }
    val prefs by settings.prefs.collectAsState()
    // Off until the saved switch is read, so no request leaves the phone before then.
    val showPublic = prefs?.showPublicSensors == true
    // Automatic follows the iOS measurement system (Language and Region), live.
    val systemUnits = rememberSystemUnits()
    val unitChoice = prefs?.unitSystem ?: UnitSystem.AUTO
    val units = if (unitChoice == UnitSystem.AUTO) systemUnits else unitChoice
    val level = prefs?.detailLevel ?: DetailLevel.SIMPLE
    val version = remember { appVersion() }
    val leases = remember { PeripheralLeases(closeIdle) }
    // The Settings network switch, read by every map that may fetch a basemap.
    CompositionLocalProvider(LocalMapNetwork provides showPublic) {
        val theme = prefs?.theme
        LaunchedEffect(theme) { theme?.let(::applyTheme) }
        OpenSensorTheme(darkTheme = (theme ?: ThemeChoice.SYSTEM).isDark(isSystemInDarkTheme())) {
            val home = rememberFirstTab(devices::hasSensor)
            if (home == null) {
                Surface(Modifier.fillMaxSize(), color = MaterialTheme.colorScheme.background) {}
                return@OpenSensorTheme
            }
            AppShell(
                database = IosArchive.gate,
                home = home,
                hasSensor = devices::hasSensor,
                entries = { nav ->
                    entry<DiscoverKey> {
                        DiscoverEntry(devices = devices, level = level, units = units, onAddSensor = { nav.addSensor(DiscoverKey) }) { thing ->
                            val peripheral = devices.known.value.firstOrNull { it.thing == thing }?.peripheral
                            // Connects like a tap on My devices. The map asks for no permission for it.
                            if (peripheral != null && nav.openSensor(DiscoverKey, peripheral)) {
                                if (devices.state.bluetoothReady) openSensor(peripheral) else openLanOnly(peripheral)
                            }
                        }
                    }
                    entry<ScanKey> {
                        MyDevicesEntry(
                            bridge = devices,
                            level = level,
                            units = units,
                            requestBluetooth = requestBluetooth,
                            onFiles = { nav.open(ScanKey, FilesKey(PHONE_ARCHIVE)) },
                            onHistory = { nav.open(ScanKey, HistoryKey(PHONE_ARCHIVE)) },
                            onAdd = { id, name -> nav.openSetup(pick = id, pickName = name) },
                            onSetup = { nav.openSetup(resume = it) },
                            onPrivacy = { nav.openSettings(ScanKey) },
                        ) { id, connect ->
                            val peripheral = when {
                                IosKnown.isPeripheral(id) -> id
                                id.startsWith(IosKnown.WIFI_PREFIX) -> devices.peripheralForLan(id.removePrefix(IosKnown.WIFI_PREFIX))
                                else -> null
                            }
                            // A second tap during the change of pages connects no second sensor.
                            if (peripheral != null && nav.open(ScanKey, TodayKey(peripheral))) {
                                if (connect) openSensor(peripheral) else openLanOnly(peripheral)
                            }
                        }
                    }
                    // An enrolled sensor opens the same Today screen over Bluetooth or authenticated Wi-Fi.
                    // A Wi-Fi-only discovery without Bluetooth enrollment cannot open a sensor page.
                    entry<TodayKey> { key ->
                        if (IosKnown.isPeripheral(key.address)) {
                            LeasePeripheral(leases, key.address)
                            TodayEntry(key.address, today, devices, settingsRepository, units, requestBluetooth) { action ->
                                when (action) {
                                    TodayAction.OpenHistory -> nav.open(key, HistoryKey(key.address))
                                    TodayAction.OpenFiles -> nav.open(key, FilesKey(key.address))
                                    TodayAction.OpenDevice -> nav.open(key, DeviceKey(key.address))
                                    TodayAction.OpenUpload -> nav.open(key, DeviceKey(key.address, atUpload = true))
                                    // Debug borrows the authenticated link for this sensor, whether Wi-Fi or Bluetooth.
                                    TodayAction.OpenDebug -> {
                                        val lan = today.state.connectedLanForThing(devices.thingFor(key.address))
                                        val device = lan?.let(today.state.lanInfo::get)?.dev
                                            ?: today.state.info?.dev?.takeIf { today.state.selectedId == key.address }
                                        device?.let { nav.openDebug(key, it, level.developer) }
                                    }
                                    TodayAction.FinishSetup -> nav.finishSetup(key)
                                    // iOS has no link to its Bluetooth settings, so the banner offers no button.
                                    TodayAction.OpenBluetoothSettings -> Unit
                                    else -> nav.popIfTop { it == key }
                                }
                            }
                        } else {
                            LaunchedEffect(key) { nav.popIfTop { it == key } }
                        }
                    }
                    entry<SetupKey> { key ->
                        val pick = key.pick?.let { SetupCandidate(it, key.pickName) }
                        SetupEntry(
                            key.resume, pick, devices, configLinks, requestBluetooth, openSensor, disconnectSensor,
                            onClose = { nav.popIfTop { it == key } },
                            onOpenSensor = { id -> nav.finishSetupAt(key, id) },
                            now = { id -> SensorNow(id, today, devices, units) },
                        )
                    }
                    entry<DeviceKey> { key ->
                        if (IosKnown.isPeripheral(key.address)) {
                            LeasePeripheral(leases, key.address)
                            DeviceSettingsEntry(
                                key.address,
                                devices,
                                configLinks,
                                autoSync,
                                requestBluetooth,
                                atUpload = key.atUpload,
                                onBack = { nav.popIfTop { it == key } },
                                onForgotten = { nav.closeSensor(key) },
                                // My devices shows it as known.
                                onDisconnect = {
                                    today.actions.disconnect(key.address)
                                    nav.closeSensor(key)
                                },
                            )
                        } else {
                            LaunchedEffect(key) { nav.popIfTop { it == key } }
                        }
                    }
                    entry<HistoryKey> { key ->
                        HistoryEntry(address = key.address, devices = devices, units = units, level = level, onBack = { nav.popIfTop { it == key } })
                    }
                    entry<FilesKey> { key ->
                        FilesEntry(
                            address = key.address,
                            devices = devices,
                            actions = filesActions,
                            level = level,
                            onBack = { nav.popIfTop { it == key } },
                            onOpenFileMetrics = { thing, name -> nav.open(key, FileMetricsKey(thing, name)) },
                        )
                    }
                    entry<FileMetricsKey> { key ->
                        FileMetricsEntry(thing = key.thing, name = key.name, level = level, onBack = { nav.popIfTop { it == key } })
                    }
                    entry<DebugKey> { key ->
                        val controller = viewModel(key = "debug-${key.address}") { DebugHolder(key.address, devices.state, openDebugLink) }.controller
                        DebugScreen(
                            controller = controller,
                            address = key.address,
                            developer = prefs?.detailLevel?.developer,
                            onBack = { nav.popIfTop { it is DebugKey } },
                            connectionBanner = { ConnectionBanner(it, reconnecting = null, technical = true, pairingRepair = false, onOpenBluetoothSettings = {}) },
                        )
                    }
                    entry<SettingsKey> {
                        SettingsScreen(
                            controller = settings,
                            language = rememberLanguageControl(),
                            permissions = rememberPermissionStates(),
                            onOpenPermissions = rememberOpenAppSettings(),
                            appVersion = version,
                            automaticUnits = systemUnits,
                            // Generated at build time into the iOS resources (ios/shared/build.gradle.kts).
                            libraryList = { Res.readBytes("files/aboutlibraries.json").decodeToString() },
                        )
                    }
                },
                modifier = Modifier.fillMaxSize(),
                bottomBar = { nav ->
                    ShellBottomBar(nav)
                    // A tapped Auto-sync summary opens My devices (#23).
                    val openDevices by devices.openRequested.collectAsState()
                    LaunchedEffect(openDevices) {
                        if (openDevices) {
                            nav.toMyDevicesRoot()
                            devices.openHandled()
                        }
                    }
                },
            )
        }
    }
}

/**
 * Device settings of one Bluetooth sensor. Local network is asked for from the Sync over Wi-Fi card
 * by browsing for sensors, the iOS prompt. The sticker card scans with VisionKit where the hardware
 * has it (#21), asking for the camera on the Scan tap, and the sticker can always be typed. Bluetooth
 * is asked for from the Reconnect taps, as on Today.
 */
@Composable
private fun DeviceSettingsEntry(
    address: String,
    devices: DevicesBridge,
    links: DeviceConfigLinks,
    autoSync: AutoSyncSettings,
    requestBluetooth: () -> Unit,
    atUpload: Boolean,
    onBack: () -> Unit,
    onForgotten: () -> Unit,
    onDisconnect: () -> Unit,
) {
    val holder = viewModel(key = "device-settings-$address") { DeviceSettingsHolder(address, devices, links) }
    val controller = holder.controller
    val sticker = rememberIosStickerScan(links.scanSticker)
    val records by devices.known.collectAsState()
    val known = records.any { it.peripheral.equals(address, ignoreCase = true) }
    val bluetooth = rememberIosBluetoothAccess(devices.state, requestBluetooth)
    DeviceConfigScreen(
        controller = controller,
        lanAccess = LanAccess(granted = !devices.state.lanAccessDenied, requestable = true),
        onBack = onBack,
        onPlatformAction = { action ->
            when (action) {
                DeviceConfigAction.RequestLanAccess -> links.scanLan()
                DeviceConfigAction.ScanSticker -> sticker.start()
                else -> Unit
            }
        },
        scan = sticker.scan,
        canScan = sticker.available,
        atUpload = atUpload,
        lead = if (known) ({ AutoSyncSwitch(autoSync, address) }) else null,
        bluetooth = bluetooth,
        naming = holder.naming,
        // As Forget on the Station page. It outlives this screen.
        onForget = {
            holder.naming.drop()
            devices.forgetLater(address)
            onForgotten()
        },
        onDisconnect = onDisconnect,
        needsRepair = SensorLink::needsRepair,
    )
}

/**
 * Bluetooth access for one iOS entry, asked only from a tap through the shared on-demand flow, with
 * its dialogs. Swift creates the central manager in [requestBluetooth], which shows the system
 * prompt, and reports the answer through [CompanionState.bluetoothAuthorizationChanged].
 */
@Composable
internal fun rememberIosBluetoothAccess(companion: CompanionState, requestBluetooth: () -> Unit): RuntimeAccess {
    val access = remember { RuntimeAccess(AccessKind.BLUETOOTH) }
    var asking by remember { mutableStateOf(false) }
    val openSettings = rememberOpenAppSettings()
    access.bind(
        AccessHooks.statusBased(
            status = { companion.bluetoothAccess },
            requestPermission = {
                asking = true
                requestBluetooth()
            },
            openSettings = openSettings,
            radioOn = { !companion.bluetoothPoweredOff },
            // iOS has no in-app switch for the radio. The screen says it is off.
            requestTurnOn = { access.onTurnOnResult() },
        ),
    )
    LaunchedEffect(companion.bluetoothAccess, companion.bluetoothPoweredOff) {
        access.refresh()
        if (asking && companion.bluetoothAccess != AccessStatus.NOT_DETERMINED) {
            asking = false
            access.onPermissionResult()
        }
    }
    AccessDialogs(access, bluetoothAccessTexts())
    return access
}

/**
 * My devices with its controller kept per entry. Bluetooth is asked for only from the Scan and
 * Collect from all taps. Opening a sensor never asks, Reconnect on its page does (#147).
 */
@Composable
private fun MyDevicesEntry(
    bridge: DevicesBridge,
    level: DetailLevel,
    units: UnitSystem,
    requestBluetooth: () -> Unit,
    onFiles: () -> Unit,
    onHistory: () -> Unit,
    onAdd: (id: String, name: String?) -> Unit,
    onSetup: (id: String) -> Unit,
    onPrivacy: () -> Unit,
    onOpen: (id: String, connect: Boolean) -> Unit,
) {
    val controller = viewModel { DevicesHolder(bridge) }.controller
    val state by controller.state.collectAsState()
    val access = rememberIosBluetoothAccess(bridge.state, requestBluetooth)
    val openSettings = rememberOpenAppSettings()
    MyDevicesScreen(
        state = state,
        level = level,
        units = remember(units) { UnitFormatter(units) },
        bluetooth = access,
        platform = IosDevices,
        onOpenLocalNetworkSettings = openSettings,
        // Only a tap browses the local network, so iOS asks for access when the user scans.
        onScanTap = bridge::scanTapped,
        onAction = { action ->
            when (action) {
                is DevicesAction.Open -> onOpen(action.id, action.connect)
                is DevicesAction.Add -> onAdd(action.id, action.name)
                is DevicesAction.FinishSetup -> onSetup(action.id)
                DevicesAction.OpenPrivacy -> onPrivacy()
                // No else, so a new action fails to compile until the route handles it.
                DevicesAction.CollectAll, DevicesAction.StartScan, DevicesAction.StopScan -> controller.onAction(action)
            }
        },
        topActions = {
            IconButton(onClick = onFiles) { Icon(AppIcons.Storage, contentDescription = filesTitle()) }
            IconButton(onClick = onHistory) { Icon(AppIcons.Schedule, contentDescription = historyTitle()) }
            // Debug binaries only (#310). Opens the shared demo sensor like a found one.
            DemoBuild.peripheral?.let { demo ->
                IconButton(onClick = { onOpen(demo, true) }) { Icon(AppIcons.BugReport, contentDescription = TransportKind.FAKE.labelText()) }
            }
        },
    )
}

/** Discover with its controller kept per entry. The shared screen takes Back, or the edge swipe, while a sheet is open. */
@Composable
private fun DiscoverEntry(devices: DevicesBridge, level: DetailLevel, units: UnitSystem, onAddSensor: () -> Unit, onOpenSensor: (thing: String) -> Unit) {
    val controller = viewModel { DiscoverHolder(devices.known, snapshotFlow { devices.state.linkedThings() }) }.controller
    DiscoverScreen(
        controller = controller,
        level = level,
        onAddSensor = onAddSensor,
        units = units,
        onOpenSensor = onOpenSensor,
    )
}

/** Keeps the History of one entry, wired in [historyController]. */
private class HistoryHolder(address: String, devices: DevicesBridge) : ViewModel() {
    val controller = historyController(address, devices, viewModelScope, IosArchive.reader, IosArchive.tiers, IosArchive.index, IosArchive.tracks, settingsRepository.nicknames)
}

/** What a page calls the sensor at [address], null for the whole phone archive. */
@Composable
private fun sensorName(address: String, devices: DevicesBridge): String? {
    if (address == PHONE_ARCHIVE) return null
    val called by remember(address) { settingsRepository.nickname(address) }.collectAsState(null)
    return called ?: devices.nameFor(address)
}

/** A separate key for the whole phone archive, reached from My devices. */
internal const val PHONE_ARCHIVE = "archive"

/** Offline History. Index repair runs from launch ([sharedSensorSync]) and is started here too. */
@Composable
private fun HistoryEntry(address: String, devices: DevicesBridge, units: UnitSystem, level: DetailLevel, onBack: () -> Unit) {
    LaunchedEffect(Unit) { IosArchive.startIndexRepair() }
    val controller = viewModel(key = "history-$address") { HistoryHolder(address, devices) }.controller
    HistoryScreen(
        controller = controller,
        units = remember(units) { UnitFormatter(units) },
        level = level,
        topBar = {
            val state by controller.state.collectAsState()
            // With several sensors the chips say which one is on screen.
            val sensor = sensorName(address, devices).takeIf { state.things.size < 2 }
            HistoryTopBar(onBack = { if (!controller.back()) onBack() }, transport = devices.transportFor(address).takeIf { level.detailed }, sensor = sensor)
        },
    )
}

/**
 * Sensor Files has a thing owner and device manifest; the My devices shortcut has no owner and
 * shows the whole phone archive. Exports stage into a temporary run removed after the sheet closes.
 * The daily zip reads `Library/Caches/derived/v1` after the evicted days are built again, with the
 * derived quota paused until the zip is staged (#301).
 */
private class FilesHolder(address: String, devices: DevicesBridge, actions: DeviceFilesActions) : ViewModel() {
    val controller = FilesController(
        scope = viewModelScope,
        store = IosArchive.store,
        index = IosArchive.index,
        space = IosExportSpace.inTemporaryDirectory(),
        // A forgotten sensor must never fall through to the whole-phone archive.
        owner = if (address == PHONE_ARCHIVE) flowOf(null) else devices.known.map { devices.thingFor(address) ?: "" },
        daily = IosArchive::dailyFiles,
        holdDaily = { block -> IosArchive.holdingDailyFiles { block() } },
    )
    val sensor = if (address == PHONE_ARCHIVE) null else IosDeviceFiles(address, devices, actions, viewModelScope)
}

/** Holds the inspector of one archived file for its entry. */
private class FileMetricsHolder : ViewModel() {
    val controller = FileMetricsController(viewModelScope, IosArchive.store)
}

/** Files of one sensor or the whole phone archive, with the shared inspector and export actions. */
@Composable
private fun FilesEntry(
    address: String,
    devices: DevicesBridge,
    actions: DeviceFilesActions,
    level: DetailLevel,
    onBack: () -> Unit,
    onOpenFileMetrics: (String, String) -> Unit,
) {
    val holder = viewModel(key = "files-$address") { FilesHolder(address, devices, actions) }
    val device by holder.sensor?.state?.collectAsState() ?: remember { mutableStateOf(null) }
    val chrome by holder.sensor?.chrome?.collectAsState() ?: remember { mutableStateOf(null) }
    val status = chrome?.status
    // Only the list of the whole phone has files of several sensors.
    val sensors = if (address == PHONE_ARCHIVE) phoneSensors(devices) else emptyMap()
    FilesScreen(
        controller = holder.controller,
        sensor = sensorName(address, devices),
        sensors = sensors,
        level = level,
        onOpenFileMetrics = onOpenFileMetrics,
        onBack = onBack,
        device = device,
        onDeviceAction = { holder.sensor?.onAction(it) },
        transport = chrome?.transport,
        banner = if (status?.showsBanner == true) {
            {
                ConnectionBanner(
                    status.connection,
                    reconnecting = null,
                    technical = level.developer,
                    pairingRepair = chrome?.pairingRepair == true,
                    // iOS has no link to its Bluetooth settings, so the banner offers no button.
                    onOpenBluetoothSettings = {},
                    heldInBackground = status.heldInBackground,
                )
            }
        } else {
            null
        },
    )
}

/** What to call each Thing of the phone archive, the same words as the chips of its History. */
@Composable
private fun phoneSensors(devices: DevicesBridge): Map<String, String> {
    val boards by remember { observeBoards(IosArchive.index) }.collectAsState(emptyMap())
    val names by remember(devices) { combine(devices.known, settingsRepository.nicknames, ::sensorNames) }.collectAsState(emptyMap())
    return sensorLabels(boards.keys.toList(), boards, names)
}

/** The inspector of one archived file. It only reads the file. */
@Composable
private fun FileMetricsEntry(thing: String, name: String, level: DetailLevel, onBack: () -> Unit) {
    val controller = viewModel(key = "$thing/$name") { FileMetricsHolder() }.controller
    LaunchedEffect(thing, name) { controller.load(thing, name) }
    val state by controller.state.collectAsState()
    val rows by controller.rows.collectAsState()
    FileMetricsScreen(state = state, level = level, name = name, rows = rows, onRowPage = controller::page, onBack = onBack)
}

/** The marketing version from Info.plist, as Android shows its version name. */
private fun appVersion(): String =
    NSBundle.mainBundle.objectForInfoDictionaryKey("CFBundleShortVersionString") as? String ?: ""

/**
 * The phone's measurement system, recomputed when iOS posts [NSCurrentLocaleDidChangeNotification]
 * (Language and Region changed while the app runs), so Automatic units follow without a relaunch.
 */
@Composable
private fun rememberSystemUnits(): UnitSystem {
    var system by remember { mutableStateOf(systemUnitSystem()) }
    DisposableEffect(Unit) {
        val center = NSNotificationCenter.defaultCenter
        val observer = center.addObserverForName(
            name = NSCurrentLocaleDidChangeNotification,
            `object` = null,
            queue = NSOperationQueue.mainQueue,
        ) { _ -> system = systemUnitSystem() }
        // Catch a change made between the first read and the observer being added.
        system = systemUnitSystem()
        onDispose { center.removeObserver(observer) }
    }
    return system
}
