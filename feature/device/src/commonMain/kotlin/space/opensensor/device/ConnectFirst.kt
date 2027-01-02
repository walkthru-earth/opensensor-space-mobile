package space.opensensor.device

import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.ThingStatus
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.PillButton
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.device_connect_first
import space.opensensor.strings.resources.action_reconnect
import space.opensensor.strings.resources.Res as SharedRes

/** The strip with the state of the link has something to say that [ConnectFirstCard] does not: it connects, it failed, or other work holds it. */
val ThingStatus.saysMoreThanAway: Boolean get() = showsBanner && !(offersReconnect && connection is ConnectionState.Disconnected)

/**
 * What Device settings needs while the sensor is away, with the one button that brings it back. It says where the cards are
 * that only a link can fill.
 */
@Composable
fun ConnectFirstCard(onReconnect: () -> Unit, modifier: Modifier = Modifier) {
    BrandCard(modifier = modifier, tone = CardTone.SOFT) {
        BodyText(stringResource(Res.string.device_connect_first), style = MaterialTheme.typography.titleMedium)
        Spacer(Modifier.height(12.dp))
        PillButton(stringResource(SharedRes.string.action_reconnect), onClick = onReconnect)
    }
}
