package space.opensensor.ui.scan

import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import space.opensensor.app.R
import space.opensensor.designsystem.AppIcons
import space.opensensor.devices.DevicesAction
import space.opensensor.devices.DevicesPlatform
import space.opensensor.devices.MyDevicesScreen
import space.opensensor.devices.SetupRequest
import space.opensensor.ui.components.LocalUnits
import space.opensensor.ui.permissions.AccessDialogs
import space.opensensor.ui.permissions.rememberBluetoothAccess
import space.opensensor.ui.permissions.rememberLocalNetworkAccess
import space.opensensor.ui.permissions.rememberNotificationPermission

/** Android collects in a background worker. */
private val AndroidDevices = DevicesPlatform(collectInBackground = true)

/**
 * The Android route for the shared My devices screen. It binds Bluetooth and Local Network
 * permissions, notification permission for the Collect all worker and debug demo sensor entries. The
 * list and scan lifecycle are shared in `:feature:devices`. [onOpen] opens the sensor's page and says
 * whether it did, so a second tap during the change of pages connects no second sensor.
 */
@Composable
fun ScanScreen(
    onOpen: (address: String) -> Boolean,
    onAdd: (address: String, name: String?) -> Unit,
    onSetup: (SetupRequest) -> Unit,
    onSetupMany: () -> Unit,
    viewModel: ScanViewModel = hiltViewModel(),
) {
    val state by viewModel.state.collectAsStateWithLifecycle()
    val level by viewModel.detailLevel.collectAsStateWithLifecycle()
    val bluetooth = rememberBluetoothAccess()
    AccessDialogs(bluetooth)
    val localNetwork = rememberLocalNetworkAccess()
    AccessDialogs(localNetwork)
    // The Collect all worker shows a dataSync notification (API 33+). A denial only hides it.
    val notificationPermission = rememberNotificationPermission()

    MyDevicesScreen(
        state = state,
        level = level,
        bluetooth = bluetooth,
        platform = AndroidDevices,
        units = LocalUnits.current,
        setupOpens = viewModel.setupOpens,
        onScanTap = {
            viewModel.onAction(DevicesAction.StartScan)
            localNetwork.run(
                onDeclined = viewModel::onLocalNetworkDeclined,
                action = viewModel::startLanDiscoveryIfAllowed,
            )
        },
        onAction = { action ->
            when (action) {
                // Detail owns the link and still opens on the archive without Bluetooth.
                is DevicesAction.Open -> if (onOpen(action.id)) viewModel.onAction(action)
                is DevicesAction.Add -> onAdd(action.id, action.name)
                // The controller marks the sensor opened first, then the wizard opens (#272).
                is DevicesAction.FinishSetup -> {
                    viewModel.onAction(action)
                    onSetup(action.request)
                }
                DevicesAction.SetupMany -> onSetupMany()
                DevicesAction.CollectAll -> notificationPermission.ensureThen { viewModel.onAction(action) }
                // No else, so a new action fails to compile until the route handles it.
                DevicesAction.StartScan, DevicesAction.StopScan -> viewModel.onAction(action)
            }
        },
        topActions = {
            if (viewModel.demoEntries.isNotEmpty()) {
                var open by remember { mutableStateOf(false) }
                IconButton(onClick = { open = true }) { Icon(AppIcons.MoreVert, contentDescription = stringResource(R.string.scan_more)) }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    viewModel.demoEntries.forEach { entry ->
                        DropdownMenuItem(
                            text = { Text(entry.label()) },
                            leadingIcon = { Icon(AppIcons.BugReport, contentDescription = null) },
                            onClick = {
                                open = false
                                if (onOpen(entry.address)) viewModel.connectDemo(entry)
                            },
                        )
                    }
                }
            }
        },
    )
}
