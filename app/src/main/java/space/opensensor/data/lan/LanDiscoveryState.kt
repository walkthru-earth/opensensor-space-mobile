package space.opensensor.data.lan

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.cancelChildren
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.plus
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import space.opensensor.data.coroutines.ApplicationScope
import space.opensensor.data.coroutines.IoDispatcher
import space.opensensor.data.local.database.KnownDeviceDao
import javax.inject.Inject
import javax.inject.Singleton

/** Discovered LAN targets keyed by thing, as the repository reads them. */
interface LanTargets {
    val devices: StateFlow<Map<String, LanDevice>>
    val error: StateFlow<String?>
}

/**
 * Shared foreground discovery; controllers consume its targets without each starting a browse.
 * TXT names no Thing (#172), so each service is matched to a known Thing by its `thash`
 * ([LanServiceMatch]) against the Things in `known_device`, again whenever that list changes.
 */
@Singleton
class LanDiscoveryState @Inject constructor(
    private val discovery: LanDiscovery,
    private val knownDeviceDao: KnownDeviceDao,
    @ApplicationScope appScope: CoroutineScope,
    @IoDispatcher io: CoroutineDispatcher,
) : LanTargets {
    private val scope = appScope + io
    private val _devices = MutableStateFlow<Map<String, LanDevice>>(emptyMap())

    /** Connectable services matched to a known Thing, keyed by that Thing. */
    override val devices: StateFlow<Map<String, LanDevice>> = _devices.asStateFlow()
    private val _services = MutableStateFlow<List<LanDevice>>(emptyList())

    /**
     * Every resolved service with a well formed `thash`, matched or not, for the Wi-Fi rows of My
     * devices. A service with a missing or malformed `thash` is skipped quietly.
     */
    val services: StateFlow<List<LanDevice>> = _services.asStateFlow()
    private val _error = MutableStateFlow<String?>(null)
    override val error: StateFlow<String?> = _error.asStateFlow()
    private var job: Job? = null

    /** The last resolved services of the current browse, by instance name, before matching. */
    private var resolved: Map<String, LanDevice> = emptyMap()
    private var generation = 0L
    private val browseMutex = Mutex()

    @Synchronized
    fun setActive(active: Boolean) {
        // Permission or lifecycle recomposition can ask for the same active state again. Keep
        // the current NSD browse instead of tearing it down and losing its resolved targets.
        if (active && job?.isActive == true) return
        generation++
        val run = generation
        job?.cancel()
        job = null
        resolved = emptyMap()
        _devices.value = emptyMap()
        _services.value = emptyList()
        if (!active) return
        _error.value = null
        job = scope.launch {
            try {
                // A rapid stop/start must wait until the previous callbackFlow has unregistered
                // its NSD listener before a new browse asks Android for the same service.
                browseMutex.withLock {
                    coroutineScope {
                        val things = knownDeviceDao.observeAll()
                            .map { rows -> rows.mapNotNull { it.thing }.toSet() }
                            .distinctUntilChanged()
                            .stateIn(this)
                        // A Thing saved after the services resolved matches them without a new browse.
                        launch { things.collect { publish(run, null, it) } }
                        // Ends when the browse ends, as before, so a later setActive starts a new one.
                        discovery.discover().collect { event ->
                            when (event) {
                                is LanDiscovery.Event.Devices -> publish(run, event.devices, things.value)
                                is LanDiscovery.Event.Failed -> synchronized(this@LanDiscoveryState) {
                                    if (run == generation) {
                                        resolved = emptyMap()
                                        _devices.value = emptyMap()
                                        _services.value = emptyList()
                                        _error.value = event.message
                                    }
                                }
                            }
                        }
                        coroutineContext.cancelChildren()
                    }
                }
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                synchronized(this@LanDiscoveryState) {
                    if (run == generation) {
                        _devices.value = emptyMap()
                        _services.value = emptyList()
                        _error.value = e.message ?: "mDNS browse failed"
                    }
                }
            }
        }
    }

    /** Matches [devices] (or the last resolved ones when null) to [things] and publishes both views. */
    private fun publish(run: Long, devices: Map<String, LanDevice>?, things: Set<String>) = synchronized(this) {
        if (run != generation) return@synchronized
        if (devices != null) resolved = devices
        val services = resolved.values.filter { it.thash != null }.map { it.matched(things) ?: it }
        _services.value = services
        _devices.value = services.filter { it.isConnectable }.associateBy { it.thing!! }
    }
}
