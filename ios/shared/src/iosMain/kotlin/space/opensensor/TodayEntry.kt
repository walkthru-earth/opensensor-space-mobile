package space.opensensor

import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.snapshotFlow
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import androidx.lifecycle.viewmodel.compose.viewModel
import kotlinx.coroutines.flow.map
import space.opensensor.data.history.MetricCatalog
import space.opensensor.settings.SettingsRepository
import space.opensensor.today.NowCard
import space.opensensor.today.TodayAction
import space.opensensor.today.TodayController
import space.opensensor.today.TodayScreen
import space.opensensor.today.keptReading
import space.opensensor.today.keptThing
import space.opensensor.today.pm25NowCast
import space.opensensor.today.todaySoFar
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem

/** The companion state and the Swift verbs Today uses, made once per window. */
internal class CompanionToday(val state: CompanionState, val actions: CompanionLinkActions, val links: DeviceConfigLinks)

/**
 * Holds the Today controller for one Today entry, so it survives recomposition and is cleared when
 * the entry leaves the back stack. Today so far reads the hourly tier of the phone archive, the
 * same reader History uses.
 */
private class TodayHolder(today: CompanionToday, devices: DevicesBridge, address: String, settings: SettingsRepository) : ViewModel() {
    // The one link may hold another sensor. Its INFO must not fill this sensor's Today so far.
    private val info = snapshotFlow {
        val lan = today.state.connectedLanForThing(devices.thingFor(address))
        lan?.let(today.state.lanInfo::get) ?: today.state.info?.takeIf { today.state.selectedId == address }
    }

    /** What the archive has of this sensor, which needs no link. */
    private val savedThing = devices.known.map { devices.thingFor(address) }
    private val metricsOf = { thing: String -> MetricCatalog.shared.observe(thing, IosArchive.index) }

    /** The quiet page 1 read of the GPS line, the one Device settings makes. */
    private val config = IosDeviceConfigSource(address, today.state, devices, today.links, viewModelScope, IosArchive.places)
    val controller = TodayController(
        scope = viewModelScope,
        source = CompanionTodaySource(
            scope = viewModelScope,
            state = today.state,
            address = address,
            archive = IosArchive.index.observeAll(),
            todaySoFar = todaySoFar(info, IosArchive.reader::observeHourlyDay, kept = keptThing(savedThing, IosArchive.tiers, metricsOf)),
            actions = today.actions,
            thingFor = devices::thingFor,
            nameFor = devices::nameFor,
            location = config::peekLocation,
        ),
        detailLevel = settings.detailLevel,
        nowCast = pm25NowCast(info, IosArchive.reader::observeHourlyDay),
        nickname = settings.nickname(address),
        kept = keptReading(savedThing, IosArchive.tiers, metricsOf),
    )
}

/** What the sensor at [address] measures now, on the page of the Add sensor wizard before its first step. */
@Composable
internal fun SensorNow(address: String, today: CompanionToday, devices: DevicesBridge, units: UnitSystem) {
    val controller = viewModel(key = "now-$address") { TodayHolder(today, devices, address, settingsRepository) }.controller
    NowCard(controller, units = remember(units) { UnitFormatter(units) })
}

/**
 * Today of one Bluetooth sensor (`:feature:today`), the screen Android shows. Smart Sync, Reconnect,
 * Disconnect and Forget run here. Every other action goes to [onNavigate]. Reconnect is the tap that asks
 * for Bluetooth, since opening the sensor from My devices never does (#147).
 */
@Composable
internal fun TodayEntry(
    address: String,
    today: CompanionToday,
    devices: DevicesBridge,
    settings: SettingsRepository,
    units: UnitSystem,
    requestBluetooth: () -> Unit,
    onNavigate: (TodayAction) -> Unit,
) {
    val controller = viewModel(key = "today-$address") { TodayHolder(today, devices, address, settings) }.controller
    val bluetooth = rememberIosBluetoothAccess(devices.state, requestBluetooth)
    TodayScreen(
        controller = controller,
        units = remember(units) { UnitFormatter(units) },
        // iOS cannot remove the system Bluetooth bond, so the Forget dialog says so.
        explainSystemBond = true,
        onAction = { action ->
            when (action) {
                TodayAction.SmartSync -> controller.smartSync()
                TodayAction.StopSync -> controller.stopSync()
                // A refusal still reconnects, over the Wi-Fi link when the sensor has one.
                TodayAction.Reconnect -> bluetooth.run(onDeclined = controller::reconnect, action = controller::reconnect)
                // My devices shows it as known.
                TodayAction.Disconnect -> {
                    controller.disconnect()
                    onNavigate(TodayAction.OpenDevices)
                }
                // Drops the cells, then the record and its Wi-Fi access, then closes the links through Swift.
                // It outlives this screen, as Android's Forget runs in its app scope.
                TodayAction.Forget -> {
                    controller.disconnect()
                    devices.forgetLater(address)
                    onNavigate(TodayAction.OpenDevices)
                }
                else -> onNavigate(action)
            }
        },
    )
}
