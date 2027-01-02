package space.opensensor.device

import androidx.compose.material3.DropdownMenuItem
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalUriHandler
import org.jetbrains.compose.resources.stringResource
import space.opensensor.strings.resources.Res
import space.opensensor.strings.resources.firmware_guide

/**
 * The newest firmware release, whose text says how to update a board that already runs OpenSensor. Not the
 * first flash page, which erases the board.
 */
internal const val FIRMWARE_UPDATE_GUIDE = "https://github.com/walkthru-earth/opensensor-space-firmware/releases/latest"

/** Under each message that asks for newer firmware. The link opens in the browser and sends nothing by itself. */
@Composable
fun FirmwareGuideLink() {
    val uriHandler = LocalUriHandler.current
    TextButton(onClick = { runCatching { uriHandler.openUri(FIRMWARE_UPDATE_GUIDE) } }) { Text(stringResource(Res.string.firmware_guide)) }
}

/** The same link in a menu, under a choice that needs newer firmware. [onLeave] closes the menu. */
@Composable
internal fun FirmwareGuideItem(onLeave: () -> Unit) {
    val uriHandler = LocalUriHandler.current
    DropdownMenuItem(
        text = { Text(stringResource(Res.string.firmware_guide)) },
        onClick = {
            onLeave()
            runCatching { uriHandler.openUri(FIRMWARE_UPDATE_GUIDE) }
        },
    )
}
