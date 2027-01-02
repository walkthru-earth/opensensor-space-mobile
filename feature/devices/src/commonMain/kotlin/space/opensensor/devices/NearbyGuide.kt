package space.opensensor.devices

import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import kotlinx.coroutines.delay
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.MascotGuide
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.devices.resources.Res
import space.opensensor.devices.resources.perm_bt_title
import space.opensensor.devices.resources.scan_looking_title
import space.opensensor.devices.resources.scan_none_nearby_body
import space.opensensor.devices.resources.scan_none_nearby_title
import space.opensensor.devices.resources.scan_not_allowed_title
import space.opensensor.devices.resources.scan_off_title
import space.opensensor.devices.resources.scan_turn_on_bluetooth
import space.opensensor.devices.resources.scan_turn_on_by_hand
import space.opensensor.devices.resources.scan_welcome_body
import space.opensensor.devices.resources.scan_welcome_title
import space.opensensor.strings.resources.companion_ble_off
import space.opensensor.strings.resources.perm_bt_body
import space.opensensor.strings.resources.Res as SharedRes

/** Why no sensor stands under Nearby, which the peacock says with the next step. */
internal enum class NearbyGuide {
    /** A first run, before the first search. */
    WELCOME,
    NOT_ALLOWED,
    BLUETOOTH_OFF,
    LOOKING,

    /** Only after the app has looked. */
    NOTHING,
}

/**
 * The one guide of My devices, null when a sensor is near or connected, or when the scan itself
 * failed, which the card above says. [tapped] is a tap on Scan, so a first run asks for nothing
 * before it, and [looked] says that a scan has run.
 */
internal fun nearbyGuide(state: DevicesUiState, granted: Boolean, radioOn: Boolean, tapped: Boolean, looked: Boolean): NearbyGuide? {
    val list = state.list
    val firstRun = list.knownCount == 0
    return when {
        list.nearby.isNotEmpty() || list.active.any { it.phase != LinkPhase.FAILED } -> null
        !granted -> if (firstRun && !tapped) NearbyGuide.WELCOME else NearbyGuide.NOT_ALLOWED
        !radioOn -> NearbyGuide.BLUETOOTH_OFF
        firstRun -> NearbyGuide.WELCOME
        state.scanProblem == ScanProblem.FAILED -> null
        looked -> NearbyGuide.NOTHING
        else -> NearbyGuide.LOOKING
    }
}

/** How long a scan runs before the screen says that nothing is near. A sensor calls about once a second. */
private const val LOOK_MS = 5_000L

/** True once a scan has run for [lookMs] or has ended. Before that the app does not know what is near. */
@Composable
internal fun rememberLooked(scanning: Boolean, lookMs: Long = LOOK_MS): Boolean {
    var looked by remember { mutableStateOf(false) }
    LaunchedEffect(scanning) {
        if (scanning && !looked) {
            try {
                delay(lookMs)
            } finally {
                looked = true
            }
        }
    }
    return looked
}

/** [onBluetooth] asks for the permission or the radio. [turnsOn] is false where only the person can switch the radio. */
@Composable
internal fun NearbyGuideCard(guide: NearbyGuide, turnsOn: Boolean, onBluetooth: () -> Unit) {
    val title = when (guide) {
        NearbyGuide.WELCOME -> Res.string.scan_welcome_title
        NearbyGuide.NOT_ALLOWED -> Res.string.scan_not_allowed_title
        NearbyGuide.BLUETOOTH_OFF -> Res.string.scan_off_title
        NearbyGuide.LOOKING -> Res.string.scan_looking_title
        NearbyGuide.NOTHING -> Res.string.scan_none_nearby_title
    }
    val body = when (guide) {
        NearbyGuide.WELCOME -> Res.string.scan_welcome_body
        NearbyGuide.NOT_ALLOWED -> SharedRes.string.perm_bt_body
        NearbyGuide.BLUETOOTH_OFF -> if (turnsOn) SharedRes.string.companion_ble_off else Res.string.scan_turn_on_by_hand
        NearbyGuide.LOOKING, NearbyGuide.NOTHING -> Res.string.scan_none_nearby_body
    }
    val button = when {
        guide == NearbyGuide.NOT_ALLOWED -> Res.string.perm_bt_title
        guide == NearbyGuide.BLUETOOTH_OFF && turnsOn -> Res.string.scan_turn_on_bluetooth
        else -> null
    }
    MascotGuide(
        stringResource(title),
        stringResource(body),
        // Changes by itself while the person waits, so a screen reader hears it.
        modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
        expression = if (guide == NearbyGuide.WELCOME) PeacockExpression.WELCOME else PeacockExpression.CONFUSED,
        action = button?.let { words -> { OutlinePillButton(stringResource(words), onClick = onBluetooth) } },
    )
}
