package space.opensensor

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import space.opensensor.collection.SyncEndReason
import space.opensensor.data.DeviceContinuityPolicy
import space.opensensor.data.DeviceMessage
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.lan.LanServiceMatch
import space.opensensor.data.protocol.DeviceGatt
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.protocol.LanProtocol
import space.opensensor.data.protocol.LiveSample
import space.opensensor.data.protocol.ProtoGate
import space.opensensor.data.protocol.requireProto3
import space.opensensor.family.air.NowReading
import space.opensensor.permissions.AccessStatus
import space.opensensor.permissions.IosAuthorization
import space.opensensor.strings.UiText
import space.opensensor.strings.resources.Res
import space.opensensor.strings.resources.companion_ble_disconnected_recording
import space.opensensor.strings.resources.companion_connecting_pin
import space.opensensor.strings.resources.companion_info_invalid
import space.opensensor.strings.resources.companion_lan_denied
import space.opensensor.strings.resources.companion_lan_found
import space.opensensor.strings.resources.companion_lan_looking
import space.opensensor.strings.resources.companion_lan_none
import space.opensensor.strings.resources.companion_lan_unavailable
import space.opensensor.strings.resources.companion_lan_waiting
import space.opensensor.strings.resources.companion_live
import space.opensensor.strings.resources.companion_live_unreadable
import space.opensensor.strings.resources.companion_status_unreadable
import space.opensensor.strings.resources.now_waiting
import space.opensensor.strings.text
import kotlin.time.Clock

/**
 * One scan result. [name] is the one the advert carried, null when it had none. [heldName] is the one CoreBluetooth keeps,
 * which can be from before a reflash. [advertFlags] is the advert flags byte, null without service data. [seenMs] is when it was heard.
 */
internal data class NearbyDevice(val id: String, val name: String?, val rssi: Int, val advertFlags: Int? = null, val seenMs: Long? = null, val heldName: String? = null) {
    /** The name for a list, with [saved] as the one this phone keeps for the sensor. */
    fun shownName(saved: String?): String? = name ?: saved ?: heldName
}

/**
 * Main-thread callbacks from the native BLE adapter. Never contains pairing or Wi-Fi secrets.
 * Messages are [UiText]. The state picks a `:ui:strings` key and the screen resolves the words.
 * Link, Bluetooth and Wi-Fi access events arrive as a [CompanionNotice] or a [SyncResult], so Swift
 * never words what the user reads. The String overloads stay internal for the shared tests.
 */
class CompanionState {
    /** When each push arrived. Tests set a fixed clock. */
    internal var clock: () -> Long = { Clock.System.now().toEpochMilliseconds() }

    internal var devices by mutableStateOf<List<NearbyDevice>>(emptyList())
        private set
    internal var scanning by mutableStateOf(false)
        private set
    internal var bluetoothAvailable by mutableStateOf(false)
        private set

    /** Bluetooth authorization as the shared policy reads it. Not determined until the first tap. */
    internal var bluetoothAccess by mutableStateOf(AccessStatus.NOT_DETERMINED)
        private set

    /** True only while the central manager reports the radio powered off. */
    internal var bluetoothPoweredOff by mutableStateOf(false)
        private set

    /** Bluetooth is allowed and on, so a sensor whose page opens may connect over it. */
    internal val bluetoothReady: Boolean get() = bluetoothAccess == AccessStatus.GRANTED && !bluetoothPoweredOff
    internal var message by mutableStateOf<UiText>(UiText.None)
        private set
    internal var selectedId by mutableStateOf<String?>(null)
        private set
    internal var connected by mutableStateOf(false)
        private set
    internal var info by mutableStateOf<DeviceInfo?>(null)
        private set
    internal var status by mutableStateOf<DeviceStatus?>(null)
        private set

    /** The last STATUS body as it arrived, for the Debug screen, and when it arrived. */
    internal var statusRaw by mutableStateOf<String?>(null)
        private set
    internal var statusAtEpochMs by mutableStateOf<Long?>(null)
        private set
    internal var live by mutableStateOf<LiveSample?>(null)
        private set

