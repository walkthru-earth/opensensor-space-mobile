package space.opensensor.ui.device

import android.content.Context
import android.content.IntentSender
import android.util.Log
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.asExecutor
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filter
import kotlinx.coroutines.flow.filterNot
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import space.opensensor.app.R
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.DeviceEvent
import space.opensensor.data.DeviceMessage
import space.opensensor.data.DeviceOwnership
import space.opensensor.data.TimedStatus
import space.opensensor.data.TransportFactory
import space.opensensor.data.TransportPreference
import space.opensensor.data.WifiScanState
import space.opensensor.data.background.AutoSyncScheduler
import space.opensensor.data.background.CompanionPresence
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.ThingStatus
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.coroutines.ApplicationScope
import space.opensensor.data.di.HostedPlaceOffer
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.lan.LanDevice
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.local.database.SensorInstallation
import space.opensensor.data.local.database.SensorInstallationDao
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.settings.AppSettings
import space.opensensor.data.settings.DetailLevel
import space.opensensor.device.DeviceConfigController
import space.opensensor.device.DeviceConfigNotice
import space.opensensor.device.DeviceConfigSnapshot
import space.opensensor.device.DeviceConfigSource
import space.opensensor.device.RefusedConfirmations
import space.opensensor.device.SensorNameController
import space.opensensor.device.SensorRecord
import space.opensensor.device.UploadLink
import space.opensensor.device.boundUploadLink
import space.opensensor.storage.DatabaseGate
import space.opensensor.strings.UiText
import space.opensensor.strings.load
import space.opensensor.strings.resources.setting_not_saved
import space.opensensor.ui.components.ScreenMessage
import space.opensensor.strings.resources.Res as SharedRes

data class DeviceUiState(
    val address: String? = null,
    val name: String? = null,
    val connection: ConnectionState = ConnectionState.Disconnected,
    val transport: TransportKind? = null,
    val endpoint: String? = null,
    val info: DeviceInfo? = null,
    val status: TimedStatus? = null,
    val config: ConfigSnapshot? = null,
    val wifiScan: WifiScanState = WifiScanState.Idle,
    val known: KnownDevice? = null,
    /** This device as currently seen on the LAN (by thing), if at all. */
    val onLan: LanDevice? = null,
    val lanDiscoveryError: String? = null,
    /** Phone holds a Bluetooth bond for this address (checked when the screen opens / config refreshes). */
    val bonded: Boolean = false,
    val busy: Boolean = false,
    /** A file transfer is running on this session (interactive or worker-fed). */
    val syncRunning: Boolean = false,
    /** A background worker or Collect all holds this device, see [ThingStatus]. */
    val heldInBackground: Boolean = false,
    val isDemo: Boolean = false,
    val detailLevel: DetailLevel = DetailLevel.SIMPLE,
    /** The phone has the companion-device feature (the "wake when nearby" setup can be offered). */
    val companionSupported: Boolean = false,
    /** A companion association request is in flight (system dialog pending or just launched). */
    val companionBusy: Boolean = false,
) {
    /** Per-device Auto-sync switch (Room `known_device.autoSync`). */
    val autoSync: Boolean get() = known?.autoSync == true

    /** "Wake when nearby": a Companion Device Manager association is recorded for this logger. */
    val companion: Boolean get() = known?.hasCompanion == true

    /** Unattended BLE needs a bond; LAN needs a stored token. Without either the switch would do nothing. */
    val autoSyncReachable: Boolean get() = known?.hasLanToken == true || bonded

    /** What this device can do, from `INFO` (shared mapping, no schema strings in the UI). */
    val capabilities: DeviceCapabilities get() = DeviceCapabilities.from(info)
    val isV2: Boolean get() = capabilities.configurable
    val ready: Boolean get() = connection.isReady

    /** The status every thing page reads, the same rule Today and Files use. */
    val thing: ThingStatus get() = ThingStatus(connection, syncRunning = syncRunning, heldInBackground = heldInBackground)
    val overBle: Boolean get() = transport == TransportKind.BLE || transport == TransportKind.FAKE

    /** What the shared Device section reads. The LAN token itself never leaves the repository. */
    fun toConfigSnapshot(sensorRecord: SensorRecord?) = DeviceConfigSnapshot(
        address = address,
        name = name,
        connection = connection,
        transport = transport,
        info = info,
        config = config,
        wifiScan = wifiScan,
        lanSeen = onLan != null,
        lanEndpoint = onLan?.let { "${it.host?.hostAddress}:${it.port}" },
        lanDiscoveryError = lanDiscoveryError,
        hasLanToken = known?.hasLanToken == true,
        busy = busy,
        syncRunning = syncRunning,
        heldInBackground = heldInBackground,
        sensorRecord = sensorRecord,
    )
}

