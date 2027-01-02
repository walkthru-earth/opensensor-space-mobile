package space.opensensor.ui.history

import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistoryRepository
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.local.database.ThingEpochDao
import space.opensensor.data.settings.AppSettings
import space.opensensor.history.HistoryController
import space.opensensor.history.SensorName
import space.opensensor.history.withOtherSensors
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.nicknameOf

/**
 * The Android host of the shared [HistoryController]: Room's index and tiers through
 * [HistoryRepository], the thing from the known device and its generations from the epoch table.
 * History works from the archive alone, no session needed, and shows the link chip when one exists.
 */
@HiltViewModel(assistedFactory = HistoryViewModel.Factory::class)
class HistoryViewModel @AssistedInject constructor(
    manager: DeviceConnectionManager,
    @Assisted deviceAddress: String,
    history: HistoryRepository,
    knownDeviceDao: KnownDeviceDao,
    epochDao: ThingEpochDao,
    settings: AppSettings,
) : ViewModel() {
    @AssistedFactory
    interface Factory {
        fun create(deviceAddress: String): HistoryViewModel
    }

    private val known = knownDeviceDao.observeAll()
    private val generations = epochDao.observeForDevice(deviceAddress).map { epochs -> epochs.map { it.thing } }

    val controller = HistoryController(
        scope = viewModelScope,
        reader = history.reader,
        tiers = history.tiers,
        index = history.index,
        catalog = MetricCatalog.shared,
        templates = FileTemplates.SERVED,
        currentThing = known.map { list -> list.firstOrNull { it.address == deviceAddress }?.thing },
        things = withOtherSensors(generations, history.index),
        trackWindow = history.tracks::observeWindow,
        severalSensors = true,
        sensorNames = combine(known, generations, settings.nicknames) { devices, own, called -> sensorNames(devices, deviceAddress, own, called) },
        own = generations,
    )

    val transport: StateFlow<TransportKind?> = manager.controller(deviceAddress).activeTransport

    /** What the page calls the sensor. */
    val sensor: StateFlow<String?> = combine(manager.controller(deviceAddress).displayName, settings.nickname(deviceAddress)) { own, called -> called ?: own }
        .stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), null)

    val level: StateFlow<DetailLevel> = settings.detailLevel.stateIn(viewModelScope, SharingStarted.WhileSubscribed(5_000), DetailLevel.SIMPLE)
}

/** What to call each Thing of the chips: the saved sensors, by the given name before their own, and the [own] generations of the one at [address]. */
internal fun sensorNames(devices: List<KnownDevice>, address: String, own: List<String>, nicknames: Map<String, String>): Map<String, SensorName> {
    fun name(device: KnownDevice) = nicknames.nicknameOf(device.address) ?: device.name
    val page = devices.firstOrNull { it.address == address }
    val earlier = page?.let { own.associateWith { _ -> SensorName(name(page), earlier = true) } }.orEmpty()
    return earlier + devices.mapNotNull { d -> d.thing?.let { it to SensorName(name(d)) } }
}
