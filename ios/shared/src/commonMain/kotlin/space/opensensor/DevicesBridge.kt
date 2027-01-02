package space.opensensor

import androidx.compose.runtime.snapshotFlow
import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.Job
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.onStart
import kotlinx.coroutines.launch
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.DeviceContinuityPolicy
import space.opensensor.data.DeviceMessage
import space.opensensor.data.SensorName
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.LatestDay
import space.opensensor.data.history.LatestReading
import space.opensensor.data.sync.ThingSetupWatch
import space.opensensor.devices.ActiveLink
import space.opensensor.devices.ArchiveGlance
import space.opensensor.devices.CollectAllPlan
import space.opensensor.devices.CollectAllPort
import space.opensensor.devices.CollectAllQueue
import space.opensensor.devices.CollectRoute
import space.opensensor.devices.DeviceRadio
import space.opensensor.devices.DevicesController
import space.opensensor.devices.KnownDeviceStore
import space.opensensor.devices.KnownSensor
import space.opensensor.devices.LinkPhase
import space.opensensor.devices.NearbySensor
import space.opensensor.devices.ScanProblem
import space.opensensor.devices.WifiSensor

/**
 * One sensor this iPhone opened over Bluetooth, or holds a Wi-Fi credential for. [peripheral] is
 * the CoreBluetooth identifier, [device] the 12-hex hardware id from INFO. [firmware] is INFO `fw`
 * of the last accepted Bluetooth session, null for a credential. Never a token.
 */
internal data class KnownRecord(
    val peripheral: String,
    val name: String?,
    val thing: String,
    val device: String,
    val lastSeenMs: Long?,
    val olderThings: List<String> = emptyList(),
    val firmware: String? = null,
)

/** Narrow result for the native BLE adapter. No secret material crosses this boundary. */
class SensorOpenResult(val accepted: Boolean, val notice: CompanionNotice?, val credentialToRemove: String?)

/** Where the bridge keeps its known records. Room on the phone, memory in tests. */
internal interface KnownRecordStorage {
    /**
     * Every readable record, newest first, read once when the bridge starts. It never blocks the
     * calling thread (#351). A failure is returned, never an empty list in its place.
     */
    suspend fun load(): Result<List<KnownRecord>>

    /** Adds or refreshes each of [records], newest first. It never removes a record, only [forget] does (#394). */
    fun save(records: List<KnownRecord>)

    /** Removes the record at [peripheral] and every Thing epoch saved for it, after the saves made before. */
    suspend fun forget(peripheral: String)

    /** Every Thing saved for [peripheral], its record's and its epochs', even when the read failed (#407). */
    suspend fun things(peripheral: String): List<String>
}

/** The pure rules behind the iOS known list, so the tests read them without CoreBluetooth. */
internal object IosKnown {
    /** Ids of links the bridge reports for an open Wi-Fi session, never a peripheral id. */
    const val WIFI_PREFIX = "wifi:"

    /**
     * Records and Keychain credentials, one sensor per peripheral. A record names the sensor and
     * when it was last opened. A credential alone still lists it. [KnownSensor.hasWifiAccess] says
     * a credential is held for its hardware id.
     */
    fun merge(records: List<KnownRecord>, credentials: List<KnownRecord>): List<KnownSensor> {
        val access = credentials.map { it.device.lowercase() to it.thing }.toSet()
        val byPeripheral = LinkedHashMap<String, KnownRecord>()
        for (c in credentials) byPeripheral[c.peripheral.uppercase()] = c
        for (r in records) byPeripheral[r.peripheral.uppercase()] = r
        return byPeripheral.map { (id, r) -> KnownSensor(id, r.name, r.thing, r.lastSeenMs, (r.device.lowercase() to r.thing) in access) }
    }

    /** Adds or refreshes [record], newest first. */
    fun remember(records: List<KnownRecord>, record: KnownRecord): List<KnownRecord> =
        listOf(record) + records.filterNot { it.peripheral.equals(record.peripheral, ignoreCase = true) }

    fun forget(records: List<KnownRecord>, peripheral: String): List<KnownRecord> =
        records.filterNot { it.peripheral.equals(peripheral, ignoreCase = true) }

