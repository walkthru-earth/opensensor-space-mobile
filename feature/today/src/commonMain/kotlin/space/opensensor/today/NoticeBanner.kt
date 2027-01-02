package space.opensensor.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Surface
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.StatusNotice
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.PillButton
import space.opensensor.designsystem.WarningNote
import space.opensensor.strings.resources.finish_setup
import space.opensensor.strings.resources.upload_title
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.notice_battery_low
import space.opensensor.today.resources.notice_flash_fallback
import space.opensensor.today.resources.notice_hold_full
import space.opensensor.today.resources.notice_setup_needed
import space.opensensor.today.resources.notice_storage_stopped
import space.opensensor.today.resources.notice_time_needed
import space.opensensor.today.resources.notice_upload_stopped
import space.opensensor.strings.resources.Res as SharedRes

/** The line of each STATUS `nt` notice, the board screen's words. Setup has a button here, so its line only says what is wrong. */
internal fun noticeText(notice: StatusNotice): StringResource = when (notice) {
    StatusNotice.BATTERY_LOW -> Res.string.notice_battery_low
    StatusNotice.SETUP_NEEDED -> Res.string.notice_setup_needed
    StatusNotice.STORAGE_STOPPED -> Res.string.notice_storage_stopped
    StatusNotice.HOLD_FULL -> Res.string.notice_hold_full
    StatusNotice.TIME_NEEDED -> Res.string.notice_time_needed
    StatusNotice.FLASH_FALLBACK -> Res.string.notice_flash_fallback
    StatusNotice.UPLOAD_STOPPED -> Res.string.notice_upload_stopped
}

/**
 * The one notice the sensor raises, at every level. A fault shows as a warning strip. The flash
 * fallback and a stopped upload are not faults, rows are still saved, so they show as a quiet note.
 * A stopped upload also links to the Cloud upload card in the device settings, through [onOpenUpload],
 * and a sensor that waits for its setup has the button that goes on with it, [onFinishSetup].
 */
@Composable
internal fun NoticeBanner(notice: StatusNotice, modifier: Modifier = Modifier, onOpenUpload: (() -> Unit)? = null, onFinishSetup: (() -> Unit)? = null) {
    val text = stringResource(noticeText(notice))
    val announced = modifier.semantics { liveRegion = LiveRegionMode.Polite }
    if (notice == StatusNotice.SETUP_NEEDED && onFinishSetup != null) {
        Column(modifier, verticalArrangement = Arrangement.spacedBy(4.dp), horizontalAlignment = Alignment.End) {
            WarningNote(text, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
            PillButton(stringResource(SharedRes.string.finish_setup), onClick = onFinishSetup)
        }
        return
    }
    if (notice.isFault) {
        WarningNote(text, announced)
        return
    }
    Surface(color = MaterialTheme.colorScheme.surfaceContainerHigh, shape = MaterialTheme.shapes.medium, modifier = announced.fillMaxWidth()) {
        Row(Modifier.padding(12.dp), verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(10.dp)) {
            Icon(AppIcons.Outlined.Info, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.size(20.dp))
            BodyText(text, color = MaterialTheme.colorScheme.onSurface, style = MaterialTheme.typography.bodySmall, modifier = Modifier.weight(1f))
            if (notice == StatusNotice.UPLOAD_STOPPED && onOpenUpload != null) {
                TextButton(onClick = onOpenUpload) { Text(stringResource(SharedRes.string.upload_title)) }
            }
        }
    }
}
