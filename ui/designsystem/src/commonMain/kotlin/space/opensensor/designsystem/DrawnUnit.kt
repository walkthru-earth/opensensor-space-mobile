package space.opensensor.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/**
 * [unit] for a text on the screen, alone or beside its number. The degree sign has no direction of its own, so
 * a line read from right to left draws `°C` as `C°`. There the unit gets a direction of its own.
 *
 * Only for drawn text. A screen reader gets the plain unit, through [readsPlainUnit] or a spoken line of its own.
 */
@Composable
fun drawnUnit(unit: String): String = drawnUnit(unit, LocalLayoutDirection.current)

/** Only a unit that starts with a sign or a digit and goes on in letters turns around. `µg/m³`, `hPa` and `%` stay as they are. */
internal fun drawnUnit(unit: String, direction: LayoutDirection): String =
    if (direction == LayoutDirection.Rtl && unit.any { it.isLetter() } && !unit.first().isLetter()) "$ISOLATE$unit$END_ISOLATE" else unit

/** For a `Text` that shows [shown] with a [drawnUnit], reads it without the marks. */
fun Modifier.readsPlainUnit(shown: String): Modifier = spokenAs(shown, shown.filterNot { it == ISOLATE || it == END_ISOLATE })

/** U+2068 and U+2069 give the text between them a direction of its own, from its first letter. */
internal const val ISOLATE = '\u2068'
internal const val END_ISOLATE = '\u2069'