    /** Files and the newest sync per thing, as Android reads its Room index. [withDays] adds the day. */
    fun glance(records: List<ArchiveRecord>): Map<String, ArchiveGlance> =
        records.groupBy { it.thing }.mapValues { (_, list) ->
            ArchiveGlance(
                files = list.size,
                lastSyncedMs = list.maxOfOrNull { it.syncedAtEpochMs },
                lastDataUtcNs = list.mapNotNull { it.lastUtcNs }.maxOrNull(),
            )
        }

    /**
     * [glances] with each thing's latest day from [latestDay], the line Android fills from Room. The
     * files show at once and each day joins once its tiers answer. Each thing starts with the day it had before the
     * things changed, or with none, so a slow thing never holds back another and a new one empties no line. A day that
     * fails to load is empty.
     */
    @OptIn(ExperimentalCoroutinesApi::class)
    fun withDays(glances: Flow<Map<String, ArchiveGlance>>, latestDay: (String) -> Flow<LatestDay?>): Flow<Map<String, ArchiveGlance>> {
        val days = flow {
            var last = emptyMap<String, LatestDay?>()
            emitAll(
                glances.map { it.keys }.distinctUntilChanged().flatMapLatest { things ->
                    if (things.isEmpty()) return@flatMapLatest flowOf(emptyMap())
                    val each = things.map { t -> latestDay(t).onStart { emit(last[t]) }.catch { emit(null) }.map { t to it } }
                    combine(each) { it.toMap() }.onEach { last = it }
                },
            )
        }.onStart { emit(emptyMap()) }
        return combine(glances, days) { g, d -> g.mapValues { (thing, glance) -> glance.copy(lastDay = d[thing]) } }
    }

    /**
     * The known ids Collect all must skip because a link the user holds already reaches them. A
     * Bluetooth link names its peripheral id. A Wi-Fi link names its service name, which maps to a
     * known sensor through the TXT thing in [lanThings]. Ids compare without case.
     */
    fun busyIds(active: List<ActiveLink>, lanThings: Map<String, String>, known: List<KnownSensor>): Set<String> {
        val busy = HashSet<String>()
        for (link in active) {
            busy += link.id
            if (link.id.startsWith(WIFI_PREFIX)) {
                val thing = lanThings[link.id.removePrefix(WIFI_PREFIX)]?.takeIf(String::isNotEmpty) ?: continue
                known.filter { it.thing == thing }.forEach { busy += it.id }
            } else {
                known.filter { it.id.equals(link.id, ignoreCase = true) }.forEach { busy += it.id }
            }
        }
        return busy
    }

    /**
     * The open links. The one Bluetooth link by its peripheral id, then each Wi-Fi session that is
     * connecting, connected or paused, by service name. A Bluetooth link that dropped under a run
     * shows [LinkPhase.RECONNECTING] until it is back, and a lost bond or a refused identity, with its
     * [failure], shows [LinkPhase.FAILED] until a new connection starts. Core Bluetooth reports no bonding step, so iOS never shows
     * [LinkPhase.PAIRING]. [bluetoothBackground] and [lanBackground] mark Auto-sync steps.
     * [lanThings] says which thing a Wi-Fi session reaches.
     */
    fun active(
        selectedId: String?,
        connected: Boolean,
        syncBusy: Boolean,
        syncDone: Int,
        syncTotal: Int,
        name: String?,
        lanSessions: Map<String, LanSessionState>,
        reconnectingId: String? = null,
        failedId: String? = null,
        bluetoothBackground: Boolean = false,
        lanPaused: Set<String> = emptySet(),
        lanBackground: Set<String> = emptySet(),
        failure: DeviceMessage? = null,
        lanThings: Map<String, String> = emptyMap(),
    ): List<ActiveLink> {
        val bluetooth = (selectedId ?: reconnectingId ?: failedId)?.let {
            val phase = when {
                connected -> LinkPhase.CONNECTED
                reconnectingId != null && it == reconnectingId -> LinkPhase.RECONNECTING
                selectedId == null && it == failedId -> LinkPhase.FAILED
                else -> LinkPhase.CONNECTING
            }
            ActiveLink(
                id = it,
                name = name,
                phase = phase,
                collecting = syncBusy && (connected || phase == LinkPhase.RECONNECTING),
                filesDone = syncDone,
                filesTotal = syncTotal,
                background = bluetoothBackground,
                failure = failure.takeIf { phase == LinkPhase.FAILED },
            )
        }
        val wifi = lanSessions.entries.sortedBy { it.key }
            .filter { it.value.connected || it.value.busy || it.key in lanPaused }
            .map { (n, s) ->
                val paused = n in lanPaused && !s.connected
                ActiveLink(
                    id = WIFI_PREFIX + n,
                    name = n,
                    phase = when {
                        s.connected -> LinkPhase.CONNECTED
                        paused -> LinkPhase.RECONNECTING
                        else -> LinkPhase.CONNECTING
                    },
                    collecting = s.busy && (s.connected || paused),
                    filesDone = s.filesDone,
                    filesTotal = s.filesTotal,
                    background = n in lanBackground,
                    thing = lanThings[n]?.takeIf(String::isNotEmpty),
                )
            }
        return listOfNotNull(bluetooth) + wifi
    }