    /** When the live reading arrived, not when a screen looked. */
    internal var liveAtEpochMs by mutableStateOf<Long?>(null)
        private set

    /**
     * The sensor whose Bluetooth link dropped while a run holds it. The shared controller dials it
     * again, so My devices shows it reconnecting until the link is back or the run ends.
     */
    internal var reconnectingId by mutableStateOf<String?>(null)
        private set

    /** The sensor whose bond is gone, until a new connection starts. It needs pairing again. */
    internal var failedId by mutableStateOf<String?>(null)
        private set

    /**
     * The sensor whose Bluetooth connection closed before INFO passed, for any reason but the user's
     * own Disconnect, until a new connection starts. Setup shows it unreachable instead of waiting.
     */
    internal var closedId by mutableStateOf<String?>(null)
        private set

    /** The sensor whose INFO reported a `proto` below 3, until a new connection starts. */
    internal var outdatedId by mutableStateOf<String?>(null)
        private set

    /** The sensor whose identity Bluetooth refused as different hardware, until a new connection starts. */
    internal var refusedId by mutableStateOf<String?>(null)
        private set

    /** The things whose hardware id was new over Wi-Fi, until Wi-Fi opens them or Bluetooth accepts or refuses the board. */
    private var lanRefusedThings by mutableStateOf<Set<String>>(emptySet())

    /** The Wi-Fi service [name] answered with a new hardware id. Only Bluetooth may accept it, so a page says so when that fails. */
    fun lanIdentityRefused(name: String) {
        lanThings[name]?.takeIf { it.isNotEmpty() }?.let { lanRefusedThings = lanRefusedThings + it }
    }

    /** Why the board of this sensor was refused, or null. What Bluetooth said counts first. */
    internal fun identityRefusal(address: String, thing: String?): DeviceMessage? = when {
        refusedId.equals(address, ignoreCase = true) -> DeviceMessage.IdentityRejected(DeviceContinuityPolicy.Reason.HARDWARE_CHANGED)
        thing != null && thing in lanRefusedThings -> DeviceMessage.IdentityRejected(DeviceContinuityPolicy.Reason.HARDWARE_CHANGE_REQUIRES_BLE)
        else -> null
    }

    /** True while an Auto-sync step owns the Bluetooth link. */
    internal var bluetoothBackground by mutableStateOf(false)
        private set

    /** When the last Bluetooth sync started and ended, as they happened. */
    internal var syncStartedAtEpochMs by mutableStateOf<Long?>(null)
        private set
    internal var syncFinishedAtEpochMs by mutableStateOf<Long?>(null)
        private set

    /** The Now reading of [live], read through the bundled template of [info]. Waiting until both exist. */
    internal val reading: NowReading get() = NowReading.of(DeviceCapabilities.from(info).reading(live))

    internal var lanDevices by mutableStateOf<List<String>>(emptyList())
        private set

    /**
     * The known thing of each Wi-Fi service name, matched by its TXT `thash` ([lanThing]). An
     * unmatched service maps to an empty text.
     */
    internal var lanThings by mutableStateOf<Map<String, String>>(emptyMap())
        private set

    /** The Things this phone knows, saved records and Keychain credentials. [DevicesBridge] sets it. */
    internal var knownThings: () -> Collection<String> = { emptyList() }

    /** The Thing saved for a peripheral id, or null. [DevicesBridge] sets it. */
    internal var knownThingOf: (String) -> String? = { null }

    /**
     * The known Thing whose hash is the TXT [thash] of a `_ossync._tcp` service, or null. TXT carries
     * only `proto`, `thash` and `fw` (#172), and HELLO confirms the Thing after the token. Null also
     * for a missing or malformed [thash], which Swift then skips.
     */
    fun lanThing(thash: String?): String? = LanServiceMatch.matchHash(thash, knownThings())

    /** True for a well formed TXT `thash`, eight lowercase hex digits. */
    fun isThingHash(thash: String?): Boolean = LanProtocol.isThingHash(thash)
    internal var lanScanning by mutableStateOf(false)
        private set
    internal var lanMessage by mutableStateOf<UiText>(UiText.None)
        private set

