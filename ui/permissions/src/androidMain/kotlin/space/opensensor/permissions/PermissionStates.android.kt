package space.opensensor.permissions

import android.Manifest
import android.app.NotificationManager
import android.content.pm.PackageManager
import android.os.Build
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalContext

@Composable
actual fun rememberPermissionStates(): Map<AccessKind, Boolean> {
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

/** Notifications are a permission from Android 13, so Android 12 shows no line for them. */
internal fun androidPermissionStates(sdk: Int, granted: (String) -> Boolean, notificationsOn: () -> Boolean): Map<AccessKind, Boolean> = buildMap {
    put(AccessKind.BLUETOOTH, granted(Manifest.permission.BLUETOOTH_SCAN) && granted(Manifest.permission.BLUETOOTH_CONNECT))
    put(AccessKind.APPROX_LOCATION, granted(Manifest.permission.ACCESS_COARSE_LOCATION))
    if (sdk >= Build.VERSION_CODES.TIRAMISU) put(AccessKind.NOTIFICATIONS, notificationsOn())
}
