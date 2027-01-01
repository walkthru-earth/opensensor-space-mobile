package space.opensensor

import space.opensensor.permissions.AccessStatus

/** Where opening one sensor over Bluetooth stands. Reconnect over Bluetooth reads it to say why nothing opened. */
internal enum class BluetoothOpen {
    READY,
    OPENING,
    ACCESS_DENIED,
    RADIO_OFF,

    /** The sensor no longer knows this phone. Pairing again is the only way on. */
    PAIRING_LOST,

    /** Another board answered, or its software is too old for the app. */
    REFUSED,

    /** Out of reach, or the pairing did not finish. */
    FAILED,

    /** Nothing is open and nothing failed, as while iOS still asks for Bluetooth access. */
    NONE,
}

internal fun CompanionState.bluetoothOpen(id: String): BluetoothOpen {
    fun String?.isIt() = equals(id, ignoreCase = true)
    return when {
        selectedId.isIt() -> if (connected) BluetoothOpen.READY else BluetoothOpen.OPENING
        reconnectingId.isIt() -> BluetoothOpen.OPENING
        bluetoothAccess == AccessStatus.DENIED || bluetoothAccess == AccessStatus.RESTRICTED -> BluetoothOpen.ACCESS_DENIED
        bluetoothPoweredOff -> BluetoothOpen.RADIO_OFF
        failedId.isIt() -> BluetoothOpen.PAIRING_LOST
        refusedId.isIt() || outdatedId.isIt() -> BluetoothOpen.REFUSED
        closedId.isIt() -> BluetoothOpen.FAILED
        else -> BluetoothOpen.NONE
    }
}
