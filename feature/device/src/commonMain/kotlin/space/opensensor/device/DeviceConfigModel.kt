package space.opensensor.device

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.StateFlow
import space.opensensor.data.DeviceMessage
import space.opensensor.data.WifiScanState
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.ThingStatus
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.DeviceCapabilities
import space.opensensor.data.protocol.BoardSettings
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.ConfigProblem
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.PairMode
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadAction
import space.opensensor.data.protocol.UploadRequests
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.WifiState
import space.opensensor.data.sync.GpsSight
import space.opensensor.data.sync.SetupPlan
import space.opensensor.model.SetupManifest
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.RefusedConfirmed
import space.opensensor.strings.UiText

/** The link one upload plan holds from its first request to its commit or discard. */
interface UploadLink {
    /**
     * One upload request ([ConfigPatch.isUpload]) in its own `SET_CONFIG`. Throws the board's
     * `ERROR`, or [UploadLinkLostException] before writing when the held link closed or a new request
     * would now take another one. The values are never logged.
     */
    suspend fun write(patch: ConfigPatch)

    /** `up.discard=1` on the held link even when another one opened, as its draft lives there. */
    suspend fun discard()

    /**
     * `gen` of `GET_CONFIG` page 8 on the held link, null when the page holds none. Throws the board's
     * `ERROR`, or [UploadLinkLostException] before asking when the held link closed or a new request
     * would now take another one.
     */
    suspend fun gen(): Long?
}

/** The link an upload plan held closed, or a new request would take another link. Nothing was written. */
class UploadLinkLostException : IllegalStateException("the upload plan's link closed or changed")

/**
 * The [UploadLink] of a plan that holds [held]. Before each request it asks [pick] which link a new
 * request would take now and refuses when that is not [held], so a plan never follows a link that
 * opened meanwhile and never goes on after its own link closed. [readGen] reads page 8 on [held].
 */
fun <L : Any> boundUploadLink(held: L, pick: suspend () -> L?, readGen: suspend (L) -> Long?, write: suspend (L, ConfigPatch) -> Unit): UploadLink = object : UploadLink {
    override suspend fun write(patch: ConfigPatch) {
        require(patch.isUpload) { "only upload keys" }
        if (pick() !== held) throw UploadLinkLostException()
        write(held, patch)
    }

    override suspend fun discard() = write(held, UploadRequests.action(UploadAction.DISCARD))

    override suspend fun gen(): Long? {
        if (pick() !== held) throw UploadLinkLostException()
        return readGen(held)
    }
}

/** The sensor module this phone recorded for the device, for the sticker card. Android only today. */
data class SensorRecord(val serial: String?, val count: Int)

/**
 * Everything the Device section shows about one sensor, as the platform reports it. [config] is the
 * last `GET_CONFIG` or `SET_CONFIG` answer, whose `toString` leaves out the raw JSON and the passkey.
 * Missing values stay null, the screen never invents one.
 */
data class DeviceConfigSnapshot(
    val address: String? = null,
    val name: String? = null,
    val connection: ConnectionState = ConnectionState.Disconnected,
    val transport: TransportKind? = null,
    val info: DeviceInfo? = null,
    val config: ConfigSnapshot? = null,
    val wifiScan: WifiScanState = WifiScanState.Idle,
    /** The sensor is seen on this Wi-Fi network. [lanEndpoint] is its `host:port` when known. */
    val lanSeen: Boolean = false,
    val lanEndpoint: String? = null,
    val lanDiscoveryError: String? = null,
    /** This phone holds a LAN token for the sensor. Never the token itself. */
    val hasLanToken: Boolean = false,
    val busy: Boolean = false,
    /** A file transfer is running on this link. */
    val syncRunning: Boolean = false,
    /** A background worker or Collect all holds this device, see [ThingStatus]. */
    val heldInBackground: Boolean = false,
    val sensorRecord: SensorRecord? = null,
) {
    /** The status every thing page reads, so Device gates exactly like Today. */
    val thing: ThingStatus get() = ThingStatus(connection, syncRunning = syncRunning, heldInBackground = heldInBackground)
}

