package space.opensensor.settings

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.ble.TransportKind
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.MinTouchTarget
import space.opensensor.designsystem.cardSemantics
import space.opensensor.designsystem.labelText
import space.opensensor.permissions.AccessKind
import space.opensensor.permissions.AccessStatus
import space.opensensor.settings.resources.Res
import space.opensensor.settings.resources.permission_allowed
import space.opensensor.settings.resources.permission_local_network
import space.opensensor.settings.resources.permission_not_allowed
import space.opensensor.settings.resources.permission_not_asked
import space.opensensor.settings.resources.permission_notifications
import space.opensensor.settings.resources.permission_restricted
import space.opensensor.settings.resources.permission_unknown
import space.opensensor.settings.resources.settings_help
import space.opensensor.settings.resources.settings_help_body
import space.opensensor.settings.resources.settings_help_no_mail
import space.opensensor.strings.resources.perm_open_settings
import space.opensensor.strings.resources.word_location
import space.opensensor.strings.resources.Res as SharedRes

/**
 * One row of the permissions this phone reports, each with its state, and the way to the phone's
 * settings. The link shows only when one of them can be changed there. A restricted one cannot, and
 * one never asked for may have no switch yet.
 */
@Composable
internal fun PermissionsRow(states: Map<AccessKind, AccessStatus>, onOpenSettings: () -> Unit) {
    // Wraps at large text, and with four permissions.
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(20.dp), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        for ((kind, status) in states) {
            val name = when (kind) {
                AccessKind.BLUETOOTH -> TransportKind.BLE.labelText()
                AccessKind.APPROX_LOCATION -> stringResource(SharedRes.string.word_location)
                AccessKind.NOTIFICATIONS -> stringResource(Res.string.permission_notifications)
                AccessKind.LOCAL_NETWORK -> stringResource(Res.string.permission_local_network)
                AccessKind.CAMERA -> continue
            }
            val state = when (status) {
                AccessStatus.GRANTED -> Res.string.permission_allowed
                AccessStatus.DENIED -> Res.string.permission_not_allowed
                AccessStatus.NOT_DETERMINED -> Res.string.permission_not_asked
                AccessStatus.RESTRICTED -> Res.string.permission_restricted
                AccessStatus.UNKNOWN -> Res.string.permission_unknown
            }
            // A name and its state read as one.
            Column(Modifier.cardSemantics()) {
                FitText(name, style = MaterialTheme.typography.bodyLarge)
                FitText(stringResource(state), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
    if (states.values.any { it == AccessStatus.GRANTED || it == AccessStatus.DENIED || it == AccessStatus.UNKNOWN }) {
        TextButton(onClick = onOpenSettings, modifier = Modifier.heightIn(min = MinTouchTarget)) {
            FitText(stringResource(SharedRes.string.perm_open_settings))
        }
    }
}

/** Help and feedback by email. The address stays on screen to copy when no email app exists. */
@Composable
internal fun HelpRow(address: String, appVersion: String) {
    val open = rememberOpenMail()
    var noMail by remember { mutableStateOf(false) }
    TextButton(
        onClick = {
            noMail = false
            open(feedbackMailto(address, appVersion, phoneDetails())) { noMail = true }
        },
        modifier = Modifier.heightIn(min = MinTouchTarget),
    ) {
        FitText(stringResource(Res.string.settings_help))
    }
    BodyText(stringResource(Res.string.settings_help_body), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
    if (noMail) {
        SelectionContainer {
            BodyText(
                stringResource(Res.string.settings_help_no_mail, address),
                style = MaterialTheme.typography.bodySmall,
                color = MaterialTheme.colorScheme.error,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        }
    }
}
