package space.opensensor.device

import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.text.selection.SelectionContainer
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.CircularProgressIndicator
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.OutlinePillButton
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.designsystem.SectionCard
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.WarningNote
import space.opensensor.designsystem.cardSemantics
import space.opensensor.designsystem.headingSemantics
import space.opensensor.designsystem.listSeparator
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.device_back
import space.opensensor.device.resources.giveaway_ask_body
import space.opensensor.device.resources.giveaway_ask_button
import space.opensensor.device.resources.giveaway_ask_title
import space.opensensor.device.resources.giveaway_bluetooth
import space.opensensor.device.resources.giveaway_busy
import space.opensensor.device.resources.giveaway_card
import space.opensensor.device.resources.giveaway_clears
import space.opensensor.device.resources.giveaway_connect
import space.opensensor.device.resources.giveaway_done
import space.opensensor.device.resources.giveaway_done_partly
import space.opensensor.device.resources.giveaway_failed
import space.opensensor.device.resources.giveaway_found_asked
import space.opensensor.device.resources.giveaway_found_cleared
import space.opensensor.device.resources.giveaway_found_empty
import space.opensensor.device.resources.giveaway_found_not_shown
import space.opensensor.device.resources.giveaway_found_there
import space.opensensor.device.resources.giveaway_found_unknown
import space.opensensor.device.resources.giveaway_found_working
import space.opensensor.device.resources.giveaway_gone
import space.opensensor.device.resources.giveaway_leave
import space.opensensor.device.resources.giveaway_leave_note
import space.opensensor.device.resources.giveaway_mail_button
import space.opensensor.device.resources.giveaway_mail_note
import space.opensensor.device.resources.giveaway_mail_subject
import space.opensensor.device.resources.giveaway_mail_text
import space.opensensor.device.resources.giveaway_open
import space.opensensor.device.resources.giveaway_part_name
import space.opensensor.device.resources.giveaway_part_phones
import space.opensensor.device.resources.giveaway_part_place
import space.opensensor.device.resources.giveaway_part_upload
import space.opensensor.device.resources.giveaway_part_wifi
import space.opensensor.device.resources.giveaway_phones_asked
import space.opensensor.device.resources.giveaway_start
import space.opensensor.device.resources.giveaway_stay_near
import space.opensensor.device.resources.giveaway_stays
import space.opensensor.device.resources.giveaway_stays_card
import space.opensensor.device.resources.giveaway_stays_id
import space.opensensor.device.resources.giveaway_stays_phone
import space.opensensor.device.resources.giveaway_stays_pin
import space.opensensor.device.resources.giveaway_stays_public
import space.opensensor.device.resources.giveaway_stays_settings
import space.opensensor.device.resources.giveaway_title
import space.opensensor.device.resources.giveaway_unnamed
import space.opensensor.device.resources.lan_reconnect_ble
import space.opensensor.device.resources.upload_store_new_id
import space.opensensor.strings.resources.action_cancel
import space.opensensor.strings.resources.action_reconnect
import space.opensensor.strings.resources.action_try_again
import space.opensensor.strings.resources.Res as SharedRes

/** The way to [GiveAwayPage], the last card of Device settings at every level. It only opens the page. */
@Composable
internal fun GiveAwayCard(onOpen: () -> Unit) {
    SectionCard(stringResource(Res.string.giveaway_title)) {
        BodyText(stringResource(Res.string.giveaway_card), style = MaterialTheme.typography.bodyMedium)
        Spacer(Modifier.height(12.dp))
        OutlinePillButton(stringResource(Res.string.giveaway_open), onClick = onOpen)
    }
}

/**
 * The page *Give away* ([GiveAwayController]), which covers Device settings while it is open. It lists what the sensor
 * still holds as the sensor says it, and what stays in any case. Its one button only opens the question, and the yes to
 * that clears the sensor. [name] is what the person calls the sensor. [onForget] takes the sensor off this phone, null
 * where the platform has no such way.
 */
