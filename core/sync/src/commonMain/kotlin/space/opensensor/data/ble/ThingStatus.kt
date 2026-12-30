package space.opensensor.data.ble

/**
 * The one link, owner and busy status that Today, Device, Files and Things read on both
 * platforms. [busy] means a sync runs or background work holds the device. A busy device takes no
 * command that needs the link, so Flush, device settings and a second Sync all wait. [listing] means
 * this phone reads the sensor's file list, which takes no other command either and passes by itself. Only Today sets it.
 */
data class ThingStatus(
    val connection: ConnectionState,
    val reconnecting: Boolean = false,
    val syncRunning: Boolean = false,
    val heldInBackground: Boolean = false,
    val listing: Boolean = false,
) {
    val busy: Boolean get() = syncRunning || heldInBackground

    /** Ready, not busy and not reading the file list. Gates every command that needs the link. */
    val canCommand: Boolean get() = connection.isReady && !busy && !listing

    /** The banner shows while the link is not ready, or while background work holds the device. */
    val showsBanner: Boolean get() = heldInBackground || !connection.isReady

    /** Reconnect is offered only for a closed or failed link that nothing is already bringing back. */
    val offersReconnect: Boolean get() =
        !heldInBackground && !reconnecting && (connection is ConnectionState.Failed || connection is ConnectionState.Disconnected)
}