    /** True for a CoreBluetooth identifier, the only id the Bluetooth adapter can open. */
    fun isPeripheral(id: String): Boolean =
        Regex("[0-9A-Fa-f]{8}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{4}-[0-9A-Fa-f]{12}").matches(id)
}

/**
 * The iOS side of My devices. It turns the Swift adapters' state ([CompanionState]), the saved
 * known records, the Keychain credential list and the Room index into the three ports of
 * `:feature:devices`. Swift supplies plain callbacks and reports back. Only ids, names, things
 * and hardware ids cross, never a PIN or token. Call everything on the main thread.
 *
 * Collect all runs one sensor at a time, because the Bluetooth adapter holds one link. [collect]
 * opens the sensor (over Wi-Fi when [collect]'s name is given), syncs it and closes it, then Swift
 * calls [collectFinished].
 */
class DevicesBridge internal constructor(
    internal val state: CompanionState,
    private val archive: Flow<List<ArchiveRecord>>,
    private val storage: KnownRecordStorage,
    private val now: () -> Long,
    /** The scan My devices starts on its own. Bluetooth only until the user first tapped Scan. */
    private val startScan: () -> Unit,
    /** The user tapped Scan, which also browses the local network and may ask for access. */
    private val tapScan: () -> Unit,
    private val stopScan: () -> Unit,
    private val forget: (peripheral: String, device: String?) -> Unit,
    private val collect: (id: String, wifiName: String?) -> Unit,
    private val latestDay: (thing: String) -> Flow<LatestDay?> = { flowOf(null) },
    /** The last 15 minutes with a reading in the archive, the number on a card. */
    private val newest: (thing: String) -> Flow<LatestReading?> = { flowOf(null) },
    /** Drops the saved Discover cells of a forgotten sensor's things, current and older. */
    private val forgetPlaces: suspend (things: List<String>) -> Unit = {},
    /** Drops the receipt and the store of a hosted place of a Thing whose board has a new UUID. Its files and cells stay. */
    private val thingGone: suspend (thing: String) -> Unit = {},
    /** Drops the phone only nickname of a forgotten sensor. */
    private val forgetSettings: suspend (id: String) -> Unit = {},
    /** What the person calls each sensor on this phone, by lowercase peripheral. */
    private val nicknames: Flow<Map<String, String>> = flowOf(emptyMap()),
    /**
     * Outlives every screen, as Android's app scope does, so leaving Today never cancels a Forget.
     * The first read of the saved records runs here too.
     */
    private val forgetScope: CoroutineScope = CoroutineScope(SupervisorJob() + Dispatchers.Main),
) {
    private val records = MutableStateFlow<List<KnownRecord>>(emptyList())
    private val credentials = MutableStateFlow<List<KnownRecord>>(emptyList())

    /**
     * Done once the first read of the saved records answered. A sensor opened before is refused,
     * because the continuity check needs its saved identity. The read waits for the database, so while
     * that cannot open every sensor is refused and nothing syncs. A failed read lists no saved sensor and
     * deletes nothing, since a save never removes a record (#394). It runs again until one works.
     */
    private val read = CompletableDeferred<Unit>()

    /** A read of the saved records runs, or waits for the database. No sensor opens unchecked meanwhile. */
    private var reading = true

    /**
     * Runs [block] once the saved records were read, at once when they were, or after
     * [RECORDS_WAIT_MS] if the read takes longer. Swift waits on it before it gives INFO to
     * [sensorOpened], so a sensor opened in the first moments after launch is checked against its
     * saved identity. After the wait [sensorOpened] still refuses until the read answers.
     */
    fun afterRecordsRead(block: () -> Unit) {
        if (read.isCompleted) {
            block()
            return
        }
        forgetScope.launch {
            withTimeoutOrNull(RECORDS_WAIT_MS) { read.await() }
            block()
        }
    }

    init {
        // A store that answers at once is read before the constructor returns, without a thread switch.
        forgetScope.launch(start = CoroutineStart.UNDISPATCHED) {
            var pause = RETRY_MS
            while (true) {
                reading = true
                try {
                    val saved = storage.load().getOrNull()
                    if (saved != null) {
                        // A sensor opened after a failed read stays, and what is saved wins over what this run saw.
                        val listed = saved.mapTo(HashSet()) { it.peripheral.uppercase() }
                        records.value = records.value.filterNot { it.peripheral.uppercase() in listed } + saved
                        return@launch
                    }
                } finally {
                    reading = false
                    read.complete(Unit)
                }
                delay(pause)
                pause = minOf(pause * 2, LONGEST_RETRY_MS)
            }
        }
    }

    init {
        // Wi-Fi services carry only a hash of their Thing, matched against every Thing known here.
        state.knownThings = { (records.value + credentials.value).map { it.thing } }
        state.knownThingOf = ::thingFor
    }
    private val collecting = MutableStateFlow(false)
    private var queue: CollectAllQueue? = null

    /** The pass going now was cancelled, so a failed step takes no fallback attempt. */
    private var collectCancelled = false

    /** Sensors forgotten during the pass going now, lowercase. Their failed step takes no fallback. */
    private val forgottenCollectIds = HashSet<String>()

    internal val known: StateFlow<List<KnownRecord>> get() = records.asStateFlow()

    /** Hears whether Bluetooth accepted the identity of a sensor. [BackgroundSyncBridge] sets it at launch. */
    internal var identityChecked: (peripheral: String, accepted: Boolean) -> Unit = { _, _ -> }

    /** Which sensors ask for setup this foreground session, as on Android (#272). */
    internal val setup = ThingSetupWatch()

    /** The app left the foreground, so a sensor asks for setup only when it is heard again. */
    fun endSetupSession() = setup.endSession(now())

    /** The user tapped Scan on My devices. */
    internal fun scanTapped() = tapScan()

    /** Ends the search before the wizard connects the sensor tapped on My devices. */
    internal fun stopSearch() = stopScan()

    /**
     * Hears each Collect all change on the main thread, steps ended and steps planned, then (0, 0)
     * once the pass ended. iOS 26 shows a running pass as a continued task (#58).
     */
    var collectAllChanged: ((done: Int, total: Int) -> Unit)? = null

    /** True while a Collect all pass owns the Bluetooth link between its steps. */
    internal val collectAllRunning: Boolean get() = collecting.value

    /** The hardware ids, lowercase, that hold Wi-Fi access in the Keychain. Never the token. */
    internal val wifiAccessDevices: Flow<Set<String>> get() = credentials.map { list -> list.mapTo(HashSet()) { it.device } }

    /**
     * Validate BLE INFO before a link may expose readings, credentials or archive operations.
     * A new thing on the same hardware starts a new archive epoch; old files keep their thing.
     * [firmware] is INFO `fw`. A changed hardware id is pinned again only when it differs from the
     * saved record's, the reflash that salts the id (#172). The old credential then goes, since its
     * hardware id no longer matches, and this link fetches a new token quietly.
     */
    fun sensorOpened(peripheral: String, name: String?, thing: String, device: String, firmware: String? = null): SensorOpenResult {
        // Only in the first moments after launch or while the database cannot open. The user or Auto-sync opens it again.
        if (reading) return SensorOpenResult(false, CompanionNotice.VERIFICATION_FAILED, null)
        val previous = records.value.firstOrNull { it.peripheral.equals(peripheral, ignoreCase = true) }
        val credential = credentials.value.firstOrNull { it.peripheral.equals(peripheral, ignoreCase = true) }
        val expected = previous ?: credential
        val decision = DeviceContinuityPolicy.evaluate(
            expected?.let { DeviceContinuityPolicy.Identity(it.peripheral, it.device, it.thing, it.firmware) },
            DeviceContinuityPolicy.Identity(peripheral, device, thing, firmware),
            authenticatedBle = true,
        )
        identityChecked(peripheral, decision is DeviceContinuityPolicy.Decision.Accept)
        if (decision is DeviceContinuityPolicy.Decision.Reject) {
            val notice = when (decision.reason) {
                DeviceContinuityPolicy.Reason.HARDWARE_CHANGED, DeviceContinuityPolicy.Reason.HARDWARE_MISSING -> CompanionNotice.HARDWARE_CHANGED
                else -> CompanionNotice.INFO_INVALID
            }
            return SensorOpenResult(false, notice, null)
        }
        decision as DeviceContinuityPolicy.Decision.Accept
        val staleCredential = credential?.takeIf { it.device != device.lowercase() || it.thing != thing || decision.invalidateLanToken }
        val older = (listOfNotNull(expected?.thing?.takeIf { it != thing }) + previous?.olderThings.orEmpty())
            .filter { it != thing }.distinct()
        // [name] can be one CoreBluetooth or an earlier scan holds from before a reflash.
        val right = if (decision.hardwareRepinned) {
            SensorName.afterReflash(previous?.name, name?.takeIf { it.isNotBlank() }, expected?.device, device)
        } else {
            SensorName.onConnect(previous?.name, name, device)
        }
        save(IosKnown.remember(records.value, KnownRecord(peripheral, right, thing, device.lowercase(), now(), older, firmware)))
        if (decision.thingChanged) expected?.thing?.let { gone -> forgetScope.launch { thingGone(gone) } }
        return SensorOpenResult(true, null, staleCredential?.device)
    }

    /** The Keychain credentials, as three lists of the same length. Never the token. */
    fun credentialsChanged(peripherals: List<String>, things: List<String>, devices: List<String>) {
        credentials.value = peripherals.indices.filter { it < things.size && it < devices.size }.map {
            KnownRecord(peripherals[it], null, things[it], devices[it].lowercase(), null)
        }
    }

    /** A Collect all step ended. [ok] is true when every listed file is on this phone. */
    fun collectFinished(id: String, ok: Boolean) {
        val q = queue ?: return
        q.finished(id, ok).forEach { collect(it.id, it.wifiName) }
        settle(q)
    }

    /** Whether a failed Wi-Fi step of the pass going now may try again over Bluetooth. */
    fun collectRetries(id: String): Boolean {
        val q = queue ?: return false
        return !collectCancelled && id.lowercase() !in forgottenCollectIds && id in q.runningIds
    }

    /** Leaving the foreground ends Collect all. A running step finishes or fails on its own. */
    fun cancelCollectAll() {
        val q = queue ?: return
        collectCancelled = true
        q.cancel()
        settle(q)
    }

    /**
     * One rule for every user path on a sensor id. The user wins, so Collect all stops first when the
     * action targets a sensor the pass holds now or still plans. Its running step finishes on its
     * own. A [takesBluetooth] action, opening a sensor, also stops a pass whose running step is on
     * Bluetooth, because the phone holds one Bluetooth link. Any other action leaves the pass going.
     */
    fun userFirst(action: (String) -> Unit, takesBluetooth: Boolean = false): (String) -> Unit = { id ->
        stopCollectAllFor(id, takesBluetooth)
        action(id)
    }

    fun <B> userFirst(action: (String, B) -> Unit): (String, B) -> Unit = { id, b ->
        stopCollectAllFor(id, takesBluetooth = false)
        action(id, b)
    }

    private fun stopCollectAllFor(id: String, takesBluetooth: Boolean) {
        val q = queue ?: return
        val targeted = (q.runningIds + q.plannedIds).any { it.equals(id, ignoreCase = true) }
        val onBluetooth = takesBluetooth && q.runningSteps.any { it.route == CollectRoute.BLUETOOTH }
        if (targeted || onBluetooth) cancelCollectAll()
    }

    /**
     * The name the pages show for a row id, the Wi-Fi name, the saved one, or the one of the scan while none is saved. A name
     * of an earlier scan or of CoreBluetooth can be from before a reflash.
     */
    internal fun nameFor(id: String): String? =
        if (id.startsWith(IosKnown.WIFI_PREFIX)) {
            id.removePrefix(IosKnown.WIFI_PREFIX)
        } else {
            savedName(id) ?: state.devices.firstOrNull { it.id == id }?.shownName(saved = null)
        }

    private fun savedName(id: String): String? = records.value.savedName(id)

    private fun List<KnownRecord>.savedName(id: String): String? = firstOrNull { it.peripheral.equals(id, ignoreCase = true) }?.name

    /** The name saved for the sensor at [id], again each time it changes. Null while none is saved. */
    internal fun savedNames(id: String): Flow<String?> = records.map { it.savedName(id) }.distinctUntilChanged()

    internal fun nowMs(): Long = now()

    /** The 12-hex hardware id INFO gave for this peripheral, so Swift can find its Wi-Fi session. */
    fun deviceFor(peripheral: String): String? =
        (records.value + credentials.value).firstOrNull { it.peripheral.equals(peripheral, ignoreCase = true) }?.device

    /** The saved peripheral id for a 12-hex hardware id, so a retry can reopen its Bluetooth link. */
    fun peripheralFor(device: String): String? =
        (records.value + credentials.value).firstOrNull { it.device.equals(device, ignoreCase = true) }?.peripheral

    /** The verified thing for a previously opened peripheral. This is only a discovery hint. */
    fun thingFor(peripheral: String): String? =
        (records.value + credentials.value).firstOrNull { it.peripheral.equals(peripheral, ignoreCase = true) }?.thing

    /** Current and earlier authenticated BLE thing epochs for this saved sensor's archive. */
    fun thingsFor(peripheral: String): List<String> {
        val record = records.value.firstOrNull { it.peripheral.equals(peripheral, ignoreCase = true) }
        return if (record != null) listOf(record.thing) + record.olderThings else listOfNotNull(thingFor(peripheral))
    }

    /** Resolve an active Wi-Fi service back to its enrolled sensor's navigation id. */
    fun peripheralForLan(name: String): String? {
        state.lanInfo[name]?.dev?.let { verified ->
            return (credentials.value + records.value).firstOrNull {
                it.device.equals(verified, ignoreCase = true)
            }?.peripheral
        }
        val thing = state.lanInfo[name]?.thing ?: state.lanThings[name]?.takeIf(String::isNotEmpty) ?: return null
        return (credentials.value + records.value).firstOrNull { it.thing == thing }?.peripheral
    }

    private val openRequests = MutableStateFlow(false)

    /** True after a tapped Auto-sync summary asked for My devices, until the shell shows it. */
    internal val openRequested: StateFlow<Boolean> get() = openRequests.asStateFlow()

    /** The user tapped an Auto-sync summary. The shell opens My devices once it is on screen. */
    fun openMyDevices() {
        openRequests.value = true
    }

    internal fun openHandled() {
        openRequests.value = false
    }

    /** Whether this phone has a sensor, once the saved ones were read or could not be. It decides where the app opens. */
    internal suspend fun hasSensor(): Boolean {
        read.await()
        return knownNow().isNotEmpty()
    }

    internal fun knownNow(): List<KnownSensor> = IosKnown.merge(records.value, credentials.value)

    internal fun wifiNow(): List<WifiSensor> = state.lanDevices.map { WifiSensor(it, state.lanThings[it]?.takeIf(String::isNotEmpty)) }

    internal fun activeNow(): List<ActiveLink> {
        val failedId = state.failedId ?: state.refusedId
        val name = (state.selectedId ?: state.reconnectingId ?: failedId)?.let(::nameFor)
        val progress = state.syncProgress
        return IosKnown.active(
            state.selectedId, state.connected, state.syncBusy, progress?.filesDone ?: 0, progress?.filesTotal ?: 0, name, state.lanSessions,
            reconnectingId = state.reconnectingId,
            failedId = failedId,
            bluetoothBackground = state.bluetoothBackground,
            lanPaused = state.lanPaused,
            lanBackground = state.lanBackground,
            failure = state.refusedId?.takeIf { it == failedId }?.let { state.identityRefusal(it, thing = null) },
            lanThings = state.lanThings,
        )
    }

    internal fun startCollectAll() {
        if (queue?.active == true) return
        val known = knownNow()
        val plan = CollectAllPlan.plan(known, wifiNow(), IosKnown.busyIds(activeNow(), state.lanThings, known))
        if (plan.isEmpty()) return
        val q = CollectAllQueue(plan)
        queue = q
        collectCancelled = false
        forgottenCollectIds.clear()
        collecting.value = true
        q.start().forEach { collect(it.id, it.wifiName) }
        settle(q)
    }

    private fun settle(q: CollectAllQueue) {
        if (queue !== q) return
        if (q.active) {
            collectAllChanged?.invoke(q.succeeded + q.failed, q.total)
        } else {
            queue = null
            collecting.value = false
            collectAllChanged?.invoke(0, 0)
        }
    }

    /**
     * A confirmed Forget, run in [forgetScope]. Collect all drops the sensor's step at once, and a
     * running step on it finishes without a Bluetooth fallback, while the rest of the pass goes on.
     * A removal that fails keeps the record, so the sensor stays listed and Forget can run again.
     * The log names the error class only.
     */
    internal fun forgetLater(id: String): Job {
        queue?.let { q ->
            forgottenCollectIds += id.lowercase()
            q.cancel(id)
            settle(q)
        }
        return forgetScope.launch {
            try {
                forgetNow(id)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                println("forget kept the record: ${e::class.simpleName}")
            }
        }
    }

    /**
     * The cells and the nickname go before the record. A record kept while they are removed lets
     * a Forget that stopped halfway run again, so neither outlives its sensor. The record leaves the
     * list only once the store removed it.
     */
    internal suspend fun forgetNow(id: String) {
        read.await()
        val device = (records.value + credentials.value).firstOrNull { it.peripheral.equals(id, ignoreCase = true) }?.device
        val credentialThings = credentials.value.filter { it.peripheral.equals(id, ignoreCase = true) }.map { it.thing }
        // The store's Things too, so a session whose read failed still drops older Things' cells (#407).
        forgetPlaces((thingsFor(id) + storage.things(id) + credentialThings).distinct())
        forgetSettings(id)
        storage.forget(id)
        records.value = IosKnown.forget(records.value, id)
        credentials.value = IosKnown.forget(credentials.value, id)
        forget(id, device)
    }

    private fun save(list: List<KnownRecord>) {
        records.value = list
        storage.save(list)
    }

    private val store = object : KnownDeviceStore {
        override val devices: Flow<List<KnownSensor>> = combine(records, credentials) { r, c -> IosKnown.merge(r, c) }
    }

    private val radio = object : DeviceRadio {
        override val nearby = combine(snapshotFlow { state.devices }, records) { seen, _ -> seen.map { NearbySensor(it.id, it.shownName(savedName(it.id)), it.rssi, advertFlags = it.advertFlags, seenMs = it.seenMs) } }
        override val scanning = snapshotFlow { state.scanning || state.lanScanning }
        override val scanProblem = snapshotFlow {
            when {
                state.lanAccessDenied -> ScanProblem.LOCAL_NETWORK_DENIED
                state.bluetoothPoweredOff -> ScanProblem.BLUETOOTH_OFF
                else -> null
            }
        }
        override val wifi = snapshotFlow { wifiNow() }

        // Reads the known records too, so a renamed link follows them.
        override val active = combine(snapshotFlow { activeNow() }, records) { _, _ -> activeNow() }
        override fun startScan() = this@DevicesBridge.startScan()
        override fun stopScan() = this@DevicesBridge.stopScan()
    }

    private val collectPort = object : CollectAllPort {
        override val running: Flow<Boolean> = collecting
        override fun collectAll() = startCollectAll()
    }

    /** A controller for one My devices entry, cleared with its scope. */
    internal fun controller(scope: CoroutineScope): DevicesController =
        DevicesController(scope, store, radio, IosKnown.withDays(archive.map(IosKnown::glance), latestDay), collectPort, setup = setup, nicknames = nicknames, newest = newest)

    internal companion object {
        /** How long [afterRecordsRead] waits for the saved records before it gives up. */
        const val RECORDS_WAIT_MS = 2_000L

        /** The first pause before a failed read of the saved records runs again. It doubles up to [LONGEST_RETRY_MS]. */
        const val RETRY_MS = 1_000L

        const val LONGEST_RETRY_MS = 30_000L
    }
}

/** The pipe up to the sensor at [address] for a Thing page chip, LAN before Bluetooth, null while no link is up. */
internal fun DevicesBridge.transportFor(address: String): TransportKind? = when {
    state.connectedLanForThing(thingFor(address)) != null -> TransportKind.LAN
    state.connected && state.selectedId.equals(address, ignoreCase = true) -> TransportKind.BLE
    else -> null
}
