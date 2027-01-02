package space.opensensor

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.data.DeviceMessage
import space.opensensor.data.DeviceMessage.Command
import space.opensensor.data.DeviceMessage.ConfigChange
import space.opensensor.data.DeviceMessage.TokenRotation
import space.opensensor.data.WifiScanState
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.DeviceErrorException
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.ble.InvalidConfigException
import space.opensensor.data.ble.SecretNeedsBluetoothException
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.ble.WifiUnavailableException
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.sync.GpsSights
import space.opensensor.data.sync.ThingPlaces
import space.opensensor.data.sync.recordFrom
import space.opensensor.device.DeviceConfigNotice
import space.opensensor.device.DeviceConfigSnapshot
import space.opensensor.device.DeviceConfigSource
import space.opensensor.device.UploadLink
import space.opensensor.device.boundUploadLink
import space.opensensor.link.UnavailableKind
import kotlin.time.Clock

/** The Swift verbs Device settings uses. Only ids cross, the token stays in the Keychain. */
internal class DeviceConfigLinks(
    /** The open connection's link to the sensor with this hardware id, or null when it is not connected. */
    val openConfigLink: (String) -> IosLink?,
    /**
     * The open Bluetooth link to the sensor with this hardware id, never the Wi-Fi one, or null. A
     * passphrase or PIN patch borrows only this one (#155).
     */
    val openBluetoothLink: (String) -> IosLink?,
    /**
     * Reads the Wi-Fi access token over Bluetooth into the Keychain, the Device settings Save Wi-Fi
     * access. Swift marks Wi-Fi access busy before returning when it started.
     */
    val saveWifiAccess: () -> Unit,
    /** Drops the Keychain token and any Wi-Fi session of this hardware id, after a rotation. */
    val forgetWifiAccess: (String) -> Unit,
    /** The user's open, which cancels Collect all first. For the Reconnect buttons only. */
    val connect: (String) -> Unit,
    /** Explicit bonded Bluetooth recovery, even while this sensor has an authenticated LAN link. */
    val connectBluetooth: (String) -> Unit,
    /** Opens the peripheral without touching Collect all. Swift refuses it while a request holds another link. */
    val reopen: (String) -> Unit,
    val disconnect: () -> Unit,
    /** Browses for sensors on Wi-Fi, which shows the local network prompt the first time. */
    val scanLan: () -> Unit,
    /** The VisionKit sticker scanner, or null where the hardware has none. See [ScanSticker]. */
    val scanSticker: ScanSticker?,
)

/**
 * The iOS side of the shared Device settings (`:feature:device`) for one Bluetooth peripheral.
 * Swift owns the peripheral and hands out the connection's [IosLink] through
 * [DeviceConfigLinks.openConfigLink]. Every config request runs on a config lease of it, refused at
 * once while a sync holds the link, and ending the lease runs the companion's settle step, so a
 * queued Collect all, Auto-sync or idle close goes on afterwards.
 * Frames go through the redacting recorder Debug shows. The Wi-Fi access token is read and stored
 * by Swift, so it never reaches Kotlin.
 */
