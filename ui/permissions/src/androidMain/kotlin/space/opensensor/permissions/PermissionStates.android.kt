package space.opensensor.permissions

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun rememberPermissionStates(): Map<AccessKind, AccessStatus> {
    val context = LocalContext.current
    return readOnResume { done ->
        done(
            androidPermissionStates(
                sdk = Build.VERSION.SDK_INT,
                granted = { context.checkSelfPermission(it) == PackageManager.PERMISSION_GRANTED },
                notificationsOn = { context.getSystemService(NotificationManager::class.java).areNotificationsEnabled() },
            ),
        )
    }
}

private const val LOCAL_NETWORK_API = 37

/**
 * Notifications are a permission from Android 13 and local network from Android 17 (API 37), so
 * earlier versions show no line for them. Local network shares a group with Bluetooth and can still
 * be missing while Bluetooth is held.
 */
internal fun androidPermissionStates(sdk: Int, granted: (String) -> Boolean, notificationsOn: () -> Boolean): Map<AccessKind, AccessStatus> = buildMap {
    fun status(allowed: Boolean) = if (allowed) AccessStatus.GRANTED else AccessStatus.DENIED
    put(AccessKind.BLUETOOTH, status(granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT)))
    put(AccessKind.APPROX_LOCATION, status(granted(Manifest.permission.ACCESS_COARSE_LOCATION)))
    if (sdk >= Build.VERSION_CODES.TIRAMISU) put(AccessKind.NOTIFICATIONS, status(notificationsOn()))
    if (sdk >= LOCAL_NETWORK_API) put(AccessKind.LOCAL_NETWORK, status(granted(Manifest.permission.ACCESS_LOCAL_NETWORK)))
}