    /** True only after iOS reports the Local Network policy denial (TN3179), never for plain waiting. */
    internal var lanAccessDenied by mutableStateOf(false)
        private set

    /** Local network has no status API on iOS, so it stays unknown until the policy denial. */
    internal val lanAccess: AccessStatus get() = IosAuthorization.localNetwork(policyDenied = lanAccessDenied)

    /** A Wi-Fi access request is in flight over Bluetooth. It is quiet, nothing shows it. */
    internal var wifiAccessBusy by mutableStateOf(false)
        private set

    /** Whether the last Wi-Fi access request stored a token. Developer Get token reads it. */
    internal var wifiAccessStored by mutableStateOf(false)
        private set
    internal var lanSessions by mutableStateOf<Map<String, LanSessionState>>(emptyMap())
        private set

    /** Narrow Swift bridge for an already authenticated Wi-Fi session. */
    fun isLanConnected(name: String): Boolean = lanSessions[name]?.connected == true
    internal var lanPaused by mutableStateOf<Set<String>>(emptySet())
        private set

    /** File collection only, distinct from a busy LAN handshake or a short command. */
    internal var lanRuns by mutableStateOf<Map<String, LanRunState>>(emptyMap())
        private set

    fun lanSyncStarted(name: String) {
        lanRuns = lanRuns + (
            name to LanRunState(
                thing = lanInfo[name]?.thing,
                running = true,
                startedAtEpochMs = clock(),
            )
            )
    }

    fun lanSyncStopped(name: String) {
        val run = lanRuns[name]?.takeIf { it.running } ?: return
        lanRuns = lanRuns + (name to run.copy(running = false, interrupted = true, finishedAtEpochMs = clock()))
    }

    /** The things the phone holds a ready link to now, the Bluetooth one and every LAN session, for Discover's Live (#273). */
    internal fun linkedThings(): Set<String> = buildSet {
        info?.thing?.takeIf { connected }?.let(::add)
        lanInfo.forEach { (name, lan) -> if (lanSessions[name]?.connected == true) lan.thing?.let(::add) }
    }

    internal fun connectedLanForThing(thing: String?): String? =
        thing?.let { wanted ->
            lanInfo.entries.firstOrNull { (name, info) ->
                info.thing == wanted && lanSessions[name]?.connected == true
            }?.key
        }
    fun lanCollectionPaused(name: String, paused: Boolean) {
        lanPaused = if (paused) lanPaused + name else lanPaused - name
    }

    /** The Bluetooth connection is gone, so no Wi-Fi access request runs. */
    fun wifiAccessReset() {
        wifiAccessBusy = false
        wifiAccessStored = false
    }

    /** A Wi-Fi access request started. The last outcome clears until this one ends. */
    fun wifiAccessSaving() {
        wifiAccessBusy = true
        wifiAccessStored = false
    }

    /** The Wi-Fi access request ended, [stored] when the token is in the Keychain. */
    fun wifiAccessEnded(stored: Boolean) {
        wifiAccessBusy = false
        wifiAccessStored = stored
    }

    /** Native sessions are independent: a callback updates only its own sensor card, worded by [notice]. */
    fun lanSessionNoticed(name: String, connected: Boolean, busy: Boolean, notice: CompanionNotice, filesDone: Int, filesTotal: Int, bytesDone: Long, bytesPerSecond: Double, bytesTotal: Long = 0) {
        lanSession(name, connected, busy, notice.text, filesDone, filesTotal, bytesDone, bytesPerSecond, bytesTotal)
    }

    /** A Wi-Fi sync ended. The card keeps its counts, and Today words [SyncResult.endReason]. */
    fun lanSyncFinished(name: String, connected: Boolean, result: SyncResult) {
        val previousRun = lanRuns[name]
        lanRuns = lanRuns + (
            name to LanRunState(
                thing = previousRun?.thing ?: lanInfo[name]?.thing,
                running = false,
                startedAtEpochMs = previousRun?.startedAtEpochMs,
                finishedAtEpochMs = clock(),
                result = result,
                interrupted = false,
            )
            )
        val previous = lanSessions[name]
        lanSession(name, connected, false, UiText.None, previous?.filesDone ?: 0, previous?.filesTotal ?: 0, previous?.bytesDone ?: 0, 0.0, previous?.bytesTotal ?: 0)
    }

