package space.opensensor.designsystem

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.sync.GpsSight
import space.opensensor.data.sync.GpsState
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.strings.resources.gps_found
import space.opensensor.strings.resources.gps_last
import space.opensensor.strings.resources.gps_none
import space.opensensor.strings.resources.gps_none_hint
import space.opensensor.strings.resources.gps_none_last
import space.opensensor.strings.resources.gps_searching
import space.opensensor.strings.resources.gps_searching_last
import space.opensensor.strings.resources.Res as SharedRes

/**
 * Whether the GPS of a sensor has a position, and when the phone last saw one, never where. With [hint] a receiver
 * that found none for a long time also gets what the owner can do. Draw it only for a board with a receiver.
 */
@Composable
fun GpsLine(gps: GpsSight, modifier: Modifier = Modifier, hint: Boolean = true) {
    val now = rememberNowMillis(AGE_STEP_MS)
    val ago = rememberAgoFormatter(seconds = false)
    val last = gps.foundEpochMs?.let { ago(now - it) }
    val text = when (gps.state) {
        GpsState.FOUND -> stringResource(if (gps.hasPosition(now)) SharedRes.string.gps_found else SharedRes.string.gps_last, last.orEmpty())
        GpsState.SEARCHING -> if (last == null) stringResource(SharedRes.string.gps_searching) else stringResource(SharedRes.string.gps_searching_last, last)
        GpsState.NONE -> if (last == null) stringResource(SharedRes.string.gps_none) else stringResource(SharedRes.string.gps_none_last, last)
    }
    Column(modifier.semantics(mergeDescendants = true) {}, verticalArrangement = Arrangement.spacedBy(2.dp)) {
        BodyText(text, style = MaterialTheme.typography.bodyMedium)
        if (hint && gps.state == GpsState.NONE) {
            BodyText(stringResource(SharedRes.string.gps_none_hint), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
}

/** The finest step of the age is a minute, so a few seconds are close enough. */
private const val AGE_STEP_MS = 10_000L
