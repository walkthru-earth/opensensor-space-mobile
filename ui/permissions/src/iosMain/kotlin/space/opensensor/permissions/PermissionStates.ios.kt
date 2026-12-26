package space.opensensor.permissions

import androidx.compose.runtime.Composable
import platform.CoreBluetooth.CBCentralManager
import platform.CoreLocation.CLLocationManager
import platform.UserNotifications.UNUserNotificationCenter
import platform.darwin.dispatch_async
import platform.darwin.dispatch_get_main_queue

// Each of these only reads the status. None creates a Bluetooth manager or shows a prompt.
@Composable
actual fun rememberPermissionStates(): Map<AccessKind, Boolean> = readOnResume { done ->
    val bluetooth = IosAuthorization.bluetooth(CBCentralManager.authorization.toLong())
    val location = IosAuthorization.location(CLLocationManager().authorizationStatus.toLong())
    UNUserNotificationCenter.currentNotificationCenter().getNotificationSettingsWithCompletionHandler { settings ->
        val notifications = IosAuthorization.notifications(settings?.authorizationStatus?.toLong() ?: IosAuthorization.NOT_DETERMINED)
        dispatch_async(dispatch_get_main_queue()) {
            done(
                mapOf(
                    AccessKind.BLUETOOTH to (bluetooth == AccessStatus.GRANTED),
                    AccessKind.APPROX_LOCATION to (location == AccessStatus.GRANTED),
                    AccessKind.NOTIFICATIONS to (notifications == AccessStatus.GRANTED),
                ),
            )
        }
    }
}