    private fun lanSession(name: String, connected: Boolean, busy: Boolean, message: UiText, filesDone: Int, filesTotal: Int, bytesDone: Long, bytesPerSecond: Double, bytesTotal: Long) {
        val rate = bytesPerSecond.takeIf { connected && busy && it.isFinite() && it > 0.0 } ?: 0.0
        lanSessions = lanSessions + (name to LanSessionState(connected, busy, message, filesDone, filesTotal, bytesDone, rate, bytesTotal))
        // A new try over Wi-Fi answers again.
        if (connected || busy) lanThings[name]?.let { lanRefusedThings = lanRefusedThings - it }
        if (!connected) {
            lanReadings = lanReadings - name
            lanInfo = lanInfo - name
            lanStatus = lanStatus - name
            lanStatusRaw = lanStatusRaw - name
            lanStatusAtEpochMs = lanStatusAtEpochMs - name
            lanLive = lanLive - name
            lanLiveAtEpochMs = lanLiveAtEpochMs - name
        }
    }

    /** Bluetooth file sync for the connected sensor. Available once INFO names its thing. */
    internal var syncAvailable by mutableStateOf(false)
        private set
    internal var syncBusy by mutableStateOf(false)
        private set
    internal var syncProgress by mutableStateOf<SyncProgress?>(null)
        private set

    /**
     * The sensor of the last Bluetooth sync, so its count and its end never show for another one. Null for a sync that
     * started without a link, until that sync dials its sensor.
     */
    internal var syncOwnerId by mutableStateOf<String?>(null)
        private set

    /** How the last Bluetooth sync of [syncOwnerId] ended. It stays after the link closed, until a new sync or another sensor. */
    internal var lastSyncResult by mutableStateOf<SyncResult?>(null)
        private set

    /** FLUSH from Today, over the same Bluetooth connection. */
    val today = TodayLink()

    fun bluetoothSyncAvailable(available: Boolean) {
        syncAvailable = available && connected
    }

    fun bluetoothSyncStarted() {
        syncStartedAtEpochMs = clock()
        syncFinishedAtEpochMs = null
        syncOwnerId = selectedId ?: reconnectingId
        syncBusy = true
        syncProgress = null
        lastSyncResult = null
    }

    /** No Bluetooth sync is the last one any more. */
    private fun forgetSync() {
        syncOwnerId = null
        syncStartedAtEpochMs = null
        syncFinishedAtEpochMs = null
        syncProgress = null
        lastSyncResult = null
    }

    fun bluetoothSyncProgressed(progress: SyncProgress) {
        if (syncBusy) syncProgress = progress
    }

    fun bluetoothSyncFinished(result: SyncResult) {
        syncFinishedAtEpochMs = clock()
        reconnectingId = null
        syncBusy = false
        lastSyncResult = result
    }

    /** A Bluetooth sync ended with the link gone. The connection closes. */
    fun bluetoothSyncClosed(result: SyncResult) {
        val id = selectedId ?: reconnectingId
        close(UiText.None)
        syncFinishedAtEpochMs = clock()
        lastSyncResult = result
        if (result.endReason == SyncEndReason.PAIRING_REPAIR) failedId = id
    }

    /**
     * The Bluetooth link dropped while a run holds it. The run goes on and dials the sensor again,
     * so its progress stays and My devices shows it reconnecting.
     */
    fun bluetoothReconnecting(notice: CompanionNotice) {
        val id = selectedId
        val running = syncBusy
        close(notice.text)
        reconnectingId = id
        syncBusy = running
    }

    internal var lanReadings by mutableStateOf<Map<String, NowReading>>(emptyMap())
        private set

