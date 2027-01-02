package space.opensensor.ui.setup

import android.content.Context
import androidx.lifecycle.ViewModel
import androidx.lifecycle.viewModelScope
import dagger.assisted.Assisted
import dagger.assisted.AssistedFactory
import dagger.assisted.AssistedInject
import dagger.hilt.android.lifecycle.HiltViewModel
import dagger.hilt.android.qualifiers.ApplicationContext
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.dropWhile
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.BleConnectionFailure
import space.opensensor.data.ble.BluetoothStatus
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.local.database.KnownDevice
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.settings.SettingsRepository
import space.opensensor.setup.SetupCandidate
import space.opensensor.setup.SetupController
import space.opensensor.setup.SetupLink
import space.opensensor.setup.SetupPort
import space.opensensor.ui.permissions.hasBluetoothPermissions

/**
 * The Android [SetupPort] behind the shared wizard. Pairing opens the same [DeviceConnectionManager] link the Device page uses, so the known row is written by the link
 * owner only once the identity check passed. The nickname stays in [SettingsRepository] on the
 * phone.
 */
@HiltViewModel(assistedFactory = SetupViewModel.Factory::class)
class SetupViewModel @AssistedInject constructor(
    @ApplicationContext private val context: Context,
    private val manager: DeviceConnectionManager,
    private val knownDeviceDao: KnownDeviceDao,
    private val settings: SettingsRepository,
    @Assisted("resume") resume: String?,
    @Assisted("pick") pick: String?,
    @Assisted("pickName") pickName: String?,
    @Assisted("goesOn") goesOn: Boolean,
    @Assisted("typed") typed: String?,
) : ViewModel() {

    @AssistedFactory
    interface Factory {
        fun create(
            @Assisted("resume") resume: String?,
            @Assisted("pick") pick: String?,
            @Assisted("pickName") pickName: String?,
            @Assisted("goesOn") goesOn: Boolean,
            @Assisted("typed") typed: String?,
        ): SetupViewModel
    }

    /**
     * The failure the last accepted connect replaced, with its lowercase id, until [SetupPort.link] of
     * that id skips it. The wizard links one sensor at a time, so a connect to another drops it.
     */
    private var staleFailure: Pair<String, ConnectionState.Failed>? = null

    /** The sensor whose connection this wizard began, as one that Smart Sync opened is not its to end. */
    private var began: String? = null

    private val port = object : SetupPort {
        override fun connect(id: String, name: String?) {
            if (!bluetoothReady()) return
            val facade = manager.controller(id)
            val state = facade.connectionState.value
            if (state.isReady || state.isBusy) return
            staleFailure = null
            if (!facade.connect(id, name)) return
            began = id
            if (state is ConnectionState.Failed) staleFailure = id.lowercase() to state
        }

        override fun stop(id: String) {
            if (began != id) return
            began = null
            val facade = manager.controller(id)
            if (!facade.connectionState.value.isReady) facade.disconnect()
        }

        override fun link(id: String): Flow<SetupLink> = flow {
            if (!bluetoothReady()) return@flow emit(SetupLink.NoBluetooth)
            val facade = manager.controller(id)
            val stale = staleFailure?.takeIf { it.first == id.lowercase() }?.second
            if (stale != null) staleFailure = null
            var bonding = false
            emitAll(
                combine(facade.connectionState.skipStale(stale, facade.connectsRunning, facade.connectFailure), facade.info) { state, info ->
                    if (state is ConnectionState.Bonding) bonding = true
                    setupLink(state, info?.proto, info != null, bonding)
                }.distinctUntilChanged(),
            )
        }

        override fun savedName(id: String): Flow<String?> = knownDeviceDao.observeAll().savedName(id)

        override suspend fun nickname(id: String): String? = settings.nicknames.first()[id.lowercase()]

        override suspend fun saveNickname(id: String, nickname: String?) = settings.setNickname(id, nickname)
    }

    private fun bluetoothReady() = hasBluetoothPermissions(context) && BluetoothStatus.isEnabled(context)

    val controller = SetupController(
        viewModelScope,
        port,
        resumeId = resume,
        pick = pick?.let { SetupCandidate(it, pickName) },
        goesOn = goesOn,
        typed = typed,
    )
}

/** The name saved for the sensor at [address], again each time it changes. */
internal fun Flow<List<KnownDevice>>.savedName(address: String): Flow<String?> =
    map { list -> list.firstOrNull { it.address.equals(address, ignoreCase = true) }?.name }.distinctUntilChanged()

/**
 * Drops the leading [stale] failure the shared state still holds after a retry, while that retry's
 * connect still [running] or no new [failure] was recorded. The same instance, never an equal one,
 * so a new failure with the same words still shows. Once no connect runs and a failure was recorded
 * since the retry cleared it, the failure shows even when the state never moved, because a retry
 * that failed the same way leaves an equal state that a StateFlow does not emit. A connect that ends
 * at once with no failure stays hidden until the lagging state moves on.
 */
internal fun Flow<ConnectionState>.skipStale(stale: ConnectionState.Failed?, running: Flow<Int>, failure: Flow<Any?>): Flow<ConnectionState> =
    if (stale == null) {
        this
    } else {
        combine(this, running, failure) { state, connects, failed -> Triple(state, connects, failed) }
            .dropWhile { (state, connects, failed) -> state === stale && (connects > 0 || failed == null) }
            .map { it.first }
            .distinctUntilChanged()
    }

/**
 * What the wizard sees of one Android link. The proto gate fails the link before INFO is kept, so old
 * firmware shows as [SetupLink.UpdateFirmware] rather than as an unreachable sensor.
 */
internal fun setupLink(state: ConnectionState, proto: Int?, hasInfo: Boolean, bonding: Boolean): SetupLink = when (state) {
    is ConnectionState.Ready -> if (!hasInfo) SetupLink.Connecting else SetupLink.Ready(proto)
    is ConnectionState.Failed -> when {
        BleConnectionFailure.needsFirmwareUpdate(state) -> SetupLink.UpdateFirmware
        state.message == DeviceMessage.PairingTimedOut -> SetupLink.PairingTimedOut
        bonding || BleConnectionFailure.needsPairingRepair(state) -> SetupLink.PairingRefused
        else -> SetupLink.Unreachable
    }
    else -> SetupLink.Connecting
}
