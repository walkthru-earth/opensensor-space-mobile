package space.opensensor.ui.setup

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import space.opensensor.device.DeviceConfigAction
import space.opensensor.device.onAction
import space.opensensor.setup.SetupScreen
import space.opensensor.ui.device.DeviceViewModel
import space.opensensor.ui.permissions.AccessDialogs
import space.opensensor.ui.permissions.rememberBluetoothAccess
import java.util.UUID

/** Names this run of the app. A saved state that holds another one comes from a process that Android ended. */
private val ThisProcess: String = UUID.randomUUID().toString()

/** How a wizard starts. [resume] goes on with a sensor that was paired before. */
internal data class SetupStart(val resume: String?, val pick: String?, val pickName: String?, val offer: Boolean) {
    /**
     * This start when the page comes back after Android ended the process, or null when it must not. [paired] is
     * the sensor the wizard had paired by then, and the wizard goes on with that one and not from Find again. A
     * page that opened by itself and was never used stays closed, as My devices offers the sensor again if it
     * still asks for setup.
     */
    fun restored(paired: String?): SetupStart? = when {
        paired != null -> SetupStart(resume = paired, pick = null, pickName = null, offer = false)
        offer -> null
        else -> this
    }
}

/**
 * The wizard's entry. Android may end the process while the app is in the background and bring its pages back
 * later, with no ViewModel left. [SetupStart.restored] says what the wizard does then.
 */
@Composable
fun SetupRoute(
    resume: String?,
    pick: String?,
    pickName: String?,
    offer: Boolean,
    onClose: () -> Unit,
    onOpenSensor: (String) -> Unit,
) {
    val asked = SetupStart(resume, pick, pickName, offer)
    var paired by rememberSaveable { mutableStateOf<String?>(null) }
    val process by rememberSaveable { mutableStateOf(ThisProcess) }
    val start = remember { if (process == ThisProcess) asked else asked.restored(paired) }
    if (start == null) LaunchedEffect(Unit) { onClose() } else SetupRoute(start, onPaired = { paired = it }, onClose, onOpenSensor)
}

/**
 * Android entry for the shared wizard. Bluetooth is asked for from Look for sensors and local network
 * from Turn on Wi-Fi sync, never up front. Once a sensor is picked, Location and Wi-Fi run on the
 * same [DeviceViewModel] controller the Device page uses for that address.
 */
@Composable
private fun SetupRoute(
    start: SetupStart,
    onPaired: (String) -> Unit,
    onClose: () -> Unit,
    onOpenSensor: (String) -> Unit,
    viewModel: SetupViewModel = hiltViewModel<SetupViewModel, SetupViewModel.Factory>(
        creationCallback = { it.create(start.resume, start.pick, start.pickName, start.offer) },
    ),
) {
    val controller = viewModel.controller
    val state by controller.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val bluetooth = rememberBluetoothAccess()
    AccessDialogs(bluetooth)

    val address = state.selected?.id.takeIf { state.paired }
    val latestOnPaired by rememberUpdatedState(onPaired)
    LaunchedEffect(address) { address?.let { latestOnPaired(it) } }
    val config = address?.let { a ->
        hiltViewModel<DeviceViewModel, DeviceViewModel.Factory>(key = a, creationCallback = { it.create(a) }).controller
    }

    SetupScreen(
        controller = controller,
        config = config,
        bluetooth = bluetooth,
        snackbar = snackbar,
        onConfigAction = { a ->
            val c = config ?: return@SetupScreen
            when (a) {
                DeviceConfigAction.ReconnectOverBluetooth -> bluetooth.run { c.reconnectOverBluetooth() }
                else -> c.onAction(a)
            }
        },
        onClose = onClose,
        onOpenSensor = onOpenSensor,
    )
}
