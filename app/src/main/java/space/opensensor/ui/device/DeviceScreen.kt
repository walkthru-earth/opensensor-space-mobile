package space.opensensor.ui.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.imePadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.rememberLazyListState
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.ble.BleConnectionFailure
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.pageSides
import space.opensensor.device.ConnectFirstCard
import space.opensensor.device.DeviceConfigAction
import space.opensensor.device.DeviceConfigUiState
import space.opensensor.device.FollowPointer
import space.opensensor.device.LanAccess
import space.opensensor.device.OpenAtUpload
import space.opensensor.device.SensorNameCard
import space.opensensor.device.SensorNameState
import space.opensensor.device.StickerScan
import space.opensensor.device.UploadPageScreen
import space.opensensor.device.deviceSettingsItems
import space.opensensor.device.saysMoreThanAway
import space.opensensor.strings.resources.action_back
import space.opensensor.strings.resources.device_refresh
import space.opensensor.strings.resources.device_screen_title
import space.opensensor.strings.resources.device_unnamed
import space.opensensor.strings.resources.nav_disconnect
import space.opensensor.today.DeviceInfoCard
import space.opensensor.ui.components.ConnectionBanner
import space.opensensor.ui.device.cards.AutoSyncCard
import space.opensensor.strings.resources.Res as SharedRes

/** Everything the Device screen can ask for. Device-changing ones are confirmed by the shared controller. */
sealed interface DeviceAction {
    /** Back to the Station page, which opened Device settings. */
    data object Back : DeviceAction
    data object Disconnect : DeviceAction
    data object Reconnect : DeviceAction
    data object RefreshConfig : DeviceAction

    /** Types the name of the sensor on this phone. It is kept with [SaveName] or when the page is left. */
    data class EditName(val name: String) : DeviceAction
    data object SaveName : DeviceAction
    data class SetAutoSync(val on: Boolean) : DeviceAction
    data object SetupCompanion : DeviceAction
    data object RemoveCompanion : DeviceAction

    /** Pairing, Wi-Fi, Sync over Wi-Fi, bonds and the sticker card, from the shared Device section. */
    data class Config(val action: DeviceConfigAction) : DeviceAction
}

/** What the Device screen shows besides [DeviceUiState]: the last sticker scan, the platform permission state and the name on this phone. */
data class DeviceExtras(
    val stickerScan: StickerScan? = null,
    val lanAccess: LanAccess = LanAccess(granted = true, requestable = false),
    val naming: SensorNameState = SensorNameState(),
    /** The page was opened for the Cloud upload card. */
    val atUpload: Boolean = false,
)

/**
 * Device configuration, stateless: device header, Auto-sync, the fitted sensor (where the device
 * has one), Bluetooth pairing, Wi-Fi, LAN and bonds. Every write is one validated `SET_CONFIG`.
 * Simple shows the device, Auto-sync, Wi-Fi and Sync over Wi-Fi as state in words with their
 * actions. Detailed adds the sensor, pairing and paired phones cards. Explanations sit behind each
 * card's info button at every level.
 */
@Composable
fun DeviceScreen(
    state: DeviceUiState,
    config: DeviceConfigUiState,
    extras: DeviceExtras,
    onAction: (DeviceAction) -> Unit,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    val listState = rememberLazyListState()
    if (extras.atUpload) OpenAtUpload(config, listState) { onAction(DeviceAction.Config(it)) }
    if (config.uploadPage != null) {
        return UploadPageScreen(config, { onAction(DeviceAction.Config(it)) }, onReconnect = { onAction(DeviceAction.Reconnect) }, modifier, snackbar)
    }
    FollowPointer(config, listState) { onAction(DeviceAction.Config(it)) }
    Scaffold(
        // The page ends above the keyboard, so the field in use scrolls into sight.
        modifier = modifier.imePadding(),
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ThingTopBar(
                onBack = { onAction(DeviceAction.Back) },
                backLabel = stringResource(SharedRes.string.action_back),
                title = { Text(stringResource(SharedRes.string.device_screen_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics()) },
                // The pipe is a detail. Simple never names Bluetooth or Wi-Fi.
                transport = state.transport.takeIf { state.detailLevel.detailed },
                subtitle = {
                    Text(extras.naming.saved ?: state.name ?: stringResource(SharedRes.string.device_unnamed), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                },
                actions = {
                    IconButton(onClick = { onAction(DeviceAction.RefreshConfig) }, enabled = state.ready && state.isV2) {
                        Icon(AppIcons.Refresh, contentDescription = stringResource(SharedRes.string.device_refresh))
                    }
                    // Disconnect lives only here. Reconnect stands in the first card.
                    if (!state.thing.offersReconnect) {
                        IconButton(onClick = { onAction(DeviceAction.Disconnect) }) { Icon(AppIcons.LinkOff, contentDescription = stringResource(SharedRes.string.nav_disconnect)) }
                    }
                },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(Modifier.fillMaxSize().padding(top = padding.calculateTopPadding())) {
            if (state.thing.saysMoreThanAway) {
                Box(Modifier.pageSides().padding(vertical = 4.dp)) {
                    ConnectionBanner(state.connection, technical = state.detailLevel.developer, heldInBackground = state.heldInBackground)
                }
            }
            LazyColumn(
                state = listState,
                modifier = Modifier.fillMaxSize(),
                contentPadding = PaddingValues(start = pageSides(), end = pageSides(), top = 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
                verticalArrangement = Arrangement.spacedBy(CardGap),
            ) {
                if (state.thing.offersReconnect) {
                    item(key = "not_ready") { ConnectFirstCard(onReconnect = { onAction(DeviceAction.Reconnect) }) }
                }
                // It needs no link, so it is there when the sensor is away.
                item(key = "name") {
                    SensorNameCard(extras.naming, state.name, onEdit = { onAction(DeviceAction.EditName(it)) }, onSave = { onAction(DeviceAction.SaveName) })
                }
                // Simple has the name in the top bar and how it is connected in the banner.
                if (state.detailLevel.detailed) {
                    item(key = "info") {
                        DeviceInfoCard(
                            name = state.name,
                            info = state.info,
                            connection = state.connection,
                            transport = state.transport,
                            endpoint = state.endpoint,
                            configReadAtEpochMs = state.config?.atEpochMs,
                            level = state.detailLevel,
                            pairingRepair = BleConnectionFailure.needsPairingRepair(state.connection),
                        )
                    }
                }
                item(key = "autosync") {
                    AutoSyncCard(
                        state,
                        onToggle = { onAction(DeviceAction.SetAutoSync(it)) },
                        onSetupCompanion = { onAction(DeviceAction.SetupCompanion) },
                        onRemoveCompanion = { onAction(DeviceAction.RemoveCompanion) },
                    )
                }
                // The board template's settings sections, in its order, gated by the detail level.
                deviceSettingsItems(config, extras.lanAccess, extras.stickerScan, canScan = true) { onAction(DeviceAction.Config(it)) }
            }
        }
    }
}
