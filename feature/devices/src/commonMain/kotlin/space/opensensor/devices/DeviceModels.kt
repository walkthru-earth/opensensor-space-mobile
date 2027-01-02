package space.opensensor.devices

import androidx.compose.runtime.Immutable
import space.opensensor.data.DeviceMessage
import space.opensensor.data.history.LatestDay
import space.opensensor.data.history.LatestDays
import space.opensensor.data.readsFileList

/**
 * A Bluetooth advertisement seen in the current scan. [id] is the platform's peripheral id (the
 * Android MAC address, the iOS CBPeripheral identifier). A nearby sensor is only a scan result, it
 * becomes known once the owner connects to it. [advertFlags] is the flags byte of its service data,
 * null when the advert carried none. [seenMs] is the wall clock time the phone last heard it.
 */
@Immutable
data class NearbySensor(
    val id: String,
    val name: String?,
    val rssi: Int,
    val bonded: Boolean = false,
    val advertFlags: Int? = null,
    val seenMs: Long? = null,
)

/**
 * A sensor this phone connected to before. [thing] is the thing id from its INFO, null until it
 * was read. [hasWifiAccess] says the phone holds its LAN token (the token itself never leaves the
 * platform store). [lastSeenMs] is null when the platform does not record it.
 */
@Immutable
data class KnownSensor(
    val id: String,
    val name: String?,
    val thing: String?,
    val lastSeenMs: Long?,
    val hasWifiAccess: Boolean,
)

/** A sensor found on the local Wi-Fi through `_ossync._tcp`. [thing] comes from its TXT record. */
@Immutable
data class WifiSensor(val name: String, val thing: String?)

/** Where a link stands, in the words the list shows. After [FAILED] there is none ([DeviceListMerge]). */
enum class LinkPhase { CONNECTING, PAIRING, CONNECTED, RECONNECTING, FAILED }

/**
 * An open or opening link, or a background sync that owns the sensor. [collecting] with the file
 * counts while a sync runs, [background] while a background worker owns it.
 */
@Immutable
data class ActiveLink(
    val id: String,
    val name: String?,
    val phase: LinkPhase,
    val collecting: Boolean = false,
    val filesDone: Int = 0,
    val filesTotal: Int = 0,
    val background: Boolean = false,
    /** Why a [LinkPhase.FAILED] link failed, when the row can say more than that it could not connect. */
    val failure: DeviceMessage? = null,
    /** What the person calls it on this phone, see [DeviceRow.nickname]. */
    val nickname: String? = null,
) {
    /** The running sync reads its file list over a ready link. Before that the row says only that it connects. */
    val listing: Boolean get() = phase == LinkPhase.CONNECTED && readsFileList(collecting, filesTotal)

    /** The running sync knows its total, so there is a count to show. */
    val counting: Boolean get() = collecting && filesTotal > 0
}

/**
 * What the archive on this phone says about one thing, never a live link. [lastDay] is the last UTC
 * day with valid readings of its main metric, from the day tiers ([LatestDays]). For air that metric
 * is the EPA corrected PM2.5 or the raw sensor value, so the line labels which.
 */
@Immutable
data class ArchiveGlance(
    val files: Int,
    val lastSyncedMs: Long?,
    val lastDataUtcNs: Long?,
    val lastDay: LatestDay? = null,
)

/** Why the last scan stopped early. */
enum class ScanProblem { BLUETOOTH_OFF, LOCAL_NETWORK_DENIED, FAILED }

/** The Wi-Fi tag on a known row. */
enum class WifiTag { WITH_ACCESS, NO_ACCESS }

/** One row of the list, nearby or known or both. */
@Immutable
data class DeviceRow(
    val id: String,
    val name: String?,
    val thing: String?,
    /** Signal strength while it advertises nearby, null when only known. */
    val rssi: Int?,
    val bonded: Boolean,
    val known: Boolean,
    val wifi: WifiTag?,
    val lastSeenMs: Long?,
    val archive: ArchiveGlance?,
    /** The sensor asks for setup (#272). A known row shows Finish setup, a new one a tag. */
    val needsSetup: Boolean = false,
    /**
     * The name announced on the Wi-Fi, only when [name] is null. Any device on the network can choose
     * it, so it is shown and never handed to an action or saved.
     */
    val wifiName: String? = null,
    /** The last connection to it failed, so the row says so. It has no link now. */
    val failed: Boolean = false,
    /** Why, when that is known ([ActiveLink.failure]). */
    val failure: DeviceMessage? = null,
    /**
     * What the person calls it on this phone. It is shown first, and never handed to an action, since a connect saves the
     * name it is given as the one of the board.
     */
    val nickname: String? = null,
) {
    val nearby: Boolean get() = rssi != null

    /** The name the sensor gives itself, as the row shows it. */
    val ownName: String? get() = name ?: wifiName
}

/**
 * The merged list. [active] links that are open or opening first, then [nearby] sensors by signal, then [known]
 * sensors that do not advertise now, then [wifiOnly] sensors on the Wi-Fi that this phone does not know.
 */
@Immutable
data class DeviceList(
    val active: List<ActiveLink> = emptyList(),
    val nearby: List<DeviceRow> = emptyList(),
    val known: List<DeviceRow> = emptyList(),
    val wifiOnly: List<WifiSensor> = emptyList(),
    /** How many sensors this phone knows. */
    val knownCount: Int = 0,
    /** How many of them Collect all covers. It skips one that has an open link. */
    val syncCount: Int = knownCount,
) {
    val isEmpty: Boolean get() = active.isEmpty() && nearby.isEmpty() && known.isEmpty() && wifiOnly.isEmpty()
}

/** Everything the screen draws. */
@Immutable
data class DevicesUiState(
    val list: DeviceList = DeviceList(),
    val scanning: Boolean = false,
    val scanProblem: ScanProblem? = null,
    val collecting: Boolean = false,
    /**
     * How many sensors ask for setup now (#272), dismissed ones too. From two on, the screen shows one
     * compact prompt with the count, [DevicesAction.SetupMany]. The wizard still opens by itself when
     * all but one of them are dismissed.
     */
    val setupCount: Int = 0,
) {
    /** Collect all shows from two known sensors, one sensor syncs from its own row. */
    val showCollectAll: Boolean get() = list.knownCount >= 2 && (collecting || list.syncCount > 0)
}

/** What the user asked for. The platform route turns these into port calls. */
sealed interface DevicesAction {
    data object StartScan : DevicesAction
    data object StopScan : DevicesAction

    /** Open the sensor. [connect] is false when Bluetooth is not ready, so it opens on its archive. */
    data class Open(val id: String, val name: String?, val connect: Boolean) : DevicesAction

    /** A nearby sensor this phone has not added yet. It opens the Add sensor wizard with it picked, never Today. */
    data class Add(val id: String, val name: String?) : DevicesAction
    data object CollectAll : DevicesAction

    /**
     * Open the setup wizard for a sensor that asks for it, by itself from
     * [DevicesController.setupOpens] or from the Finish setup chip. The route navigates.
     */
    data class FinishSetup(val request: SetupRequest) : DevicesAction

    /** The compact prompt for several sensors that ask for setup. The route opens the wizard on Find. */
    data object SetupMany : DevicesAction
}

/**
 * A sensor to set up (#272). An [auto] request, the wizard opening by itself, only offers the sensor
 * on Find, so nothing connects before the owner's tap. A tap on Finish setup for a [known] sensor
 * resumes on its Location step over a silent reconnect. A new one is always only offered on Find.
 */
@Immutable
data class SetupRequest(val id: String, val name: String?, val known: Boolean, val auto: Boolean = false)
