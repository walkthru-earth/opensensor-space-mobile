package space.opensensor

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.runningFold
import kotlinx.coroutines.flow.stateIn
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.TodaySoFar
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.DeviceStatus
import space.opensensor.data.protocol.LiveSample
import space.opensensor.today.TodayArchive
import space.opensensor.today.TodaySnapshot
import space.opensensor.today.TodaySource
import space.opensensor.data.SyncProgress as RunProgress

/** What Today may ask of the Swift adapters. Each one is a closure the app already passes, plus [command]. */
class CompanionLinkActions(
    /** Sync the connected sensor. The app routes it to an open Wi-Fi session for the same sensor. */
    internal val syncFiles: (String) -> Unit,
    /** A confirmed `FLUSH` over this sensor's active connection. */
    internal val command: (String, SensorCommand) -> Unit,
    internal val connect: (String) -> Unit,
    internal val disconnect: (String) -> Unit,
    /** Stops this phone's running sync of the sensor. Verified files stay synced. */
    internal val cancelSync: (String) -> Unit,
)

/**
 * The iOS side of the Today port: [CompanionState], which `BluetoothCompanion` fills, read as a
 * [TodaySnapshot], and the verbs sent back through [actions]. [address] is the peripheral id Today
 * was opened for. Readings stay null until the sensor sent them. The clock check runs once per
 * connection in `SensorSync`, never from Today.
 */
internal class CompanionTodaySource(
    scope: CoroutineScope,
    private val state: CompanionState,
    private val address: String,
    archive: Flow<List<ArchiveRecord>>,
    todaySoFar: Flow<TodaySoFar?>,
    private val actions: CompanionLinkActions,
    private val thingFor: (String) -> String? = { null },
    private val nameFor: (String) -> String? = { null },
    private val location: suspend () -> DeviceConfig? = { null },
) : TodaySource {
    /** One read of the companion state. Compose state, so [snapshotFlow] sees every change. */
    private data class Seen(
        val selectedId: String?,
        val connected: Boolean,
        val name: String?,
        val info: DeviceInfo?,
        val status: DeviceStatus?,
        val live: LiveSample?,
        val sync: RunProgress,
        val statusAt: Long?,
        val liveAt: Long?,
        val reconnecting: Boolean,
        val failed: Boolean,
        val refused: DeviceMessage?,
        val lanName: String?,
        val lanInfo: DeviceInfo?,
        val lanStatus: DeviceStatus?,
        val lanLive: LiveSample?,
        val lanStatusAt: Long?,
        val lanLiveAt: Long?,
        val heldInBackground: Boolean,
    )

    /** [Seen] with the name the user last saw, kept when a new scan clears the nearby list. */
    private data class Stamped(val seen: Seen, val name: String?)

    private val stamped: Flow<Stamped> = snapshotFlow {
        val thing = thingFor(address)
        val lanName = state.connectedLanForThing(thing)
        Seen(
            selectedId = state.selectedId,
            connected = state.connected,
            name = nameFor(address) ?: state.devices.firstOrNull { it.id == address }?.shownName(saved = null),
            info = state.info,
            status = state.status,
            live = state.live,
            sync = state.runFor(address, thing),
            // The instants come from when each message arrived, so a recomposition never moves them.
            statusAt = state.statusAtEpochMs,
            liveAt = state.liveAtEpochMs,
            reconnecting = state.reconnectingId == address,
            failed = state.failedId == address,
            refused = state.identityRefusal(address, thing),
            lanName = lanName,
            lanInfo = lanName?.let(state.lanInfo::get),
            lanStatus = lanName?.let(state.lanStatus::get),
            lanLive = lanName?.let(state.lanLive::get),
            lanStatusAt = lanName?.let(state.lanStatusAtEpochMs::get),
            lanLiveAt = lanName?.let(state.lanLiveAtEpochMs::get),
            heldInBackground = state.heldInBackground(address, thing),
        )
    }.runningFold<Seen, Stamped?>(null) { previous, seen ->
        // A new scan clears the nearby list, the name the user saw stays.
        Stamped(seen, seen.name ?: previous?.name)
    }.filterNotNull()

    override val snapshot: StateFlow<TodaySnapshot> = combine(stamped, archive, todaySoFar) { s, records, today ->
        val seen = s.seen
        // The one Bluetooth link may belong to another sensor now. This Today then shows its own as closed.
        val mine = seen.selectedId == address
        val overLan = seen.lanName != null && seen.lanInfo != null
        val connected = overLan || (mine && seen.connected)
        val thing = if (overLan) seen.lanInfo.thing else seen.info?.thing?.takeIf { mine } ?: thingFor(address)
        TodaySnapshot(
            address = address,
            name = s.name,
            connection = when {
                !connected && (mine || seen.reconnecting) -> ConnectionState.Connecting
                else -> SensorLink.state(ready = connected, pairingLost = seen.failed, connecting = false, refused = seen.refused)
            },
            transport = when {
                overLan -> TransportKind.LAN
                connected -> TransportKind.BLE
                else -> null
            },
            info = if (overLan) seen.lanInfo else seen.info?.takeIf { mine },
            status = if (overLan) seen.lanStatus else seen.status?.takeIf { mine },
            statusAtEpochMs = (if (overLan) seen.lanStatusAt else seen.statusAt?.takeIf { mine })?.takeIf { connected },
            live = if (overLan) seen.lanLive else seen.live?.takeIf { mine },
            liveAtEpochMs = (if (overLan) seen.lanLiveAt else seen.liveAt?.takeIf { mine })?.takeIf { connected },
            sync = seen.sync,
            archive = if (thing == null) TodayArchive() else TodayArchive.of(records.filter { it.thing == thing }),
            // From the archive of this sensor, so it needs no link.
            todaySoFar = today,
            needsPairingRepair = !connected && !mine && seen.failed,
            heldInBackground = seen.heldInBackground,
        )
    }.stateIn(scope, SharingStarted.Eagerly, TodaySnapshot(address = address))

    private val local = MutableSharedFlow<DeviceMessage>(extraBufferCapacity = 8, onBufferOverflow = BufferOverflow.DROP_OLDEST)

    override val notices: Flow<DeviceMessage> = merge(state.today.notices, local)

    /** The one Bluetooth link is open to this sensor. Nothing is sent to another one. */
    private val linked: Boolean get() = state.connectedLanForThing(thingFor(address)) != null || (state.selectedId == address && state.connected)

    override fun sync() {
        // A closed link shows Reconnect, so a stale tap has nothing to send.
        if (!linked) return
        if (state.today.busy || state.syncBusy || lanBusy) {
            local.tryEmit(DeviceMessage.Busy)
            return
        }
        // SensorSync checks a fresh STATUS through the common clock policy before LIST on either
        // transport. Clock failure still permits preserving immutable original files.
        actions.syncFiles(address)
    }

    override fun flush() = send(SensorCommand.FLUSH)

    private fun send(command: SensorCommand) {
        if (!linked) return
        if (state.today.busy || state.syncBusy || lanBusy) {
            local.tryEmit(DeviceMessage.Busy)
            return
        }
        actions.command(address, command)
    }

    override suspend fun peekLocation(): DeviceConfig? = location()

    override fun stopSync() = actions.cancelSync(address)

    override fun reconnect() = actions.connect(address)

    override fun disconnect() {
        if (linked) actions.disconnect(address)
    }

    private val lanBusy: Boolean get() = state.connectedLanForThing(thingFor(address))?.let { state.lanSessions[it]?.busy } == true
}