@Composable
fun GiveAwayPage(
    state: DeviceConfigUiState,
    name: String?,
    onAction: (DeviceConfigAction) -> Unit,
    onReconnect: () -> Unit,
    onForget: (() -> Unit)?,
    modifier: Modifier = Modifier,
    snackbar: SnackbarHostState = remember { SnackbarHostState() },
) {
    val page = state.giveAway
    val close = { onAction(DeviceConfigAction.GiveAwayClose) }
    NavigationBackHandler(state = rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = true, onBackCompleted = close)
    val scroll = rememberScrollState()
    LaunchedEffect(page.begun) { if (page.begun) scroll.scrollTo(0) }
    Scaffold(
        modifier = modifier,
        containerColor = MaterialTheme.colorScheme.background,
        topBar = {
            ThingTopBar(
                onBack = close,
                backLabel = stringResource(Res.string.device_back),
                title = { Text(stringResource(Res.string.giveaway_title), style = MaterialTheme.typography.titleLarge, modifier = Modifier.headingSemantics()) },
                subtitle = name?.let { called -> { Text(called, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
            )
        },
        snackbarHost = { SnackbarHost(snackbar) },
    ) { padding ->
        Column(
            Modifier.fillMaxSize().padding(top = padding.calculateTopPadding()).verticalScroll(scroll)
                .padding(start = ScreenPadding, end = ScreenPadding, top = 8.dp, bottom = padding.calculateBottomPadding() + 24.dp),
            verticalArrangement = Arrangement.spacedBy(CardGap),
        ) {
            // Before the yes the person reads what goes and what stays on the way to the button. After it, what happens comes first.
            if (page.begun) Progress(state, onAction, onReconnect, onForget)
            SectionCard(stringResource(Res.string.giveaway_clears)) {
                Column(verticalArrangement = Arrangement.spacedBy(12.dp)) {
                    for (part in GiveAwayPart.entries) PartRow(part, page)
                }
            }
            StaysCard(page)
            if (!page.begun) Progress(state, onAction, onReconnect, onForget)
        }
    }
    if (page.asking) {
        GiveAwayQuestion(
            name ?: stringResource(Res.string.giveaway_unnamed),
            onConfirm = { onAction(DeviceConfigAction.GiveAwayConfirm) },
            onDismiss = { onAction(DeviceConfigAction.GiveAwayDismiss) },
        )
    }
}

private fun partName(part: GiveAwayPart): StringResource = when (part) {
    GiveAwayPart.UPLOAD -> Res.string.giveaway_part_upload
    GiveAwayPart.NAME -> Res.string.giveaway_part_name
    GiveAwayPart.PLACE -> Res.string.giveaway_part_place
    GiveAwayPart.WIFI -> Res.string.giveaway_part_wifi
    GiveAwayPart.PHONES -> Res.string.giveaway_part_phones
}

/** What the page says about one part. "Cleared" only for one that this page cleared and read back. */
internal fun foundWords(part: GiveAwayPart, page: GiveAwayState): StringResource = when {
    page.at == part -> Res.string.giveaway_found_working
    part in page.cleared -> Res.string.giveaway_found_cleared
    part == GiveAwayPart.PHONES && page.phonesAsked && page.of(part) != GiveAwayFound.THERE -> Res.string.giveaway_found_asked
    else -> when (page.of(part)) {
        GiveAwayFound.UNKNOWN -> Res.string.giveaway_found_unknown
        GiveAwayFound.THERE -> Res.string.giveaway_found_there
        GiveAwayFound.EMPTY -> Res.string.giveaway_found_empty
        GiveAwayFound.NOT_SHOWN -> Res.string.giveaway_found_not_shown
    }
}

@Composable
private fun PartRow(part: GiveAwayPart, page: GiveAwayState) {
    Row(Modifier.fillMaxWidth().cardSemantics(), horizontalArrangement = Arrangement.spacedBy(12.dp), verticalAlignment = Alignment.Top) {
        // The words say it all, so a screen reader needs no name for the sign.
        when {
            page.at == part -> CircularProgressIndicator(Modifier.padding(2.dp).size(18.dp), strokeWidth = 2.dp)
            part in page.cleared -> Icon(AppIcons.CheckCircle, contentDescription = null, tint = MaterialTheme.colorScheme.primary, modifier = Modifier.size(22.dp))
            page.of(part) == GiveAwayFound.EMPTY -> Icon(AppIcons.Check, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(22.dp))
            else -> Box(Modifier.padding(3.dp).size(16.dp).border(2.dp, MaterialTheme.colorScheme.onSurfaceVariant, CircleShape))
        }
        Column(Modifier.weight(1f)) {
            BodyText(stringResource(partName(part)), style = MaterialTheme.typography.bodyLarge)
            BodyText(stringResource(foundWords(part, page)), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** What this page cannot take back or take off, in plain words, with the mail that asks for the deletion of public files. */
@Composable
private fun StaysCard(page: GiveAwayState) {
    val uriHandler = LocalUriHandler.current
    SectionCard(stringResource(Res.string.giveaway_stays)) {
        Column(verticalArrangement = Arrangement.spacedBy(10.dp)) {
            BodyText(stringResource(Res.string.giveaway_stays_public), style = MaterialTheme.typography.bodyMedium)
            val thing = page.thing
            if (!thing.isNullOrEmpty()) {
                // The address stays on the page to copy, for a phone with no mail app.
                SelectionContainer { BodyText(stringResource(Res.string.giveaway_mail_note, PLACE_EMAIL), style = MaterialTheme.typography.bodyMedium) }
                val mail = deletionMail(PLACE_EMAIL, stringResource(Res.string.giveaway_mail_subject), stringResource(Res.string.giveaway_mail_text, thing))
                TextButton(onClick = { runCatching { uriHandler.openUri(mail) } }) { Text(stringResource(Res.string.giveaway_mail_button)) }
            }
            BodyText(stringResource(Res.string.giveaway_stays_card), style = MaterialTheme.typography.bodyMedium)
            BodyText(stringResource(Res.string.giveaway_stays_phone), style = MaterialTheme.typography.bodyMedium)
            BodyText(stringResource(Res.string.giveaway_stays_settings), style = MaterialTheme.typography.bodyMedium)
            if (page.fixedPin) BodyText(stringResource(Res.string.giveaway_stays_pin), style = MaterialTheme.typography.bodyMedium)
            BodyText(stringResource(Res.string.giveaway_stays_id), style = MaterialTheme.typography.bodyMedium)
            TextButton(onClick = { runCatching { uriHandler.openUri(FACTORY_RESET_GUIDE) } }) { Text(stringResource(Res.string.upload_store_new_id)) }
        }
    }
}

/** Where the page is, and the one thing to do next. */
@Composable
private fun Progress(state: DeviceConfigUiState, onAction: (DeviceConfigAction) -> Unit, onReconnect: () -> Unit, onForget: (() -> Unit)?) {
    val page = state.giveAway
    val names = @Composable { parts: List<GiveAwayPart> -> parts.map { stringResource(partName(it)) }.joinToString("${listSeparator()} ") }
    val failed = page.failed
    Column(Modifier.fillMaxWidth().semantics { liveRegion = LiveRegionMode.Polite }, verticalArrangement = Arrangement.spacedBy(12.dp)) {
        when {
            page.done -> BodyText(
                if (page.notShown.isEmpty()) stringResource(Res.string.giveaway_done) else stringResource(Res.string.giveaway_done_partly, names(page.notShown)),
                style = MaterialTheme.typography.bodyLarge,
            )
            page.phonesAsked && !page.working && page.of(GiveAwayPart.PHONES) != GiveAwayFound.THERE -> {
                WarningNote(stringResource(Res.string.giveaway_phones_asked))
                when {
                    !state.ready -> OutlinePillButton(stringResource(SharedRes.string.action_reconnect), onClick = onReconnect)
                    !state.overBle -> OutlinePillButton(stringResource(Res.string.lan_reconnect_ble), onClick = { onAction(DeviceConfigAction.ReconnectOverBluetooth) })
                    else -> OutlinePillButton(stringResource(SharedRes.string.action_try_again), onClick = { onAction(DeviceConfigAction.GiveAwayAgain) })
                }
            }
            !state.ready || !state.overBle -> {
                if (page.agreed) WarningNote(stringResource(Res.string.giveaway_gone))
                if (state.ready) {
                    BodyText(stringResource(Res.string.giveaway_bluetooth), style = MaterialTheme.typography.bodyMedium)
                    OutlinePillButton(stringResource(Res.string.lan_reconnect_ble), onClick = { onAction(DeviceConfigAction.ReconnectOverBluetooth) })
                } else {
                    BodyText(stringResource(Res.string.giveaway_connect), style = MaterialTheme.typography.bodyMedium)
                    OutlinePillButton(stringResource(SharedRes.string.action_reconnect), onClick = onReconnect)
                }
            }
            page.working -> BodyText(
                stringResource(
                    if (state.snapshot.thing.busy) {
                        Res.string.giveaway_busy
                    } else if (page.agreed || page.phonesAsked) {
                        Res.string.giveaway_stay_near
                    } else {
                        Res.string.giveaway_found_unknown
                    }
                ),
                style = MaterialTheme.typography.bodyMedium,
            )
            failed != null -> {
                WarningNote(stringResource(Res.string.giveaway_failed, stringResource(partName(failed))))
                OutlinePillButton(stringResource(SharedRes.string.action_try_again), onClick = { onAction(DeviceConfigAction.GiveAwayAgain) })
            }
            else -> PillButton(stringResource(Res.string.giveaway_start), onClick = { onAction(DeviceConfigAction.GiveAwayAsk) }, enabled = state.canDisrupt, arrow = false)
        }
        if (page.mayLeavePhone && page.at == null && onForget != null) {
            BodyText(stringResource(Res.string.giveaway_leave_note), style = MaterialTheme.typography.bodyMedium)
            PillButton(stringResource(Res.string.giveaway_leave), onClick = onForget, arrow = false)
        }
    }
}

/** The one question, with the name of the sensor in it. Cancel and a tap outside send nothing. */
@Composable
internal fun GiveAwayQuestion(name: String, onConfirm: () -> Unit, onDismiss: () -> Unit) {
    AlertDialog(
        onDismissRequest = onDismiss,
        title = { Text(stringResource(Res.string.giveaway_ask_title, name), Modifier.semantics { heading() }) },
        text = { Text(stringResource(Res.string.giveaway_ask_body), Modifier.verticalScroll(rememberScrollState())) },
        confirmButton = { TextButton(onClick = onConfirm) { Text(stringResource(Res.string.giveaway_ask_button)) } },
        dismissButton = { TextButton(onClick = onDismiss) { Text(stringResource(SharedRes.string.action_cancel)) } },
    )
}

/** A mail that the person reads and sends. It holds the Thing ID and nothing else of the sensor or the phone. */
internal fun deletionMail(address: String, subject: String, text: String): String =
    "mailto:$address?subject=${percentEncoded(subject)}&body=${percentEncoded(text.replace("\n", "\r\n"))}"

/** RFC 3986. A space is `%20`, as mail apps keep a `+` as it is. */
private fun percentEncoded(text: String): String = buildString {
    for (byte in text.encodeToByteArray()) {
        val c = (byte.toInt() and 0xFF).toChar()
        if (c in 'a'..'z' || c in 'A'..'Z' || c in '0'..'9' || c in "-._~") append(c) else append('%').append((byte.toInt() and 0xFF).toString(16).uppercase().padStart(2, '0'))
    }
}