    /** Full verified HELLO and the latest pushes for each authenticated Wi-Fi session. */
    internal var lanInfo by mutableStateOf<Map<String, DeviceInfo>>(emptyMap())
        private set
    internal var lanStatus by mutableStateOf<Map<String, DeviceStatus>>(emptyMap())
        private set
    internal var lanStatusRaw by mutableStateOf<Map<String, String>>(emptyMap())
        private set
    internal var lanStatusAtEpochMs by mutableStateOf<Map<String, Long>>(emptyMap())
        private set
    internal var lanLive by mutableStateOf<Map<String, LiveSample>>(emptyMap())
        private set
    internal var lanLiveAtEpochMs by mutableStateOf<Map<String, Long>>(emptyMap())
        private set

    /** Wi-Fi services an Auto-sync step owns. */
    internal var lanBackground by mutableStateOf<Set<String>>(emptySet())
        private set

    /** An Auto-sync step took or released this Wi-Fi service. */
    fun lanBackgroundOwned(name: String, owned: Boolean) {
        lanBackground = if (owned) lanBackground + name else lanBackground - name
    }

    /**
     * An Auto-sync step holds this sensor, over Bluetooth by its peripheral [address] or over Wi-Fi
     * by its [thing]. Thing pages then wait calmly and offer no Reconnect.
     */
    internal fun heldInBackground(address: String, thing: String?): Boolean {
        val bluetoothId = selectedId ?: reconnectingId ?: failedId
        val overBluetooth = bluetoothBackground && bluetoothId.equals(address, ignoreCase = true)
        val overWifi = thing != null && lanBackground.any { lanThings[it] == thing || lanInfo[it]?.thing == thing }
        return overBluetooth || overWifi
    }

    /** An Auto-sync step took or released the Bluetooth link. */
    fun bluetoothBackgroundOwned(owned: Boolean) {
        bluetoothBackground = owned
    }

    fun lanInfoReceived(name: String, json: String) {
        if (lanSessions[name]?.connected != true) return
        val parsed = runCatching { DeviceInfo.parse(json) }.getOrNull() ?: return
        if (requireProto3(parsed) !is ProtoGate.Accepted || parsed.dev.isNullOrBlank() || parsed.thing.isNullOrBlank()) return
        lanInfo = lanInfo + (name to parsed)
    }

    fun lanStatusReceived(name: String, json: String) {
        if (lanSessions[name]?.connected != true) return
        val parsed = runCatching { DeviceStatus.parse(json) }.getOrNull()
        lanStatus = if (parsed == null) lanStatus - name else lanStatus + (name to parsed)
        lanStatusRaw = if (parsed == null) lanStatusRaw - name else lanStatusRaw + (name to json)
        lanStatusAtEpochMs = if (parsed == null) {
            lanStatusAtEpochMs - name
        } else {
            lanStatusAtEpochMs + (name to clock())
        }
    }

    fun lanReadingReceived(name: String, json: String) {
        if (lanSessions[name]?.connected != true) return
        val sample = runCatching { LiveSample.parse(json) }.getOrNull()
        lanLive = if (sample == null) lanLive - name else lanLive + (name to sample)
        lanLiveAtEpochMs = if (sample == null) lanLiveAtEpochMs - name else lanLiveAtEpochMs + (name to clock())
        lanReadings = lanReadings + (name to NowReading.of(DeviceCapabilities.from(lanInfo[name]).reading(sample)))
    }

    fun lanReadingExpired(name: String) {
        lanReadings = lanReadings - name
        lanLive = lanLive - name
        lanLiveAtEpochMs = lanLiveAtEpochMs - name
    }

    // Export strings through this facade; platform adapters do not duplicate the wire contract.
    val lanServiceType: String get() = LanProtocol.SERVICE_TYPE
    val serviceUuid: String get() = DeviceGatt.SERVICE
    val infoUuid: String get() = DeviceGatt.INFO
    val liveUuid: String get() = DeviceGatt.LIVE
    val statusUuid: String get() = DeviceGatt.STATUS

    /** The things of the links open, opening or paused now. A new search forgets the names it found, never whom a link reaches. */
    private fun linkedLanThings(): Map<String, String> = lanThings.filterKeys { name -> name in lanPaused || lanSessions[name]?.let { it.connected || it.busy } == true }

