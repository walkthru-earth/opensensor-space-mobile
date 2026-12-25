package space.opensensor.discover

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import kotlin.time.Clock

internal actual fun nowEpochMillis(): Long = Clock.System.now().toEpochMilliseconds()

/** The Escape key of a focused text field reaches the key events of the screen, as on Android. */
@Composable
internal actual fun textFieldEscape(onEscape: () -> Unit): Modifier = Modifier