/**
 * Keeps how many files that its store refuses the person confirmed for a sensor, by its address, so that warning ends and
 * comes back when the number grows. On the phone only. Page 11 `refused` falls to 0 when the files are offered once
 * more (`up.retry`), so [DeviceConfigController] takes a lower number over. Another store counts its own files, so a
 * number holds only until the next commit of a target.
 */
class RefusedConfirmations(val of: (address: String) -> Flow<RefusedConfirmed>, val set: suspend (address: String, confirmed: RefusedConfirmed) -> Unit)

/** The state the Device section draws: the snapshot, the detail level, and what follows from both. */
data class DeviceConfigUiState(
    val snapshot: DeviceConfigSnapshot = DeviceConfigSnapshot(),
    val level: DetailLevel = DetailLevel.SIMPLE,
    val location: DeviceLocationState = DeviceLocationState(),
    val site: DeviceSiteState = DeviceSiteState(),
    /** The board template's steps, sections and keys, [SetupManifest.NONE] when no template is known. */
    val manifest: SetupManifest = SetupManifest.NONE,
    val board: DeviceBoardState = DeviceBoardState(),
    /** The picker's phone fix, see [DeviceConfigController.locate]. */
    val phoneFix: PhoneFixState = PhoneFixState(),
    /** The Cloud upload target, pages 8 to 12. */
    val upload: DeviceUploadState = DeviceUploadState(),
    /** The field the owner was sent to, until it took the focus. */
    val pointer: DeviceConfigPointer? = null,
    /** The number of refused files the person confirmed at the stored target, see [RefusedConfirmations]. Null while it is not known. */
    val refusedConfirmed: Long? = null,
    /** What the phone knows of the GPS receiver, null without one. */
    val gps: GpsSight? = null,
    /** The way to a hosted place with nothing typed. Its step is null while the app offers none. */
    val place: HostedPlaceState = HostedPlaceState(),
    /** The way to public trips. Its step is null while the app offers none. */
    val trips: TripsState = TripsState(),
    /** What the phone knows of the two stores of Walkthru.Earth for this sensor. */
    val stores: StoreChoice = StoreChoice(),
    /** The open page behind the Cloud upload card. Null shows the settings. */
    val uploadPage: UploadPage? = null,
    /** What [WifiFollower] tells of the Wi-Fi, null before it knows more than the sensor said. */
    val wifiShown: WifiState? = null,
    /** The page *Give away*, which covers the cards while it is open. */
    val giveAway: GiveAwayState = GiveAwayState(),
) {
    /**
     * What the sensor does on Wi-Fi. Its answer to a join still holds the state from before it. After a failure the
     * board tries again by itself, which stays a failure until it is connected.
     */
    val wifiState: WifiState? get() = wifiShown ?: snapshot.config?.config?.wifi?.wifiState

    /** The store that the form fills in and the button asks. */
    val store: HostedPlace get() = stores.chosen(upload.stored)

    /**
     * Only once the phone knows that no file went to one of them, so after it read the target and page 11 of the board
     * and its own notes. Not while a key may be on its way.
     */
    val canChooseStore: Boolean get() = stores.loaded && stores.used == null && upload.stored != null && upload.status != null && !upload.stale && place.step?.holdsStore != true && trips.step?.holdsStore != true && !upload.working

    /** The store the board is set up for and has sent nothing to, while the form is for the other one. */
    val leavesStore: HostedPlace? get() = HostedPlace.of(upload.stored?.takeIf { it.hasTarget })?.takeIf { it != store && stores.used == null }

    /** The open form leads to the store that this sensor does not belong to, also when its values were typed by hand. */
    val formAtOtherStore: Boolean get() = upload.form?.draft?.let(HostedPlace::of).let { at -> at != null && stores.used.let { it != null && it != at } }

    /** The store the board is set up for, when this sensor does not belong there. Another phone can have set it up. The app starts nothing there. */
    val storedAtOtherStore: HostedPlace? get() = HostedPlace.of(upload.stored?.takeIf { it.hasTarget })?.takeIf { at -> stores.used.let { it != null && it != at } }

    /**
     * The store refused more files than the person confirmed. Firmware v0.1.0 does not count them. With a yes for trips that is no
     * fault, as files made while Moving before its time are among them.
     */
    val warnsOfRefused: Boolean get() = !trips.agreed && (upload.status?.refused ?: 0) > (refusedConfirmed ?: 0)

    /** The setup steps of this Thing, from [manifest] and the last page 1 read. Null before page 1 is read. */
    val setupPlan: SetupPlan? get() = location.page?.let { SetupPlan.of(manifest, it) }

    /**
     * The Device settings cards, from the template's `settings` at this level, see [DeviceSection.of],
     * then Cloud upload. With a stored upload target the Location and site card shows even when no
     * template declares it, as the board publishes its Collection only with the owner details typed there.
     */
    val sections: List<DeviceSection> get() {
        val declared = DeviceSection.of(manifest, level, pairingNeedsAttention, capabilities.sensorIdentity)
        val owner = DeviceSection.Location.takeIf { upload.shown && upload.stored?.hasTarget == true && site.supported != false && it !in declared }
        return declared + listOfNotNull(owner, DeviceSection.Upload.takeIf { upload.shown || place.step != null || trips.step != null })
    }

    /** A moving sensor that uploads, or may be uploading ([DeviceUploadState.mayBeOn]), so its card says what the files show. */
    val mayUploadATrack: Boolean get() = location.mobility == ThingMobility.MOVING && upload.mayBeOn

    /** The sensor is set to Moving and its target is the gateway of Walkthru.Earth, which takes its files only after a yes to that. */
    val movingAtGateway: Boolean get() = location.mobility == ThingMobility.MOVING && UploadPreset.atGateway(upload.stored)

    /** The same with no GNSS receiver. Files with no location are not for that place, so the app starts no upload there. */
    val unplacedAtGateway: Boolean get() = movingAtGateway && location.movingWithoutGnss

    /**
     * The storages that the form lists. The place that Walkthru.Earth runs is on the page *Share with everybody*, where nothing is
     * typed. So here only the Developer level has it, and a sensor whose key a person has to type, as it has a place or had one.
     */
    val offeredPresets: List<UploadPreset> get() {
        val typed = level.developer || UploadPreset.atWalkthru(upload.stored) || upload.form?.preset == UploadPreset.HOSTED
        // With a step the desk gives the key itself. These two need one from a maintainer.
        val byDesk = place.step != null && place.step != PlaceStep.ENDED && place.step != PlaceStep.NEEDS_NEW_KEY
        return UploadPreset.offered(upload.thing).filter { it != UploadPreset.HOSTED || typed || !byDesk }
    }

    /** Why the form does not offer the place that Walkthru.Earth runs at source.coop, null when it does. */
    val hostedRefusal: HostedRefusal? get() = HostedRefusal.of(upload.stored, location)

    /** What this device can do, from `INFO` (shared mapping, no schema strings in the UI). */
    val capabilities: DeviceCapabilities get() = DeviceCapabilities.from(snapshot.info)
    val isV2: Boolean get() = capabilities.configurable
    val ready: Boolean get() = snapshot.connection.isReady
    val canEdit: Boolean get() = ready && isV2 && !snapshot.busy && !snapshot.heldInBackground

    /**
     * Actions that drop the link (reboot, rotate token, forget bonds) are also refused while a
     * transfer runs. A `REBOOT` mid-sync would kill the download and finalize the RAM batch under it.
     */
    val canDisrupt: Boolean get() = canEdit && !snapshot.thing.busy
    val overBle: Boolean get() = snapshot.transport == TransportKind.BLE || snapshot.transport == TransportKind.FAKE

    /** Simple still shows the pairing card for a default PIN in fixed mode or a pending restart. */
    val pairingNeedsAttention: Boolean get() {
        val ble = snapshot.config?.config?.ble
        return (ble?.isPinDefault == true && ble.pairMode == PairMode.FIXED) || snapshot.config?.rebootRequired == true
    }
}