    fun lanScanStarted() {
        lanAccessDenied = false
        lanDevices = emptyList()
        lanThings = linkedLanThings()
        lanScanning = true
        lanMessage = UiText.of(Res.string.companion_lan_looking)
    }

    /** Like [lanDevicesFound], with the matched thing of each name, in the same order, empty when unmatched. */
    fun lanSensorsFound(names: List<String>, things: List<String>) {
        if (!lanScanning) return
        lanThings = linkedLanThings() + names.zip(things)
        lanDevicesFound(names)
    }

    fun lanDevicesFound(names: List<String>) {
        if (!lanScanning) return
        lanDevices = names.distinct().sorted()
        lanMessage = if (lanDevices.isEmpty()) UiText.of(Res.string.companion_lan_looking) else UiText.of(Res.string.companion_lan_found)
    }

    fun lanScanStopped() {
        if (!lanScanning) return
        lanScanning = false
        if (lanDevices.isEmpty()) lanMessage = UiText.of(Res.string.companion_lan_none)
    }

    fun lanScanWaiting() {
        if (!lanScanning) return
        lanAccessDenied = false
        lanMessage = UiText.of(Res.string.companion_lan_waiting)
    }

    /** The browse keeps running, so turning access on in Settings resumes discovery without a restart. */
    fun lanScanAccessDenied() {
        if (!lanScanning) return
        lanAccessDenied = true
        lanMessage = UiText.of(Res.string.companion_lan_denied)
    }

    fun lanScanReady() {
        lanAccessDenied = false
        if (lanScanning && lanDevices.isEmpty()) lanMessage = UiText.of(Res.string.companion_lan_looking)
    }

    fun lanScanUnavailable() {
        lanScanning = false
        lanDevices = emptyList()
        lanThings = emptyMap()
        lanMessage = UiText.of(Res.string.companion_lan_unavailable)
    }

    /** The raw `CBManager.authorization` value, read when the central manager reports its state. */
    fun bluetoothAuthorizationChanged(raw: Long) {
        bluetoothAccess = IosAuthorization.bluetooth(raw)
    }

    /** The radio state from the central manager. Off means the user can turn it on in Control Center. */
    fun bluetoothPowerChanged(poweredOff: Boolean) {
        bluetoothPoweredOff = poweredOff
    }

    /** The central manager state. A null [notice] means nothing to say, as when the radio is on. */
    fun bluetoothNoticed(available: Boolean, notice: CompanionNotice?) {
        val explanation = notice?.text ?: UiText.None
        bluetoothAvailable = available
        message = explanation
        if (!available) {
            scanning = false
            close(explanation)
        }
    }

    /** My devices draws the scan itself, so a scan leaves the device page's message alone. */
    fun scanStarted() {
        devices = emptyList()
        scanning = true
    }

    fun scanStopped() {
        scanning = false
    }

    /** A scan result with its advert flags, which carry the setup bit (#272). */
    internal fun deviceFound(id: String, name: String?, rssi: Int, advertFlags: Int? = null, heldName: String? = null) {
        val device = NearbyDevice(id, name, rssi, advertFlags, clock(), heldName)
        devices = (devices.filterNot { it.id == id } + device).sortedByDescending { it.rssi }
    }

    fun connectionStarted(id: String) {
        failedId = null
        closedId = null
        outdatedId = null
        refusedId = null
        if (reconnectingId != id) reconnectingId = null
        if (syncBusy) {
            // A sync that waits for its link keeps its sensor.
            if (syncOwnerId == null) syncOwnerId = id
        } else if (!syncOwnerId.equals(id, ignoreCase = true)) {
            forgetSync()
        }
        selectedId = id
        connected = false
        scanning = false
        info = null
        status = null
        live = null
        message = UiText.of(Res.string.companion_connecting_pin)
    }

