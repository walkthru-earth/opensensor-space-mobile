package space.opensensor.permissions

import androidx.compose.runtime.Composable
import platform.CoreBluetooth.CBCentralManager
import platform.CoreLocation.CLLocationManager
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

// Each of these only reads the status. None creates a Bluetooth manager or shows a prompt.
@Composable
actual fun rememberPermissionStates(): Map<AccessKind, AccessStatus> = readOnResume { done ->
    val bluetooth = CBCentralManager.authorization.toLong()
    val location = CLLocationManager().authorizationStatus.toLong()
    UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
        val notifications = settings?.authorizationStatus?.toLong() ?: IosAuthorization.NOT_DETERMINED
        dispatch_async(dispatch_get_main_queue()) { done(iosPermissionStates(bluetooth, location, notifications)) }
    }
}

/** The raw system values as the states of the row. Local Network has no status API, so no line. */
internal fun iosPermissionStates(bluetooth: Long, location: Long, notifications: Long): Map<AccessKind, AccessStatus> = mapOf(
    AccessKind.BLUETOOTH to IosAuthorization.bluetooth(bluetooth),
    AccessKind.APPROX_LOCATION to IosAuthorization.location(location),
    AccessKind.NOTIFICATIONS to IosAuthorization.notifications(notifications),
)