/**
 * One-off outcomes for the snackbar. None carries a passkey, passphrase or token. A device outcome
 * is a shared [DeviceMessage] in [Device], worded once by `DeviceMessageText.kt` in `:ui:strings`.
 */
sealed interface DeviceConfigNotice {
    data class Problem(val problem: ConfigProblem) : DeviceConfigNotice
    data object StickerInvalid : DeviceConfigNotice
    data object SensorBusy : DeviceConfigNotice
    data object SensorSaved : DeviceConfigNotice
    data object SensorNotConfirmed : DeviceConfigNotice
    data object SensorFailed : DeviceConfigNotice

    /**
     * What the sensor or the link answered. [DeviceMessage.SecretNeedsBluetooth] offers the
     * Bluetooth reconnect on the snackbar (#155).
     */
    data class Device(val message: DeviceMessage) : DeviceConfigNotice

    /** A sentence only one platform says, such as where iOS keeps its Bluetooth access. */
    data class Words(val text: UiText) : DeviceConfigNotice

    /** The board took a confirmed board action. */
    data object BoardActionSent : DeviceConfigNotice

    /** The sensor still reports Wi-Fi `connecting` after a minute of reads. */
    data object WifiStillJoining : DeviceConfigNotice
}

/**
 * A pairing mode and an optional new six digit passkey, as the user picked them. `toString` never
 * prints the passkey.
 */
