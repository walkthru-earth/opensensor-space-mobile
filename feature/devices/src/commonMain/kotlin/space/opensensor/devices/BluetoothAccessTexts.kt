package space.opensensor.devices

import androidx.compose.runtime.Composable
import org.jetbrains.compose.resources.stringResource
import space.opensensor.devices.resources.Res
import space.opensensor.devices.resources.perm_bt_settings_body
import space.opensensor.devices.resources.perm_bt_settings_title
import space.opensensor.devices.resources.perm_bt_title
import space.opensensor.permissions.AccessDialogTexts
import space.opensensor.strings.resources.perm_bt_body
import space.opensensor.strings.resources.Res as SharedRes

/**
 * The Bluetooth rationale and settings dialogs in this module's words, for a platform route that
 * renders [space.opensensor.permissions.AccessDialogs] beside [MyDevicesScreen]. iOS asks for
 * Bluetooth, Android for Nearby devices, so the titles and the settings hint in `:app` name that.
 */
@Composable
fun bluetoothAccessTexts(): AccessDialogTexts = AccessDialogTexts(
    rationaleTitle = stringResource(Res.string.perm_bt_title),
    rationaleBody = stringResource(SharedRes.string.perm_bt_body),
    settingsTitle = stringResource(Res.string.perm_bt_settings_title),
    settingsBody = stringResource(Res.string.perm_bt_settings_body),
)