internal class IosDeviceConfigSource(
    private val address: String,
    private val state: CompanionState,
    private val devices: DevicesBridge,
    private val links: DeviceConfigLinks,
    private val scope: CoroutineScope,
    /** Each fixed Thing's saved cell, for its pin on Discover (#226). Only the cell, never coordinates. */
    private val places: ThingPlaces,
) : DeviceConfigSource {
    private val lent = Mutex()
    private val config = MutableStateFlow<ConfigSnapshot?>(null)
    private val wifiScan = MutableStateFlow<WifiScanState>(WifiScanState.Idle)
    private val working = MutableStateFlow(false)
    private val _notices = MutableSharedFlow<DeviceConfigNotice>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    /** This sensor's hardware id from the authenticated LAN session or the open Bluetooth link. */
    private fun device(): String? =
        state.info?.dev?.takeIf { state.connected && state.selectedId.equals(address, ignoreCase = true) }
            ?: state.connectedLanForThing(devices.thingFor(address))?.let { state.lanInfo[it]?.dev }

    private val companion = snapshotFlow {
        val lan = state.connectedLanForThing(devices.thingFor(address))
        val lanInfo = lan?.let(state.lanInfo::get)
        val bleReady = state.connected && state.selectedId.equals(address, ignoreCase = true)
        val ready = lanInfo != null || bleReady
        val info = state.info.takeIf { bleReady } ?: lanInfo
        CompanionView(
            ready = ready,
            connection = SensorLink.state(
                ready = ready,
                pairingLost = state.failedId.equals(address, ignoreCase = true),
                connecting = state.reconnectingId.equals(address, ignoreCase = true) ||
                    state.selectedId.equals(address, ignoreCase = true),
                refused = state.identityRefusal(address, devices.thingFor(address)),
            ),
            info = info,
            transport = if (bleReady) TransportKind.BLE else TransportKind.LAN,
            lanSeen = lan != null || (info != null && info.thing in state.lanThings.values),
            busy = state.wifiAccessBusy || state.today.busy || (lan?.let { state.lanSessions[it]?.busy } == true),
            syncRunning = state.syncBusy || (lan?.let { state.lanSessions[it]?.busy } == true),
            heldInBackground = state.heldInBackground(address, devices.thingFor(address)),
        )
    }

    override val snapshot: StateFlow<DeviceConfigSnapshot> = combine(
        companion,
        config,
        wifiScan,
        working,
        devices.wifiAccessDevices,
    ) { view, cfg, scan, busy, withAccess ->
        DeviceConfigSnapshot(
            address = address,
            name = devices.nameFor(address),
            connection = view.connection,
            transport = view.transport,
            info = view.info,
            config = cfg.takeIf { view.ready },
            wifiScan = scan,
            lanSeen = view.lanSeen,
            hasLanToken = view.info?.dev?.lowercase()?.let { it in withAccess } == true,
            busy = busy || view.busy,
            syncRunning = view.syncRunning,
            heldInBackground = view.heldInBackground,
        )
    }.stateIn(scope, SharingStarted.Eagerly, DeviceConfigSnapshot(address = address, name = devices.nameFor(address), transport = TransportKind.BLE))

    override val notices: Flow<DeviceConfigNotice> = _notices.asSharedFlow()

    /** A device outcome for the snackbar, worded by the shared mapping. */
    private fun tell(message: DeviceMessage) {
        _notices.tryEmit(DeviceConfigNotice.Device(message))
    }

    override fun refreshConfig() {
        scope.launch {
            // Quiet while the link is lent elsewhere. The Wi-Fi poll calls this every few seconds.
            val result = try {
                borrow { it.getConfig() }
            } catch (e: CancellationException) {
                throw e
            } catch (_: DeviceErrorException) {
                tell(DeviceMessage.CommandRejected(Command.GET_CONFIG))
                return@launch
            } catch (_: Exception) {
                tell(DeviceMessage.CommandFailed(Command.GET_CONFIG))
                return@launch
            }
            if (result != null) config.value = result
        }
    }

    override suspend fun readConfig(): ConfigSnapshot {
        if (state.syncBusy) throw IllegalStateException("a sync holds the link")
        return borrow { it.getConfig() }?.also { config.value = it } ?: throw IllegalStateException("link busy")
    }

    override fun applyConfig(patch: ConfigPatch, change: ConfigChange) {
        command(Command.SET_CONFIG, bluetoothOnly = patch.carriesSecret) { session ->
            val snap = session.setConfig(patch)
            config.value = snap
            tell(DeviceMessage.ConfigSaved(change, snap.rebootRequired))
        }
    }

    override fun clearBonds() = applyConfig(ConfigPatch.build { clearBonds() }, ConfigChange.BONDS_CLEARED)

    override fun reboot() {
        if (state.syncBusy) {
            tell(DeviceMessage.Busy)
            return
        }
        command(Command.REBOOT) { session ->
            val frame = session.reboot()
            tell(DeviceMessage.Rebooting)
            scope.launch {
                delay(frame.delayMs.toLong().coerceIn(REBOOT_MIN_MS, REBOOT_MAX_MS))
                // Only this sensor's link. The user may have opened another one meanwhile.
                withContext(Dispatchers.Main) { if (state.selectedId.equals(address, ignoreCase = true)) links.disconnect() }
                delay(REBOOT_RECONNECT_DELAY_MS)
                withContext(Dispatchers.Main) {
                    if (shouldReopenAfterRestart(address, state.selectedId, devices.collectAllRunning)) links.reopen(address)
                }
            }
        }
    }

    override fun scanWifi() {
        if (wifiScan.value is WifiScanState.Scanning) return
        scope.launch {
            wifiScan.value = WifiScanState.Scanning
            wifiScan.value = try {
                val r = borrow { it.wifiScan() }
                if (r == null) {
                    tell(DeviceMessage.Busy)
                    WifiScanState.Idle
                } else {
                    WifiScanState.Done(r.accessPoints.sortedByDescending { it.rssi }, now())
                }
            } catch (e: CancellationException) {
                throw e
            } catch (_: WifiUnavailableException) {
                WifiScanState.Failed("WIFI_SCAN unavailable", unavailable = true)
            } catch (e: DeviceErrorException) {
                WifiScanState.Failed(e.message ?: "WIFI_SCAN rejected", unavailable = false)
            } catch (e: Exception) {
                WifiScanState.Failed("WIFI_SCAN failed (${e.message})", unavailable = false)
            }
        }
    }

    override fun clearWifiScan() {
        wifiScan.value = WifiScanState.Idle
    }

    override fun fetchToken() {
        scope.launch {
            tell(
                when (readToken()) {
                    null -> DeviceMessage.Busy
                    true -> DeviceMessage.LanTokenStored
                    false -> DeviceMessage.CommandFailed(Command.GET_TOKEN)
                },
            )
        }
    }

    override fun rotateToken() {
        // GET_TOKEN is granted only through bonded Bluetooth. Without that live link, rotating
        // here would invalidate this phone's only LAN credential before it could save a new one.
        if (!state.connected || !state.selectedId.equals(address, ignoreCase = true)) {
            tell(DeviceMessage.Busy)
            return
        }
        command(Command.ROTATE_TOKEN) { session ->
            config.value = session.setConfig(ConfigPatch.build { rotateToken() })
            // The old token is dead on the sensor. Drop it, then read the new one over Bluetooth.
            device()?.let { id -> withContext(Dispatchers.Main) { links.forgetWifiAccess(id) } }
            scope.launch { tell(DeviceMessage.TokenRotated(if (readToken() == true) TokenRotation.STORED else TokenRotation.FETCH_LATER)) }
        }
    }

    override suspend fun readLocation(): DeviceConfig? {
        if (state.syncBusy) throw IllegalStateException("a sync holds the link")
        val result = borrow { recordPlace(it.getLocationPage()) ?: LOCATION_UNSUPPORTED } ?: throw IllegalStateException("link busy")
        return result.takeUnless { it === LOCATION_UNSUPPORTED }
    }

    override suspend fun writeLocation(patch: ConfigPatch): DeviceConfig? {
        if (state.syncBusy || working.value) throw IllegalStateException("link busy")
        working.value = true
        try {
            val result = borrow {
                config.value = it.setConfig(patch)
                recordPlace(it.getLocationPage()) ?: LOCATION_UNSUPPORTED
            } ?: throw IllegalStateException("link busy")
            return result.takeUnless { it === LOCATION_UNSUPPORTED }
        } finally { working.value = false }
    }

    /** `SET_TIME` with the clock of this phone, also when the board has one. */
    override suspend fun setClock(): Boolean {
        if (state.syncBusy || working.value) throw IllegalStateException("link busy")
        working.value = true
        try {
            return borrow { it.synchronizeClock() != null } ?: throw IllegalStateException("link busy")
        } finally { working.value = false }
    }

    override suspend fun readSite(): space.opensensor.model.ThingSite? {
        if (state.syncBusy) throw IllegalStateException("a sync holds the link")
        val result = borrow { it.getSite() ?: SITE_UNSUPPORTED } ?: throw IllegalStateException("link busy")
        return result.takeUnless { it === SITE_UNSUPPORTED }
    }

    /** The owner site keys in their own `SET_CONFIG`, then pages 5 and 6 read back. Only Save calls this. */
    override suspend fun writeSite(patch: ConfigPatch): space.opensensor.model.ThingSite? {
        require(patch.isSite) { "only owner site keys" }
        if (state.syncBusy || working.value) throw IllegalStateException("link busy")
        working.value = true
        try {
            val result = borrow {
                config.value = it.setConfig(patch)
                it.getSite() ?: SITE_UNSUPPORTED
            } ?: throw IllegalStateException("link busy")
            return result.takeUnless { it === SITE_UNSUPPORTED }
        } finally { working.value = false }
    }

    /** Page 7, the keys the board template declares. Read only when the template declares one. */
    override suspend fun readBoardSettings(): space.opensensor.data.protocol.BoardSettings? {
        if (state.syncBusy) throw IllegalStateException("a sync holds the link")
        return borrow { it.getBoardSettings() } ?: throw IllegalStateException("link busy")
    }

    /** Declared board keys in their own `SET_CONFIG`, then page 7 read back. Only a confirmed user action calls this. */
    override suspend fun writeBoardSettings(patch: ConfigPatch): space.opensensor.data.protocol.BoardSettings? {
        require(patch.keys.none { ConfigFields.isReserved(it) || it in ConfigFields.SECRET_KEYS }) { "only declared board keys" }
        if (state.syncBusy || working.value) throw IllegalStateException("link busy")
        working.value = true
        try {
            return borrow {
                config.value = it.setConfig(patch)
                it.getBoardSettings()
            } ?: throw IllegalStateException("link busy")
        } finally { working.value = false }
    }

    /** Pages 8, 9, 10 and 12, or null when the board offers no upload. */
    override suspend fun readUploadTarget(): space.opensensor.data.protocol.UploadTarget? {
        if (state.syncBusy) throw IllegalStateException("a sync holds the link")
        val result = borrow { it.getUploadTarget() ?: UPLOAD_UNSUPPORTED } ?: throw IllegalStateException("link busy")
        return result.takeUnless { it === UPLOAD_UNSUPPORTED }
    }

    /** Page 11, the uploader status and the last test. */
    override suspend fun readUploadStatus(): space.opensensor.data.protocol.UploadStatus? {
        if (state.syncBusy) throw IllegalStateException("a sync holds the link")
        return borrow { it.getUploadStatus() } ?: throw IllegalStateException("link busy")
    }

    /** Page 11 for a card left open. A command that starts meanwhile waits in [lent] for the one read. */
    override suspend fun peekUploadStatus(): space.opensensor.data.protocol.UploadStatus? =
        if (state.syncBusy || working.value || lent.isLocked) null else borrow { it.getUploadStatus() }

    /** `gen` of page 8, in the way of [peekUploadStatus]. */
    override suspend fun peekUploadGen(): Long? =
        if (state.syncBusy || working.value || lent.isLocked) null else borrow { it.getUploadGen() }

    /** Page 1 for a GPS line left open, in the way of [peekUploadStatus]. It saves no area and tells the setup watch nothing. */
    override suspend fun peekLocation(): DeviceConfig? {
        if (state.syncBusy || working.value || lent.isLocked) return null
        val page = borrow { it.getLocationPage() ?: LOCATION_UNSUPPORTED }
        if (page != null && page !== LOCATION_UNSUPPORTED) recordSight(page, now())
        return page
    }

    /**
     * Borrows one link for a whole upload plan and holds it to the commit or discard, as the board
     * binds a draft to the link that opened it. With [bluetoothOnly], set for a plan with a key, only
     * the Bluetooth link is lent. Before each request the plan asks which link a new request would take
     * now, Wi-Fi first, and stops when that is not the held one, so it never follows a Wi-Fi link that
     * opened and never goes on over Bluetooth after its Wi-Fi link closed. [DeviceSession.setConfig]
     * checks the lent link again. Only a user action in the Cloud upload card calls this. The values
     * are never logged.
     */
    override suspend fun <T> onUploadLink(bluetoothOnly: Boolean, block: suspend (UploadLink) -> T): T {
        if (state.syncBusy || working.value) throw IllegalStateException("link busy")
        working.value = true
        try {
            val held = lent.withLock {
                val id = device() ?: return@withLock null
                val pick: suspend () -> IosLink? = { withContext(Dispatchers.Main) { configLinkFor(id, bluetoothOnly, links.openConfigLink, links.openBluetoothLink) } }
                val link = pick() ?: if (bluetoothOnly) throw SecretNeedsBluetoothException(TransportKind.LAN) else return@withLock null
                try {
                    link.leased(LeaseKind.CONFIG) { session ->
                        Held(block(boundUploadLink(link, pick, { session.getUploadGen() }) { _, patch -> config.value = session.setConfig(patch) }))
                    }
                } catch (_: LeaseRefusedException) {
                    null
                }
            } ?: throw IllegalStateException("link busy")
            return held.value
        } finally { working.value = false }
    }

    /**
     * Keeps this sensor's Discover pin in step with the location [page] it returned, and tells the
     * setup watch what page 1 says now (#272).
     */
    private suspend fun recordPlace(page: DeviceConfig?): DeviceConfig? {
        val thing = devices.thingFor(address)
        val read = now()
        if (page != null && !thing.isNullOrBlank()) places.recordFrom(thing, page, read)
        if (page != null) recordSight(page, read)
        if (page != null) devices.setup.pageRead(address, page, read)
        return page?.takeIf { it.location != null }
    }

    /** What a location [page] says to the GPS line, never where. */
    private fun recordSight(page: DeviceConfig, read: Long) {
        val thing = devices.thingFor(address)
        if (thing.isNullOrBlank()) return
        val lan = state.connectedLanForThing(thing)
        val bluetooth = state.connected && state.selectedId.equals(address, ignoreCase = true)
        val status = if (lan != null) state.lanStatus[lan] else state.status.takeIf { bluetooth }
        val statusAt = if (lan != null) state.lanStatusAtEpochMs[lan] else state.statusAtEpochMs.takeIf { bluetooth }
        GpsSights.shared.record(thing, page, read, status?.upSeconds, statusAt)
    }

    override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot {
        if (state.syncBusy) throw IllegalStateException("a sync holds the link")
        return borrow(bluetoothOnly = patch.carriesSecret) { it.setConfig(patch) }?.also { config.value = it } ?: throw IllegalStateException("link busy")
    }

    /** iOS keeps no sensor history of its own yet. The board's echoed identity is the record. */
    override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) = Unit

    override fun reconnect() = links.connect(address)

    private var bluetoothWatch: Job? = null

    /**
     * Opens Bluetooth beside the Wi-Fi session. While Wi-Fi is open the page shows a working sensor, so a
     * Bluetooth link that does not open is said here. Called on the main thread, as Swift owns the radio.
     */
    override fun reconnectOverBluetooth() {
        links.connectBluetooth(address)
        bluetoothWatch?.cancel()
        // With the radio on, Swift starts at once or leaves the link to the work that holds it.
        val started = state.bluetoothOpen(address).let { it == BluetoothOpen.READY || it == BluetoothOpen.OPENING }
        if (state.bluetoothAvailable && !started) {
            tell(DeviceMessage.Busy)
            backToWifi()
            return
        }
        bluetoothWatch = scope.launch {
            var began = started
            val end = snapshotFlow { state.bluetoothOpen(address) }
                .onEach { if (it == BluetoothOpen.OPENING) began = true }
                .first { it != BluetoothOpen.OPENING && (began || it != BluetoothOpen.NONE) }
            when (end) {
                BluetoothOpen.ACCESS_DENIED -> _notices.tryEmit(DeviceConfigNotice.Words(CompanionNotice.BLUETOOTH_DENIED.text))
                BluetoothOpen.RADIO_OFF -> tell(DeviceMessage.BluetoothUnavailable(UnavailableKind.RADIO_OFF))
                BluetoothOpen.PAIRING_LOST -> tell(DeviceMessage.PairingRepair)
                BluetoothOpen.REFUSED -> state.identityRefusal(address, devices.thingFor(address))?.let(::tell)
                BluetoothOpen.FAILED -> tell(DeviceMessage.BluetoothNotReached)
                // Open now, or the person disconnected or left the page.
                BluetoothOpen.READY, BluetoothOpen.OPENING, BluetoothOpen.NONE -> return@launch
            }
            withContext(Dispatchers.Main) { backToWifi() }
        }
    }

    /** Bluetooth did not open. The page goes on over its open Wi-Fi session, also after a return to the app. */
    private fun backToWifi() {
        if (state.connectedLanForThing(devices.thingFor(address)) != null) links.connect(address)
    }

    /**
     * One device-changing request at a time over a lent link. A refused lend is [DeviceMessage.Busy].
     * A firmware rejection is [DeviceMessage.ConfigKeyRejected] for a named key, else
     * [DeviceMessage.CommandRejected]. Anything else is [DeviceMessage.CommandFailed].
     */
    private fun command(cmd: Command, bluetoothOnly: Boolean = false, block: suspend (DeviceSession) -> Unit) {
        if (working.value) {
            tell(DeviceMessage.Busy)
            return
        }
        working.value = true
        scope.launch {
            try {
                if (borrow(bluetoothOnly, block) == null) tell(DeviceMessage.Busy)
            } catch (e: CancellationException) {
                throw e
            } catch (_: SecretNeedsBluetoothException) {
                tell(DeviceMessage.SecretNeedsBluetooth)
            } catch (e: InvalidConfigException) {
                tell(DeviceMessage.ConfigKeyRejected(e.key))
            } catch (_: DeviceErrorException) {
                tell(DeviceMessage.CommandRejected(cmd))
            } catch (_: Exception) {
                tell(DeviceMessage.CommandFailed(cmd))
            } finally {
                working.value = false
            }
        }
    }

    /**
     * Asks Swift to read the Wi-Fi access token into the Keychain and waits for the outcome. Null when
     * Swift could not start (the link is busy), else whether the token was stored.
     */
    private suspend fun readToken(): Boolean? {
        val started = lent.withLock {
            withContext(Dispatchers.Main) {
                links.saveWifiAccess()
                state.wifiAccessBusy
            }
        }
        if (!started) return null
        val done = withTimeoutOrNull(TOKEN_TIMEOUT_MS) { snapshotFlow { state.wifiAccessBusy }.first { !it } }
        return done != null && state.wifiAccessStored
    }

    /**
     * Runs [block] on a config lease of the connection's link. Null when not connected or a sync holds
     * it. With [bluetoothOnly] only the Bluetooth link is lent, and a sensor reachable only over Wi-Fi
     * throws [SecretNeedsBluetoothException]. [DeviceSession.setConfig] checks the lent link again.
     */
    private suspend fun <T> borrow(bluetoothOnly: Boolean = false, block: suspend (DeviceSession) -> T): T? = lent.withLock {
        val id = device() ?: return@withLock null
        val link = withContext(Dispatchers.Main) { configLinkFor(id, bluetoothOnly, links.openConfigLink, links.openBluetoothLink) }
            ?: if (bluetoothOnly) throw SecretNeedsBluetoothException(TransportKind.LAN) else return@withLock null
        try {
            link.leased(LeaseKind.CONFIG, block)
        } catch (_: LeaseRefusedException) {
            null
        }
    }

    private fun now(): Long = Clock.System.now().toEpochMilliseconds()

    private data class CompanionView(
        val ready: Boolean,
        val connection: ConnectionState,
        val info: DeviceInfo?,
        val transport: TransportKind,
        val lanSeen: Boolean,
        val busy: Boolean,
        val syncRunning: Boolean,
        val heldInBackground: Boolean,
    )

    private companion object {
        const val REBOOT_MIN_MS = 100L
        const val REBOOT_MAX_MS = 5_000L

        /** The same wait Android takes before reconnecting after a restart. */
        const val REBOOT_RECONNECT_DELAY_MS = 6_000L

        /** Swift gives up on the token after 15 s. A little more covers its notice. */
        const val TOKEN_TIMEOUT_MS = 20_000L
    }
}