class PairingChoice(val mode: PairMode, val pin: String?) {
    override fun toString(): String = "PairingChoice(mode=$mode, pin=${if (pin.isNullOrEmpty()) "none" else "<redacted>"})"
    override fun equals(other: Any?): Boolean = other is PairingChoice && other.mode == mode && other.pin == pin
    override fun hashCode(): Int = mode.hashCode() * 31 + (pin?.hashCode() ?: 0)
}

/** A network to join. `toString` never prints the passphrase. */
class WifiJoin(val ssid: String, val psk: String, val open: Boolean) {
    override fun toString(): String = "WifiJoin(ssid=$ssid, psk=<${if (open || psk.isEmpty()) "none" else "redacted"}>, open=$open)"
    override fun equals(other: Any?): Boolean = other is WifiJoin && other.ssid == ssid && other.psk == psk && other.open == open
    override fun hashCode(): Int = (ssid.hashCode() * 31 + psk.hashCode()) * 31 + open.hashCode()
}

/** The result of one sticker scan, delivered by the platform. [id] makes a repeated scan distinct. */
data class StickerScan(val value: String?, val error: String?, val id: Long)

/** What the LAN card needs from the platform's local network permission. */
data class LanAccess(val granted: Boolean, val requestable: Boolean)

/**
 * The port between the shared Device section and a platform's live link. Android adapts
 * `DeviceFacade`, iOS borrows the Bluetooth link from `BluetoothCompanion`. Transport
 * stays behind it. The controller decides what may be sent and when, the source only sends it.
 */
interface DeviceConfigSource {
    val snapshot: StateFlow<DeviceConfigSnapshot>

    /** Outcomes the platform reports itself. Android reports through its own repository events. */
    val notices: Flow<DeviceConfigNotice>

    /** Page 1 with its `location` and `thing` objects, or null on firmware without location provisioning. */
    suspend fun readLocation(): space.opensensor.data.protocol.DeviceConfig? = null

    /** Save and read back page 1 under the platform command guard. */
    suspend fun writeLocation(patch: ConfigPatch): space.opensensor.data.protocol.DeviceConfig? = null

