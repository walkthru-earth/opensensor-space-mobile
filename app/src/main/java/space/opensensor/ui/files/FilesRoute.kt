package space.opensensor.ui.files

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Icon
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.remember
import androidx.compose.ui.res.stringResource
import androidx.hilt.lifecycle.viewmodel.compose.hiltViewModel
import androidx.lifecycle.compose.collectAsStateWithLifecycle
import org.jetbrains.compose.resources.stringResource
import space.opensensor.app.R
import space.opensensor.designsystem.AppIcons
import space.opensensor.files.DeviceFilesAction
import space.opensensor.files.FileMetricsScreen
import space.opensensor.files.FilesScreen
import space.opensensor.strings.resources.nav_disconnect
import space.opensensor.ui.components.CollectEvents
import space.opensensor.ui.components.ConnectionBanner
import space.opensensor.ui.components.showScreenMessage
import space.opensensor.ui.permissions.rememberNotificationPermission
import space.opensensor.strings.resources.Res as SharedRes

/**
 * The Android host of the shared Files screen (`:feature:files`). It adds what only Android has
 * here, the device session, background sync, the notification permission, the link banner and the
 * chart by file, through the shared screen's slots. Back returns to the Station page.
 */
@Composable
fun FilesRoute(
    address: String,
    onBack: () -> Unit,
    onOpenFileMetrics: (thing: String, name: String) -> Unit,
    onDisconnected: () -> Unit,
    viewModel: FilesViewModel = hiltViewModel<FilesViewModel, FilesViewModel.Factory>(key = address, creationCallback = { it.create(address) }),
) {
    val state by viewModel.uiState.collectAsStateWithLifecycle()
    val device by viewModel.deviceFiles.collectAsStateWithLifecycle()
    val snackbar = remember { SnackbarHostState() }
    val level = state.detailLevel
    val sensor by viewModel.sensor.collectAsStateWithLifecycle()

    // The sync runs under a dataSync foreground service whose notification needs POST_NOTIFICATIONS
    // on API 33+. Ask once, right before the first sync. Whatever the answer, the sync starts. A
    // denial only hides the notification.
    val notificationPermission = rememberNotificationPermission()

    CollectEvents(viewModel.events) { ev ->
        snackbar.showScreenMessage(ev)
    }

    FilesScreen(
        controller = viewModel.files,
        level = level,
        onOpenFileMetrics = onOpenFileMetrics,
        onBack = onBack,
        device = device,
        progress = viewModel.syncProgress,
        sensor = sensor,
        onDeviceAction = { action ->
            when (action) {
                DeviceFilesAction.Refresh -> viewModel.refresh()
                DeviceFilesAction.SyncAll -> viewModel.syncAll()
                is DeviceFilesAction.SyncOne -> viewModel.syncOne(action.name)
                DeviceFilesAction.CancelSync -> viewModel.cancelSync()
            }
        },
        guard = { action -> notificationPermission.ensureThen(action) },
        snackbar = snackbar,
        transport = state.transport,
        banner = if (state.thing.showsBanner) {
            { ConnectionBanner(state.connection, reconnecting = state.reconnecting, technical = level.developer, heldInBackground = state.heldInBackground) }
        } else {
            null
        },
        // From the archive alone, so it works without a session: one column per synced file.
        chart = {
            FileChartCard(
                state = state.fileChart,
                onToggle = viewModel::setFileChart,
                onMetric = viewModel::setFileChartMetric,
                onPage = viewModel::pageFileChart,
            )
        },
        idleHint = stringResource(R.string.files_connect_to_list),
        menuTail = { close ->
            DropdownMenuItem(
                text = { Text(stringResource(SharedRes.string.nav_disconnect)) },
                leadingIcon = { Icon(AppIcons.LinkOff, contentDescription = null) },
                onClick = {
                    close()
                    viewModel.disconnect()
                    onDisconnected()
                },
            )
        },
    )
}

/** The shared inspector of one archived file. Purely descriptive, nothing here changes the archive. */
@Composable
fun FileMetricsRoute(thing: String, name: String, onBack: () -> Unit, viewModel: FileMetricsViewModel = hiltViewModel()) {
    LaunchedEffect(thing, name) { viewModel.metrics.load(thing, name) }
    val state by viewModel.metrics.state.collectAsStateWithLifecycle()
    val level by viewModel.detailLevel.collectAsStateWithLifecycle()
    val rows by viewModel.metrics.rows.collectAsStateWithLifecycle()
    FileMetricsScreen(state = state, level = level, name = name, rows = rows, onRowPage = viewModel.metrics::page, onBack = onBack)
}
