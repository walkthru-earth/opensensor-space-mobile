package space.opensensor.devices

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.channelFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import space.opensensor.data.history.LatestReading
import space.opensensor.data.sync.SetupSighting
import space.opensensor.data.sync.ThingSetupWatch

/**
 * The sensors this phone connected to before. Android reads Room, iOS reads the Keychain
 * credentials and the receipt index. Neither hands a token to this module.
 */
interface KnownDeviceStore {
    val devices: Flow<List<KnownSensor>>
}

/** The Bluetooth scan and the Wi-Fi browser, as plain values. */
interface DeviceRadio {
    val nearby: Flow<List<NearbySensor>>
    val scanning: Flow<Boolean>
    val scanProblem: Flow<ScanProblem?>
    val wifi: Flow<List<WifiSensor>>
    val active: Flow<List<ActiveLink>>

    /** Starts scanning. Only called once Bluetooth is allowed. */
    fun startScan()
    fun stopScan()
}

/** One pass over every known sensor, one link per thing. */
interface CollectAllPort {
    val running: Flow<Boolean>
    fun collectAll()
}

/**
 * The state of My devices, from the ports. A plain class, so Android wraps it in a ViewModel and
 * iOS keeps one per screen. Forget lives on the sensor's own Today page.
 *
 * [nicknames] is what the person calls each sensor on this phone, by lowercase id.
 *
 * [newest] is the last 15 minutes with a reading of a thing in the archive of this phone, the number on its card.
 *
 * [setup] is the app's one [ThingSetupWatch] (#272). The scan feeds it, and it marks the rows that
 * ask for setup.
 */
class DevicesController(
    private val scope: CoroutineScope,
    private val known: KnownDeviceStore,
    private val radio: DeviceRadio,
    archive: Flow<Map<String, ArchiveGlance>>,
    private val collect: CollectAllPort,
    setup: ThingSetupWatch? = null,
    nicknames: Flow<Map<String, String>> = flowOf(emptyMap()),
    newest: (thing: String) -> Flow<LatestReading?> = { flowOf(null) },
) {
    private val needs: Flow<List<String>> = setup?.needs(
        radio.nearby.map { seen -> seen.map { SetupSighting(it.id, it.advertFlags, it.seenMs) } },
    ) ?: flowOf(emptyList())

    private val inputs: Flow<ListInputs> = combine(radio.nearby, known.devices, radio.wifi, radio.active, archive.withNewest(newest)) { n, k, w, a, g -> ListInputs(n, k, w, a, g) }

    private val merged: Flow<DeviceList> = combine(inputs, needs, nicknames) { i, n, called ->
        DeviceListMerge.merge(i.nearby, i.known, i.wifi, i.active, i.archive, n.mapTo(HashSet()) { it.lowercase() }, called)
    }

    val state: StateFlow<DevicesUiState> = combine(merged, radio.scanning, radio.scanProblem, collect.running) { list, s, p, c ->
        DevicesUiState(list = list, scanning = s, scanProblem = p, collecting = c)
    }.stateIn(scope, SharingStarted.Eagerly, DevicesUiState())

    /**
     * Handles the actions that need no platform. The route handles [DevicesAction.Open],
     * [DevicesAction.Add] and [DevicesAction.FinishSetup], which open a page.
     */
    fun onAction(action: DevicesAction) {
        when (action) {
            DevicesAction.StartScan -> radio.startScan()
            DevicesAction.StopScan -> radio.stopScan()
            DevicesAction.CollectAll -> if (!state.value.collecting) collect.collectAll()
            is DevicesAction.Open, is DevicesAction.Add, is DevicesAction.FinishSetup, DevicesAction.OpenPrivacy -> Unit
        }
    }

    private class ListInputs(
        val nearby: List<NearbySensor>,
        val known: List<KnownSensor>,
        val wifi: List<WifiSensor>,
        val active: List<ActiveLink>,
        val archive: Map<String, ArchiveGlance>,
    )
}

/**
 * These glances with the newest reading of each thing from [newest]. The cards show at once and each number joins
 * when its archive answers, so a slow thing never holds back another, and a read that fails leaves its card without one.
 * A new thing starts the reads again, and the others keep what they said last until they answer.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun Flow<Map<String, ArchiveGlance>>.withNewest(newest: (thing: String) -> Flow<LatestReading?>): Flow<Map<String, ArchiveGlance>> = flow {
    val answers = MutableStateFlow(emptyMap<String, Answer>())
    val reads = map { it.keys }.distinctUntilChanged().flatMapLatest { things ->
        answers.update { it.filterKeys(things::contains) }
        channelFlow<Nothing> {
            for (thing in things) launch { newest(thing).catch { emit(null) }.collect { reading -> answers.update { it + (thing to Answer(reading)) } } }
        }
    }
    val glances = combine(this@withNewest, answers) { glances, read -> glances.mapValues { (thing, glance) -> glance.copy(newest = read[thing]?.reading, newestRead = thing in read) } }
    emitAll(merge(glances, reads))
}

/** What the archive said of a thing, null when it has no reading. */
private class Answer(val reading: LatestReading?)