/**
 * The link a config request borrows. Any open link, Wi-Fi first as Swift orders it, or with
 * [bluetoothOnly] the Bluetooth link alone, so a secret never rides the LAN socket the general
 * selector prefers (#155).
 */
internal fun <L : Any> configLinkFor(id: String, bluetoothOnly: Boolean, anyLink: (String) -> L?, bluetoothLink: (String) -> L?): L? =
    if (bluetoothOnly) bluetoothLink(id) else anyLink(id)

/**
 * Whether the restart's reconnect may open [address] again. Only when the link still points at it,
 * or nothing holds the one Bluetooth link and Collect all is not running. An Auto-sync step holds a
 * selected link, so it counts as held. Another sensor the user opened meanwhile keeps its link.
 */
internal fun shouldReopenAfterRestart(address: String, selectedId: String?, collectAllRunning: Boolean): Boolean =
    selectedId.equals(address, ignoreCase = true) || (selectedId == null && !collectAllRunning)

private val LOCATION_UNSUPPORTED = DeviceConfig()
private val UPLOAD_UNSUPPORTED = space.opensensor.data.protocol.UploadTarget()

/** The answer of a borrowed block, so a null answer is not read as busy. */
private class Held<T>(val value: T)

/** Stands for a board without site keys inside [DeviceConfigBridge.borrow], whose null means busy. */
private val SITE_UNSUPPORTED = space.opensensor.model.ThingSite()
