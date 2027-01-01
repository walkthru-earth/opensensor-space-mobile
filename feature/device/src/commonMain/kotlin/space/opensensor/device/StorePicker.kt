package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.DropdownMenu
import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.WarningNote
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.upload_store
import space.opensensor.device.resources.upload_store_leaves
import space.opensensor.device.resources.upload_store_new_id
import space.opensensor.device.resources.upload_store_other
import space.opensensor.device.resources.upload_store_public
import space.opensensor.device.resources.upload_store_public_hint
import space.opensensor.device.resources.upload_store_stored_other
import space.opensensor.device.resources.upload_store_tests
import space.opensensor.device.resources.upload_store_tests_hint
import space.opensensor.device.resources.upload_store_tests_note
import space.opensensor.device.resources.upload_store_used

internal fun storeName(place: HostedPlace): StringResource = when (place) {
    HostedPlace.PRODUCTION -> Res.string.upload_store_public
    HostedPlace.DEVELOPMENT -> Res.string.upload_store_tests
}

private fun storeHint(place: HostedPlace): StringResource = when (place) {
    HostedPlace.PRODUCTION -> Res.string.upload_store_public_hint
    HostedPlace.DEVELOPMENT -> Res.string.upload_store_tests_hint
}

/**
 * The choice between the two stores of Walkthru.Earth, at the Developer level only, as everybody else belongs in the public
 * network. Each level sees the note when the store for tests is the one. A sensor that sent a file to a store shows why the
 * other one cannot be chosen, and nothing ever switches by itself.
 */
@Composable
internal fun StorePicker(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, modifier: Modifier = Modifier) {
    Column(modifier.fillMaxWidth(), verticalArrangement = Arrangement.spacedBy(8.dp)) {
        if (state.level.developer) {
            var open by remember { mutableStateOf(false) }
            Column {
                FitText(stringResource(Res.string.upload_store), style = MaterialTheme.typography.labelSmall)
                OutlinedButton(onClick = { open = true }, enabled = state.canChooseStore, shape = FloatingControl.SmallShape, modifier = Modifier.testTag("upload-store")) {
                    FitText(stringResource(storeName(state.store)))
                }
                DropdownMenu(expanded = open, onDismissRequest = { open = false }) {
                    HostedPlace.entries.forEach { place ->
                        DropdownMenuItem(
                            text = {
                                Column {
                                    FitText(stringResource(storeName(place)))
                                    BodyText(stringResource(storeHint(place), place.product), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                                }
                            },
                            onClick = {
                                open = false
                                onAction(DeviceConfigAction.StoreChosen(place))
                            },
                        )
                    }
                }
            }
            state.leavesStore?.let { WarningNote(stringResource(Res.string.upload_store_leaves, stringResource(storeName(it)))) }
            // Said once, as the other notes have it too.
            if (!state.formAtOtherStore && (state.upload.form != null || state.storedAtOtherStore == null)) StoreLockNote(state)
        }
        if (state.store == HostedPlace.DEVELOPMENT) WarningNote(stringResource(Res.string.upload_store_tests_note))
    }
}

/** At each level, as values typed by hand can lead to the other store too. The form has no Save then. */
@Composable
internal fun OtherStoreNote(state: DeviceConfigUiState) {
    if (!state.formAtOtherStore) return
    WarningNote(stringResource(Res.string.upload_store_other))
    StoreLockNote(state)
}

/** On the card at each level. Another phone can set up the store that this sensor does not belong to, and this one starts nothing there. */
@Composable
internal fun StoredAtOtherStoreNote(state: DeviceConfigUiState) {
    val at = state.storedAtOtherStore ?: return
    WarningNote(stringResource(Res.string.upload_store_stored_other, stringResource(storeName(at))))
    // An open form has it below.
    if (state.upload.form == null) StoreLockNote(state)
}

/** Why this sensor stays at the store that took its files, and what the way to the other one is. */
@Composable
private fun StoreLockNote(state: DeviceConfigUiState) {
    val used = state.stores.used ?: return
    val uriHandler = LocalUriHandler.current
    InfoNote(stringResource(Res.string.upload_store_used, stringResource(storeName(used))))
    TextButton(onClick = { runCatching { uriHandler.openUri(FACTORY_RESET_GUIDE) } }) { FitText(stringResource(Res.string.upload_store_new_id)) }
}
