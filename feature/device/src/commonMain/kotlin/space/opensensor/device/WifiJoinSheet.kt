package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.navigationBarsPadding
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.text.KeyboardActions
import androidx.compose.foundation.text.KeyboardOptions
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ModalBottomSheet
import androidx.compose.material3.OutlinedTextField
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.input.ImeAction
import androidx.compose.ui.text.input.KeyboardCapitalization
import androidx.compose.ui.text.input.KeyboardType
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.drawnValue
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.rememberCredentialCaptureGuard
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.wifi_hide_passphrase
import space.opensensor.device.resources.wifi_join
import space.opensensor.device.resources.wifi_name_label
import space.opensensor.device.resources.wifi_name_long
import space.opensensor.device.resources.wifi_open_network
import space.opensensor.device.resources.wifi_other_network
import space.opensensor.device.resources.wifi_passphrase_label
import space.opensensor.device.resources.wifi_psk_control
import space.opensensor.device.resources.wifi_psk_if_any
import space.opensensor.device.resources.wifi_psk_long
import space.opensensor.device.resources.wifi_psk_short
import space.opensensor.device.resources.wifi_save_connect
import space.opensensor.device.resources.wifi_show_passphrase
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.conn_disconnected
import space.opensensor.strings.resources.Res as SharedRes

/**
 * Joins one network in a sheet that stands above the keyboard, so the field and its button are in
 * sight together wherever the list was. An empty [network] asks for the name too, for a network that
 * hides its name. The passphrase is in memory only and goes with the sheet.
 */
@Composable
internal fun WifiJoinSheet(network: String, open: Boolean, state: DeviceConfigUiState, onJoin: (WifiJoin) -> Unit, onClose: () -> Unit) {
    var showPsk by remember { mutableStateOf(false) }
    // Same capture rules as the PIN (#160, #164). Held beside the sheet and not in it, since the sheet
    // is a window of its own on Android and takes FLAG_SECURE from the page it opens on.
    val captured = if (open) false else rememberCredentialCaptureGuard(onScreenshot = { showPsk = false })
    ModalBottomSheet(
        onDismissRequest = onClose,
        sheetState = rememberBottomSheetState(SheetValue.Hidden, setOf(SheetValue.Hidden, SheetValue.Expanded)),
        containerColor = MaterialTheme.colorScheme.surface,
    ) {
        WifiJoinForm(
            network = network,
            open = open,
            state = state,
            revealed = showPsk && !captured,
            onReveal = { showPsk = !showPsk }.takeIf { !captured },
            onJoin = onJoin,
            onClose = onClose,
        )
    }
}

/** [onReveal] is null while the screen is captured, which keeps the passphrase hidden. */
@Composable
private fun WifiJoinForm(
    network: String,
    open: Boolean,
    state: DeviceConfigUiState,
    revealed: Boolean,
    onReveal: (() -> Unit)?,
    onJoin: (WifiJoin) -> Unit,
    onClose: () -> Unit,
) {
    val named = network.isNotEmpty()
    var typedName by rememberSaveable { mutableStateOf("") }
    var psk by remember { mutableStateOf("") }
    val name = if (named) network else typedName
    // A typed network without a passphrase is an open one. A listed one says itself whether it is.
    val joinsOpen = open || (!named && psk.isEmpty())
    val savable = state.canEdit && ssidSavable(name) && (joinsOpen || pskSavable(psk))
    val join = { if (savable) onJoin(WifiJoin(name, psk, joinsOpen)) }
    val first = remember { FocusRequester() }
    if (!named || !open) LaunchedEffect(Unit) { first.requestFocus() }

    Column(
        Modifier.fillMaxWidth().verticalScroll(rememberScrollState()).navigationBarsPadding().padding(horizontal = 24.dp).padding(bottom = 16.dp),
        verticalArrangement = Arrangement.spacedBy(8.dp),
    ) {
        BodyText(
            if (named) stringResource(Res.string.wifi_join, drawnValue(network)) else stringResource(Res.string.wifi_other_network),
            style = MaterialTheme.typography.titleLarge,
            modifier = Modifier.headingSemantics(),
            heading = true,
        )
        if (!named) {
            OutlinedTextField(
                value = typedName,
                // No name holds a control character, and the board refuses one.
                onValueChange = { typed -> typedName = typed.filterNot { it < ' ' || it == '\u007F' } },
                label = { Text(stringResource(Res.string.wifi_name_label)) },
                singleLine = true,
                keyboardOptions = KeyboardOptions(capitalization = KeyboardCapitalization.None, autoCorrectEnabled = false, imeAction = ImeAction.Next),
                isError = typedName.isNotEmpty() && !ssidSavable(typedName),
                supportingText = if (typedName.isNotEmpty() && !ssidSavable(typedName)) {
                    { Problem(stringResource(Res.string.wifi_name_long)) }
                } else {
                    null
                },
                modifier = Modifier.fillMaxWidth().focusRequester(first),
            )
        }
        if (open) {
            BodyText(stringResource(Res.string.wifi_open_network), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        } else {
            val problem = pskProblem(psk)
            OutlinedTextField(
                value = psk,
                onValueChange = { psk = it },
                label = { Text(stringResource(Res.string.wifi_passphrase_label)) },
                singleLine = true,
                visualTransformation = secretMask(revealed),
                keyboardOptions = KeyboardOptions(keyboardType = KeyboardType.Password, imeAction = ImeAction.Done),
                keyboardActions = KeyboardActions(onDone = { join() }),
                trailingIcon = {
                    IconButton(onClick = { onReveal?.invoke() }, enabled = onReveal != null) {
                        Icon(
                            if (revealed) AppIcons.VisibilityOff else AppIcons.Visibility,
                            contentDescription = stringResource(if (revealed) Res.string.wifi_hide_passphrase else Res.string.wifi_show_passphrase),
                        )
                    }
                },
                isError = problem != null,
                // Says why Save is off, and is read out when it appears or changes.
                supportingText = when {
                    problem != null -> {
                        {
                            Problem(
                                stringResource(
                                    when (problem) {
                                        PskProblem.SHORT -> Res.string.wifi_psk_short
                                        PskProblem.LONG -> Res.string.wifi_psk_long
                                        PskProblem.CONTROL -> Res.string.wifi_psk_control
                                    },
                                ),
                            )
                        }
                    }
                    !named -> {
                        { Text(stringResource(Res.string.wifi_psk_if_any)) }
                    }
                    else -> null
                },
                modifier = Modifier.fillMaxWidth().then(if (named) Modifier.focusRequester(first) else Modifier),
            )
        }
        // The page under the sheet says it too, but nobody sees that page now.
        if (!state.ready) InfoNote(stringResource(SharedRes.string.conn_disconnected))
        PillButton(stringResource(Res.string.wifi_save_connect), onClick = join, enabled = savable, modifier = Modifier.fillMaxWidth())
        TextButton(onClick = onClose, modifier = Modifier.fillMaxWidth()) { Text(stringResource(SharedRes.string.action_cancel)) }
    }
}

@Composable
private fun Problem(words: String) = Text(words, modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite })
