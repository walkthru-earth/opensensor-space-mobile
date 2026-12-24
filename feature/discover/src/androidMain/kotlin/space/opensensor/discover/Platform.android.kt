package space.opensensor.discover

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier

internal actual fun nowEpochMillis(): Long = System.currentTimeMillis()

@Composable
internal actual fun textFieldEscape(onEscape: () -> Unit): Modifier = Modifier