@HiltViewModel(assistedFactory = DeviceViewModel.Factory::class)
class DeviceViewModel @AssistedInject constructor(
    @param:ApplicationContext private val context: Context,
    manager: DeviceConnectionManager,
    @Assisted private val deviceAddress: String,
    private val transportFactory: TransportFactory,
    private val companionPresence: CompanionPresence,
    settings: AppSettings,
    knownDeviceDao: KnownDeviceDao,
    private val sensorInstallationDao: SensorInstallationDao,
    private val database: DatabaseGate,
    place: HostedPlaceOffer,
    @ApplicationScope private val appScope: CoroutineScope,
) : ViewModel() {
    private val repository = manager.controller(deviceAddress)
    private val enrolledDevice = knownDeviceDao.observeAll().map { devices -> devices.firstOrNull { it.address == deviceAddress } }
    val lanReconnectAvailable: StateFlow<Boolean> = combine(enrolledDevice, repository.lanDevices) { known, discovered ->
        hasLanReconnectTarget(known, discovered)
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), false)
    private val demoEndpoint = repository.isDemoAddress(deviceAddress)

    val sensorInstallation: StateFlow<SensorInstallation?> = sensorInstallationDao.observeCurrent(deviceAddress)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val sensorHistory: StateFlow<List<SensorInstallation>> = sensorInstallationDao.observeHistory(deviceAddress)
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), emptyList())

    @AssistedFactory
    interface Factory {
        fun create(deviceAddress: String): DeviceViewModel
    }

    private val localEvents = MutableSharedFlow<ScreenMessage>(extraBufferCapacity = 4)

    private val _launchRequests = MutableSharedFlow<IntentSender>(extraBufferCapacity = 1)

    /** System dialogs the route must launch (`StartIntentSenderForResult`), the companion association confirm. Read-only. */
    val launchRequests: SharedFlow<IntentSender> = _launchRequests.asSharedFlow()
    private val companionBusy = MutableStateFlow(false)

    /** Set while a companion setup dropped a Bluetooth session that should come back afterwards. */
    private var reconnectAfterCompanion: String? = null

    /**
     * Repository snackbar events plus local validation errors. A secret refused on LAN goes to the
     * shared controller instead, whose snackbar offers the Bluetooth reconnect.
     */
    val events: Flow<ScreenMessage> = merge(
        repository.events.screenMessages(),
        localEvents,
    )

    private val sessionCore = combine(
        repository.session,
        repository.connectionState,
        repository.info,
        repository.status,
        repository.config,
    ) { session, conn, info, status, config ->
        DeviceUiState(
            address = session?.address ?: deviceAddress,
            connection = conn,
            endpoint = session?.transport?.endpoint,
            info = info,
            status = status,
            config = config,
            isDemo = repository.isDemo || demoEndpoint,
            bonded = session?.address?.let { repository.isDemo || transportFactory.isBonded(it) } == true,
        )
    }
    private val core = combine(sessionCore, repository.displayName) { base, name -> base.copy(name = name) }

    private val lan = combine(repository.lanDevices, repository.lanDiscoveryError, repository.currentKnownDevice) { devices, err, known ->
        Triple(devices, err, known)
    }

    // The transport chip reads the repository's activeTransport flow, not the session object (see there).
    private val activity = combine(repository.busy, repository.sync, repository.activeTransport, repository.ownership) { busy, sync, transport, owner ->
        Activity(busy, sync.running, transport, owner == DeviceOwnership.BACKGROUND)
    }

    val uiState: StateFlow<DeviceUiState> = combine(
        core,
        repository.wifiScan,
        lan,
        activity,
        combine(settings.detailLevel, companionBusy) { a, b -> a to b },
    ) { base, scan, (lanDevices, lanErr, known), activity, (level, companionBusy) ->
        base.copy(
            transport = activity.transport,
            wifiScan = scan,
            known = known,
            onLan = base.info?.thing?.let { lanDevices[it] },
            lanDiscoveryError = lanErr,
            busy = activity.busy,
            syncRunning = activity.syncRunning,
            heldInBackground = activity.heldInBackground,
            detailLevel = level,
            companionSupported = companionPresence.supported && !base.isDemo,
            companionBusy = companionBusy,
        )
    }.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DeviceUiState())

    /** This phone's record of the fitted module, for the sticker card. */
    private val sensorRecord = combine(sensorInstallation, sensorHistory) { current, history ->
        current?.let { SensorRecord(it.serial, history.size) }
    }

    /**
     * The shared Device section over this repository. Pairing, Wi-Fi,
     * Sync over Wi-Fi, paired phones and the sticker card run through it, with its four
     * confirmations and its Wi-Fi join poll. Repository outcomes still arrive through [events].
     */
    private val configSource = RepositoryDeviceConfigSource(
        snapshot = combine(uiState, sensorRecord) { s, record -> s.toConfigSnapshot(record) }
            .stateIn(viewModelScope, SharingStarted.Eagerly, DeviceConfigSnapshot(address = deviceAddress)),
    )
    val controller = DeviceConfigController(viewModelScope, configSource, settings.detailLevel, refusals = RefusedConfirmations(settings::refusedConfirmed, settings::setRefusedConfirmed), place = place.ports, receipts = place.receipts)

    val naming = SensorNameController(viewModelScope, settings.nickname(deviceAddress)) { settings.setNickname(deviceAddress, it) }

    override fun onCleared() = naming.leave(appScope)

    fun disconnect() = repository.disconnect()

    /** Takes the sensor off this phone, at the end of *Give away*, as [TodayViewModel.forget] does. */
    fun forget() {
        naming.drop()
        appScope.launch { forgetWhenFree(repository.busy) { quiet -> repository.forget(deviceAddress, quiet) } }
    }

    private inner class RepositoryDeviceConfigSource(override val snapshot: StateFlow<DeviceConfigSnapshot>) : DeviceConfigSource {
        override val notices: Flow<DeviceConfigNotice> = repository.events.configNotices()

        override fun refreshConfig() = repository.refreshConfig()
        override suspend fun readConfig() = repository.readConfig()
        override suspend fun readLocation() = repository.readLocation()
        override suspend fun writeLocation(patch: ConfigPatch) = repository.writeLocation(patch)
        override suspend fun readSite() = repository.readSite()
        override suspend fun writeSite(patch: ConfigPatch) = repository.writeSite(patch)
        override suspend fun readBoardSettings() = repository.readBoardSettings()
        override suspend fun writeBoardSettings(patch: ConfigPatch) = repository.writeBoardSettings(patch)
        override suspend fun readUploadTarget() = repository.readUploadTarget()
        override suspend fun readUploadStatus() = repository.readUploadStatus()
        override suspend fun peekUploadStatus() = repository.peekUploadStatus()
        override suspend fun setClock() = repository.setClock()
        override suspend fun peekUploadGen() = repository.peekUploadGen()
        override suspend fun peekLocation() = repository.peekLocation()
        override suspend fun <T> onUploadLink(bluetoothOnly: Boolean, block: suspend (UploadLink) -> T): T = repository.withUploadSession(bluetoothOnly) { held, current ->
            block(boundUploadLink(held, { current() }, { session -> repository.readUploadGenOn(session) }) { session, patch -> repository.writeUploadOn(session, patch) })
        }

        override fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange) = repository.applyConfig(patch, change)

        override fun reboot() = repository.rebootAndReconnect()
        override fun scanWifi() = repository.startWifiScan()
        override fun clearWifiScan() = repository.clearWifiScan()
        override fun fetchToken() = repository.fetchToken()
        override fun rotateToken() = repository.rotateToken()
        override fun clearBonds() = repository.clearBonds()
        override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot = repository.applySensorConfig(patch)

        /** Room keeps the installation with the thing and device id from `INFO`. */
        override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) {
            val info = uiState.value.info
            val thing = checkNotNull(info?.thing) { "no thing in INFO" }
            sensorInstallationDao.record(
                SensorInstallation(
                    address = deviceAddress,
                    thing = thing,
                    deviceId = info.dev,
                    vendor = vendor,
                    model = model,
                    serial = serial,
                    batch = batch,
                    startedAtEpochMs = System.currentTimeMillis(),
                    source = source,
                ),
            )
        }

        override fun reconnect() = this@DeviceViewModel.reconnect()
        override fun reconnectOverBluetooth() = this@DeviceViewModel.reconnectOverBluetooth()
    }

    // ------------------------------------------------------------ auto-sync

    /** Flip the Room row; the scheduler observes the count and (un)registers the periodic work. */
    fun setAutoSync(enabled: Boolean) {
        val addr = uiState.value.address ?: return
        viewModelScope.launch {
            if (!database.attempt { repository.setAutoSync(addr, enabled) }) return@launch sayNotSaved()
            localEvents.tryEmit(
                ScreenMessage.Text(
                    if (enabled) {
                        context.getString(R.string.files_autosync_event_on, AutoSyncScheduler.PERIOD_MINUTES.toString())
                    } else {
                        context.getString(R.string.files_autosync_event_off)
                    }
                )
            )
        }
    }

    // ------------------------------------------------------ wake when nearby

    /**
     * Start the one-time Companion Device Manager association for this logger. The system dialog
     * needs the device to be advertising, which it is not while this phone holds its single BLE
     * connection — so a Bluetooth session is dropped first and restored after the dialog; a LAN
     * session stays. The [IntentSender] reaches the screen through [launchRequests].
     */
    fun setupCompanion() {
        val s = uiState.value
        val addr = s.address ?: return
        if (!s.companionSupported || s.companionBusy || s.busy || s.syncRunning) return
        companionBusy.value = true
        viewModelScope.launch {
            if (s.overBle && s.connection != ConnectionState.Disconnected) {
                reconnectAfterCompanion = addr
                repository.disconnectNow()
            }
            companionPresence.associate(
                addr,
                Dispatchers.Main.asExecutor(),
                onIntent = { sender ->
                    if (!_launchRequests.tryEmit(sender)) {
                        finishCompanion(addr, context.getString(R.string.msg_wake_no_dialog))
                    }
                },
                onError = { reason ->
                    Log.w("DeviceViewModel", "companion association failed ($reason)")
                    finishCompanion(addr, context.getString(R.string.msg_wake_failed))
                },
            )
        }
    }

    /** The system confirm dialog returned; [approved] when the user accepted the association. */
    fun onCompanionResult(approved: Boolean) {
        val addr = uiState.value.address ?: reconnectAfterCompanion ?: return
        viewModelScope.launch {
            if (!approved) {
                finishCompanion(addr, context.getString(R.string.msg_wake_cancelled))
                return@launch
            }
            val id = companionPresence.associationFor(addr)
            if (id == null) {
                finishCompanion(addr, context.getString(R.string.msg_wake_no_link))
                return@launch
            }
            val saved = startWatching(
                save = { database.attempt { repository.setCompanionAssociation(addr, id) } },
                observe = { companionPresence.observe(addr, id) },
                disassociate = { companionPresence.disassociate(addr, id) },
            )
            finishCompanion(addr, if (saved) context.getString(R.string.msg_wake_on) else notSaved(), ok = saved)
        }
    }

    /** Remove the association ("wake when nearby" off); the Auto-sync switch and periodic run are untouched. */
    fun removeCompanion() {
        val s = uiState.value
        val addr = s.address ?: return
        viewModelScope.launch {
            // The row first. While it cannot be saved the switch shows on, and the phone keeps watching.
            val saved = stopWatching(
                save = { database.attempt { repository.setCompanionAssociation(addr, null) } },
                disassociate = { companionPresence.disassociate(addr, s.known?.companionAssociationId) },
            )
            if (!saved) return@launch sayNotSaved()
            localEvents.tryEmit(ScreenMessage.Text(context.getString(R.string.msg_wake_off)))
        }
    }

    /** The switches read the saved row, so after a failed save they show its value again. */
    private suspend fun sayNotSaved() {
        localEvents.tryEmit(ScreenMessage.Text(notSaved(), isError = true))
    }

    private suspend fun notSaved(): String = UiText.of(SharedRes.string.setting_not_saved).load()

    private fun finishCompanion(addr: String, message: String, ok: Boolean = false) {
        companionBusy.value = false
        localEvents.tryEmit(ScreenMessage.Text(message, isError = !ok))
        reconnectAfterCompanion?.let { address ->
            reconnectAfterCompanion = null
            if (address == addr) repository.connect(address, name = null, demo = false, preference = TransportPreference.BLE_ONLY)
        }
    }

    // -------------------------------------------------------------- links

    private fun reconnectOverBluetooth() {
        val s = uiState.value
        val addr = s.address ?: return
        // No disconnect first. The connect replaces a Wi-Fi link itself, and keeps it when the phone cannot use Bluetooth.
        repository.connect(addr, name = null, demo = s.isDemo, preference = TransportPreference.BLE_ONLY)
    }

    fun reconnect() {
        repository.connect(deviceAddress, name = null, demo = demoEndpoint)
    }

    fun reconnectLanOnly() {
        repository.connect(deviceAddress, name = null, preference = TransportPreference.LAN_ONLY)
    }
}

