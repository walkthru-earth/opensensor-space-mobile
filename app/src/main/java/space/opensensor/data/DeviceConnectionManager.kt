package space.opensensor.data

import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.plus
import space.opensensor.collection.StopSource
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.coroutines.ApplicationScope
import space.opensensor.data.coroutines.IoDispatcher
import space.opensensor.data.lan.LanDiscoveryState
import java.util.concurrent.locks.ReentrantLock
import javax.inject.Inject
import javax.inject.Provider
import javax.inject.Singleton
import kotlin.concurrent.withLock

/** One process-owned controller per stable public BLE endpoint; UI selection never closes another. */
@OptIn(ExperimentalCoroutinesApi::class)
@Singleton
class DeviceConnectionManager @Inject constructor(
    private val factory: Provider<DeviceFacade>,
    private val discovery: LanDiscoveryState,
    private val admission: CollectionAdmission,
    @ApplicationScope appScope: CoroutineScope,
    @IoDispatcher io: CoroutineDispatcher,
) {
    private val scope = appScope + io
    private val controllers = MutableStateFlow<Map<String, DeviceFacade>>(emptyMap())

    private val lock = ReentrantLock()

    fun controller(address: String): DeviceFacade = lock.withLock {
        controllers.value[address] ?: factory.get().also {
            it.bind(address)
            controllers.value = controllers.value + (address to it)
        }
    }

    val lanDevices get() = discovery.devices

    /** Every resolved Wi-Fi service, with its Thing once matched, for the Wi-Fi rows of My devices. */
    val lanServices get() = discovery.services
    val lanDiscoveryError get() = discovery.error
    fun setLanDiscoveryActive(active: Boolean) = discovery.setActive(active)

    val snapshots: StateFlow<List<DeviceSnapshot>> = controllers.flatMapLatest { all ->
        if (all.isEmpty()) {
            flowOf(emptyList())
        } else {
            combine(
                all.map { (address, controller) ->
                    val connection = combine(controller.connectionState, controller.displayName, ::Pair)
                    combine(connection, controller.sync, controller.reconnecting, controller.foregroundNeeded, controller.ownership) { (connection, name), progress, reconnect, needed, ownership ->
                        DeviceSnapshot(address, name, connection, progress, reconnect, needed, controller.backgroundOwner.value, ownership)
                    }
                }
            ) { it.toList() }
        }
    }.stateIn(scope, SharingStarted.Eagerly, emptyList())

    fun isOwned(address: String): Boolean = controllers.value[address]?.interactiveSessionAddress != null

    fun hasInteractiveCollection(): Boolean = admission.hasInteractive

    /** Notification Stop targets interactive transfers only; workers retain their own cancel action. */
    fun cancelInteractive(by: StopSource = StopSource.USER) {
        controllers.value.values.filter { it.backgroundOwner.value == null }.forEach {
            it.stop(by)
        }
    }
}

data class DeviceSnapshot(
    val address: String,
    val name: String?,
    val connection: ConnectionState,
    val progress: SyncProgress,
    val reconnect: ReconnectState?,
    val foregroundNeeded: Boolean,
    val backgroundOwner: String?,
    val ownership: DeviceOwnership = DeviceOwnership.IDLE,
)

/**
 * App-wide "a collection is queued or running": a one-time background request waits or runs
 * ([workActive]) or any device is held by an interactive or background collection.
 */
fun anyCollectionActive(workActive: Boolean, devices: List<DeviceSnapshot>): Boolean =
    workActive || devices.any { it.ownership != DeviceOwnership.IDLE || it.progress.running }

/** Aggregate counts without assigning one device's current filename or reconnect state to another. */
fun collectionProgress(devices: List<DeviceSnapshot>): SyncProgress = SyncProgress(
    running = devices.any { it.progress.running },
    filesTotal = devices.sumOf { it.progress.filesTotal },
    filesDone = devices.sumOf { it.progress.filesDone },
    bytesTotal = devices.sumOf { it.progress.bytesTotal },
    bytesDone = devices.sumOf { it.progress.bytesDone },
    bytesPerSecond = devices.sumOf { it.progress.bytesPerSecond },
    windowsRecovered = devices.sumOf { it.progress.windowsRecovered },
)