    /** Returns false for malformed or unsupported INFO; the adapter must close that connection. */
    fun receiveInfo(json: String): Boolean {
        val decoded = runCatching { DeviceInfo.parse(json) }.getOrNull()
        if (decoded == null || decoded.dev.isNullOrBlank()) {
            closedId = selectedId
            close(UiText.of(Res.string.companion_info_invalid))
            return false
        }
        val gate = requireProto3(decoded)
        if (gate is ProtoGate.UpdateFirmware) {
            outdatedId = selectedId
            close(
                DeviceMessage.FirmwareUpdateRequired(gate.reported, gate.required).text(),
            )
            return false
        }
        info = decoded
        connected = true
        decoded.thing?.let { lanRefusedThings = lanRefusedThings - it }
        reconnectingId = null
        message = UiText.of(Res.string.companion_live)
        return true
    }

    fun receiveStatus(json: String) {
        if (!connected) return
        statusRaw = json
        statusAtEpochMs = clock()
        status = runCatching { DeviceStatus.parse(json) }.getOrNull()
        if (status == null) message = UiText.of(Res.string.companion_status_unreadable)
    }

    fun receiveLive(json: String) {
        if (!connected) return
        // A bad notification must not leave an earlier number looking current.
        live = runCatching { LiveSample.parse(json) }.getOrNull()
        liveAtEpochMs = live?.let { clock() }
        message = if (live == null) UiText.of(Res.string.companion_live_unreadable) else UiText.of(Res.string.companion_live)
    }

    fun readingExpired() {
        live = null
        liveAtEpochMs = null
        if (connected) message = UiText.of(Res.string.now_waiting)
    }

    /** True only while the sensor [id] is connected over Bluetooth and its STATUS says it saves its rows. */
    internal fun savesRows(id: String): Boolean = connected && selectedId.equals(id, ignoreCase = true) && status?.savesRows == true

    /**
     * The Bluetooth connection ended for a typed [notice], shown in Android's words. A plain disconnect
     * says that the sensor keeps recording only when its last STATUS said so.
     */
    fun connectionClosedNoticed(notice: CompanionNotice) {
        val id = selectedId ?: reconnectingId
        val opening = selectedId != null && !connected
        // Read before [close] clears it. The status is this sensor's own, a new connection starts without one.
        val recording = notice == CompanionNotice.DISCONNECTED && status?.savesRows == true
        close(if (recording) UiText.of(Res.string.companion_ble_disconnected_recording) else notice.text)
        if (opening && notice != CompanionNotice.DISCONNECTED) closedId = id
        if (notice == CompanionNotice.PAIRING_REMOVED) failedId = id
        if (notice == CompanionNotice.FIRMWARE_UPDATE) outdatedId = id
        if (notice == CompanionNotice.HARDWARE_CHANGED) {
            refusedId = id
            // Bluetooth has checked the board, so the page no longer asks for that.
            id?.let(knownThingOf)?.let { lanRefusedThings = lanRefusedThings - it }
        }
    }

    /** The user forgot this sensor, so nothing is left to repair or reconnect. */
    fun sensorForgotten(id: String) {
        if (failedId.equals(id, ignoreCase = true)) failedId = null
        if (closedId.equals(id, ignoreCase = true)) closedId = null
        if (refusedId.equals(id, ignoreCase = true)) refusedId = null
        if (reconnectingId.equals(id, ignoreCase = true)) reconnectingId = null
        if (syncOwnerId.equals(id, ignoreCase = true)) forgetSync()
    }

    private fun close(explanation: UiText) {
        selectedId = null
        connected = false
        info = null
        status = null
        statusRaw = null
        statusAtEpochMs = null
        live = null
        liveAtEpochMs = null
        reconnectingId = null
        syncAvailable = false
        syncBusy = false
        message = explanation
    }
}

internal data class LanSessionState(val connected: Boolean, val busy: Boolean, val message: UiText, val filesDone: Int, val filesTotal: Int, val bytesDone: Long, val bytesPerSecond: Double = 0.0, val bytesTotal: Long = 0)

internal data class LanRunState(
    val thing: String?,
    val running: Boolean,
    val startedAtEpochMs: Long?,
    val finishedAtEpochMs: Long? = null,
    val result: SyncResult? = null,
    val interrupted: Boolean = false,
)
