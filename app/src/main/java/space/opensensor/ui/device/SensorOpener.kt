package space.opensensor.ui.device

import android.content.Context
import dagger.hilt.android.qualifiers.ApplicationContext
import space.opensensor.data.DeviceConnectionManager
import space.opensensor.data.TransportPreference
import space.opensensor.data.ble.BluetoothStatus
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.storage.DatabaseGate
import space.opensensor.ui.permissions.LanPermission
import space.opensensor.ui.permissions.hasBluetoothPermissions
import javax.inject.Inject

/**
 * Connects the sensor whose page opens, from My devices and from Discover. Its page works on the archive too,
 * so without Bluetooth nothing is asked for, and only a sensor already found over Wi-Fi is connected.
 */
class SensorOpener @Inject constructor(
    @ApplicationContext private val context: Context,
    private val manager: DeviceConnectionManager,
    private val knownDevices: KnownDeviceDao,
    private val database: DatabaseGate,
) {
    /** Bluetooth is allowed and on, read at the tap. */
    val bluetoothReady: Boolean get() = hasBluetoothPermissions(context) && BluetoothStatus.isEnabled(context)

    suspend fun connect(address: String, name: String?, bluetooth: Boolean) {
        if (bluetooth) connectIfIdle(address, name) else connectLanIfAvailable(address, name)
    }

    private suspend fun connectLanIfAvailable(address: String, name: String?) {
        if (!LanPermission.isGranted(context)) return
        database.attempt {
            val known = knownDevices.get(address) ?: return@attempt
            val thing = known.thing ?: return@attempt
            if (!known.hasLanToken || thing !in manager.lanDevices.value) return@attempt
            connectIfIdle(address, name, preference = TransportPreference.LAN_ONLY)
        }
    }

    /** Opening a device observes an existing owner; it never interrupts its connection or transfer. */
    fun connectIfIdle(address: String, name: String?, demo: Boolean = false, preference: TransportPreference = TransportPreference.AUTO) {
        val controller = manager.controller(address)
        val connection = controller.connectionState.value
        if (connection.isReady || connection.isBusy || controller.reconnecting.value != null || controller.backgroundOwner.value != null) return
        controller.connect(address, name, demo = demo, preference = preference)
    }
}
