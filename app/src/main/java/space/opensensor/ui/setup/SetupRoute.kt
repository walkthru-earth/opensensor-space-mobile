package space.opensensor.ui.setup

import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import space.opensensor.device.DeviceConfigAction
import space.opensensor.device.onAction
import space.opensensor.setup.SetupScreen
import space.opensensor.setup.SetupUiState
import space.opensensor.ui.device.DeviceViewModel
import space.opensensor.ui.device.SensorNow
import space.opensensor.ui.permissions.AccessDialogs
import space.opensensor.ui.permissions.rememberBluetoothAccess
import java.util.UUID

/** Names this run of the app. A saved state that holds another one comes from a process that Android ended. */
private val ThisProcess: String = UUID.randomUUID().toString()

/**
 * How a wizard starts. [resume] is a sensor that was paired before. With [goesOn] that wizard had shown a step,
 * and this one goes on with the steps left even when the sensor has what it needs by now. [typed] is the name the person
 * had typed on the last page, which was not saved yet.
 */
internal data class SetupStart(val resume: String?, val pick: String?, val pickName: String?, val goesOn: Boolean = false, val typed: String? = null) {
    /**
     * This start when the page comes back after Android ended the process. [paired] is the sensor the wizard had
     * paired by then, and the wizard takes that one up and does not pair again. [walking] says that it had shown a
     * step of its setup. Without one, a sensor that is set up opens its own page as ever.
     */
    fun restored(paired: String?, walking: Boolean, typed: String? = null): SetupStart =
        if (paired == null) this else SetupStart(resume = paired, pick = null, pickName = null, goesOn = walking, typed = typed)
}

/** One run of the wizard, which begins with [start]. [note] keeps how far it came. */
internal class SetupRun(val start: SetupStart, val note: (SetupUiState) -> Unit)

/** The run [asked] for, or the one that takes over when another [process] had saved this page ([SetupStart.restored]). */
@Composable
internal fun rememberSetupRun(asked: SetupStart, process: String = ThisProcess): SetupRun {
    var paired by rememberSaveable { mutableStateOf<String?>(null) }
    var walking by rememberSaveable { mutableStateOf(false) }
    var typed by rememberSaveable { mutableStateOf<String?>(null) }
    val savedBy by rememberSaveable { mutableStateOf(process) }
    return remember {
        SetupRun(if (savedBy == process) asked else asked.restored(paired, walking, typed)) { s ->
            if (s.paired) s.selected?.let { paired = it.id }
            // The wizard keeps a plan only once it shows a page of it.
            if (s.plan != null) walking = true
            if (s.named) typed = s.nickname
        }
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
    onClose: () -> Unit,
    onOpenSensor: (String) -> Unit,
) {
    val run = rememberSetupRun(SetupStart(resume, pick, pickName))
    SetupRoute(run.start, run.note, onClose, onOpenSensor)
}

/**
 * Android entry for the shared wizard. Bluetooth is asked for only from Try again and local network
 * from Turn on Wi-Fi sync, never up front. Once a sensor is picked, Location and Wi-Fi run on the
 * same [DeviceViewModel] controller the Device page uses for that address.
 */
@Composable
private fun SetupRoute(
    start: SetupStart,
    note: (SetupUiState) -> Unit,
    onClose: () -> Unit,
    onOpenSensor: (String) -> Unit,
    viewModel: SetupViewModel = hiltViewModel<SetupViewModel, SetupViewModel.Factory>(
        creationCallback = { it.create(start.resume, start.pick, start.pickName, start.goesOn, start.typed) },
    ),
) {
    val controller = viewModel.controller
    val state by controller.state.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val bluetooth = rememberBluetoothAccess()
    AccessDialogs(bluetooth)

    val address = state.selected?.id.takeIf { state.paired }
    LaunchedEffect(address, state.plan != null, state.nickname) { note(state) }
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
        now = { SensorNow(it) },
    )
}
