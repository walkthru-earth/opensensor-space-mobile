package space.opensensor.discover

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import java.util.TimeZone

internal actual fun currentTimeZoneId(): String = TimeZone.getDefault().id

internal actual fun nowEpochMillis(): Long = System.currentTimeMillis()

@Composable
internal actual fun textFieldEscape(onEscape: () -> Unit): Modifier = Modifier