/**
 * Turns wake when nearby on, the saved row first. A sensor already beside the phone is reported as soon
 * as the system watches it, and only a saved row lets that report start a sync. Once begun every step
 * finishes, also when the screen closes. False when the row could not be saved, and then the
 * association goes and nothing is watched.
 */
internal suspend fun startWatching(save: suspend () -> Boolean, observe: () -> Unit, disassociate: () -> Unit): Boolean = withContext(NonCancellable) {
    save().also { if (it) observe() else disassociate() }
}

/**
 * Turns wake when nearby off, the saved row first and then the system's side. Once begun both steps
 * finish, also when the screen closes. False when the row could not be saved, and then nothing changed.
 */
internal suspend fun stopWatching(save: suspend () -> Boolean, disassociate: () -> Unit): Boolean = withContext(NonCancellable) {
    save().also { if (it) disassociate() }
}

/** What the link is doing for the Device page: a command in flight, a transfer, the pipe and the owner. */
private data class Activity(val busy: Boolean, val syncRunning: Boolean, val transport: TransportKind?, val heldInBackground: Boolean)

private fun DeviceEvent.isSecretNeedsBluetooth(): Boolean =
    this is DeviceEvent.Error && message == DeviceMessage.SecretNeedsBluetooth

/** Repository events for the Device page snackbar. A secret refused on LAN is left to [configNotices]. */
internal fun Flow<DeviceEvent>.screenMessages(): Flow<ScreenMessage> =
    filterNot { it.isSecretNeedsBluetooth() }.map(ScreenMessage::Device)

/** The secret refused on LAN, as the shared controller's notice that offers the Bluetooth reconnect. */
internal fun Flow<DeviceEvent>.configNotices(): Flow<DeviceConfigNotice> =
    filter { it.isSecretNeedsBluetooth() }.map { DeviceConfigNotice.Device(DeviceMessage.SecretNeedsBluetooth) }