    /**
     * Pages 5 and 6 merged, or null on firmware without site keys (page 5 `ERROR` 1 or no `owner`).
     * Throws when page 5 answered and page 6 did not, which is never an empty description.
     */
    suspend fun readSite(): ThingSite? = null

    /**
     * Sends [patch], which holds owner site keys only ([ConfigPatch.isSite]), under the platform
     * command guard, then reads pages 5 and 6 back. Null when the board no longer reports a site.
     */
    suspend fun writeSite(patch: ConfigPatch): ThingSite? = null

    /** Page 7, the board's declared keys, or null when this platform cannot read it. Throws on `ERROR`. */
    suspend fun readBoardSettings(): BoardSettings? = null

    /**
     * Sends [patch], which holds declared board keys only, under the platform command guard, then
     * reads page 7 back.
     */
    suspend fun writeBoardSettings(patch: ConfigPatch): BoardSettings? = null

    /**
     * Pages 8, 9, 10 and 12 merged, or null when the board shows no upload (page 8 `ERROR` 1 `page` or
     * no `up` object). Null hides the card and is no proof that the board does not upload, see
     * [space.opensensor.data.ble.DeviceSession.getUploadTarget]. Throws on any other failure.
     */
    suspend fun readUploadTarget(): UploadTarget? = null

    /** Page 11, the uploader status and the last test. Null when this platform cannot read it. */
    suspend fun readUploadStatus(): UploadStatus? = null

    /**
     * Page 11 for a card left open, which nobody waits for. Null when something else uses the link. It must not make a
     * command or a sync that starts meanwhile fail, show the platform as busy or tell the owner anything.
     */
    suspend fun peekUploadStatus(): UploadStatus? = null

    /** `SET_TIME` with the clock of this phone, under the platform command guard. False when the board names another time. */
    suspend fun setClock(): Boolean = false

    /** `gen` of page 8 alone, the count of target commits, under the same rules as [peekUploadStatus]. */
    suspend fun peekUploadGen(): Long? = null

    /**
     * Page 1 for a GPS line left open, under the same rules as [peekUploadStatus]. The platform records it in
     * [space.opensensor.data.sync.GpsSights]. An empty answer means the board has no page 1.
     */
    suspend fun peekLocation(): DeviceConfig? = null

    /**
     * Runs [block] on one link held under the platform command guard, for every request of one upload
     * plan and its discard, since the board binds a draft to the link that opened it. With
     * [bluetoothOnly] that link is Bluetooth alone, and a sensor without it open throws
     * [space.opensensor.data.ble.SecretNeedsBluetoothException] before anything is written. Throws
     * when the link is busy or closed before [block] starts. The caller reads the target back.
     */
    suspend fun <T> onUploadLink(bluetoothOnly: Boolean, block: suspend (UploadLink) -> T): T = throw UnsupportedOperationException("upload is not wired on this platform")

    /** `GET_CONFIG`. */
    fun refreshConfig()

    /** Page 0 read now, under the platform command guard, for a caller that waits for it. Throws on any failure. */
    suspend fun readConfig(): ConfigSnapshot = throw UnsupportedOperationException("page 0 cannot be read on demand on this platform")

    /** One validated `SET_CONFIG`. [patch] prints its keys only. */
    fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange)

    /** `REBOOT`, then reconnect. Called only after the user confirmed it. */
    fun reboot()

    fun scanWifi()
    fun clearWifiScan()

    /** `GET_TOKEN` over Bluetooth, stored encrypted by the platform. */
    fun fetchToken()

    /** `lan.rotate_token`, then the new token for this phone. Called only after the user confirmed it. */
    fun rotateToken()

    /** `ble.clear_bonds`. Called only after the user confirmed it. */
    fun clearBonds()

    /** `SET_CONFIG` with the sticker. Returns the board's answer, throws when it did not take it. */
    suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot

    /** Keep this phone's record of the fitted module, after the board confirmed it. */
    suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String)

    fun reconnect()
    fun reconnectOverBluetooth()
}
