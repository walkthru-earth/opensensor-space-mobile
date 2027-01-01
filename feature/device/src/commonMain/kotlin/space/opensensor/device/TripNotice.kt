package space.opensensor.device

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.toggleable
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.AlertDialog
import androidx.compose.material3.Checkbox
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.SpanStyle
import androidx.compose.ui.text.buildAnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.PillButton
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.trips_ask_first
import space.opensensor.device.resources.trips_copies
import space.opensensor.device.resources.trips_final
import space.opensensor.device.resources.trips_keep_private
import space.opensensor.device.resources.trips_leave_on
import space.opensensor.device.resources.trips_license
import space.opensensor.device.resources.trips_names
import space.opensensor.device.resources.trips_old_software
import space.opensensor.device.resources.trips_others
import space.opensensor.device.resources.trips_publish
import space.opensensor.device.resources.trips_shows
import space.opensensor.device.resources.trips_tick
import space.opensensor.device.resources.trips_title
import space.opensensor.device.resources.trips_upload_stays_on
import space.opensensor.device.resources.trips_what
import space.opensensor.device.resources.upload_unknown_place

/**
 * The notice before a moving sensor publishes at a place of Walkthru.Earth. *Keep private* is the main button, and
 * back or a tap outside does the same. [onPublish] needs the tick, which each question [of] starts without. The tick
 * is the last line of the scrolling text, so the owner passes the words on the way to it.
 */
@Composable
internal fun TripNoticeDialog(of: DeviceConfigDialog.PublishTrips, onPublish: () -> Unit, onKeepPrivate: () -> Unit) {
    var ticked by remember(of) { mutableStateOf(false) }
    TripNotice(of, ticked, { ticked = it }, onPublish, onKeepPrivate)
}

/**
 * The drawn notice of [TripNoticeDialog], with the tick kept outside. At the gateway it adds that such files are taken
 * only after a yes, which has to come before the change to Moving, and what the first one does on older firmware. For a
 * target the app cannot place it says so first. While upload stays on ([DeviceConfigDialog.PublishTrips.uploadStaysOn])
 * the main button does not say *Keep private*, and a line says how to stop.
 */
@Composable
internal fun TripNotice(of: DeviceConfigDialog.PublishTrips, ticked: Boolean, onTick: (Boolean) -> Unit, onPublish: () -> Unit, onKeepPrivate: () -> Unit) {
    val final = stringResource(Res.string.trips_final)
    val copies = stringResource(Res.string.trips_copies, final)
    AlertDialog(
        onDismissRequest = onKeepPrivate,
        title = { Text(stringResource(Res.string.trips_title), Modifier.semantics { heading() }) },
        text = {
            Column(Modifier.verticalScroll(rememberScrollState()), verticalArrangement = Arrangement.spacedBy(12.dp)) {
                if (!UploadPreset.atWalkthru(of.target)) Text(stringResource(Res.string.upload_unknown_place))
                Text(stringResource(Res.string.trips_what))
                Text(stringResource(Res.string.trips_shows))
                Text(stringResource(Res.string.trips_names))
                Text(
                    buildAnnotatedString {
                        append(copies)
                        val start = copies.indexOf(final)
                        if (start >= 0) addStyle(SpanStyle(fontWeight = FontWeight.Bold), start, start + final.length)
                    },
                )
                Text(stringResource(Res.string.trips_license))
                Text(stringResource(Res.string.trips_others))
                if (UploadPreset.atGateway(of.target)) {
                    Text(stringResource(Res.string.trips_ask_first), fontWeight = FontWeight.Bold)
                    Text(stringResource(Res.string.trips_old_software))
                }
                if (of.uploadStaysOn) Text(stringResource(Res.string.trips_upload_stays_on), fontWeight = FontWeight.Bold)
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).toggleable(ticked, role = Role.Checkbox, onValueChange = onTick),
                    horizontalArrangement = Arrangement.spacedBy(12.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Checkbox(ticked, onCheckedChange = null)
                    Text(stringResource(Res.string.trips_tick), Modifier.weight(1f))
                }
            }
        },
        confirmButton = { PillButton(stringResource(if (of.uploadStaysOn) Res.string.trips_leave_on else Res.string.trips_keep_private), onClick = onKeepPrivate, arrow = false) },
        dismissButton = { TextButton(onClick = onPublish, enabled = ticked) { Text(stringResource(Res.string.trips_publish)) } },
    )
}
