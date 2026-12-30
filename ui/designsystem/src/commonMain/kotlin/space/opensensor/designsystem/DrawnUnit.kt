package space.opensensor.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection

/**
 * [unit] for a text on the screen, alone or beside its number. The degree sign has no direction of its own, so
 * a line read from right to left draws `°C` as `C°`. There the unit gets a direction of its own.
 *
 * Only for drawn text. A screen reader gets the plain unit, through [readsPlain] or a spoken line of its own.
 */
@Composable
fun drawnUnit(unit: String): String = drawnUnit(unit, LocalLayoutDirection.current)

/** Only a unit that starts with a sign or a digit and goes on in letters turns around. `µg/m³`, `hPa` and `%` stay as they are. */
internal fun drawnUnit(unit: String, direction: LayoutDirection): String =
    if (direction == LayoutDirection.Rtl && unit.any { it.isLetter() } && !unit.first().isLetter()) "$ISOLATE$unit$END_ISOLATE" else unit

/**
 * [text] for the screen, with a direction of its own for each number below zero. A minus sign has none, so a line
 * read from right to left draws `-5` as `5-`. A date, a name or a code such as `2026-12-05` stays as it is.
 * Give it the numbers and their words, not a name or a free text, where `Lab -12` would turn around.
 *
 * Only for drawn text, like [drawnUnit].
 */
@Composable
fun drawnNumbers(text: String): String = drawnNumbers(text, LocalLayoutDirection.current)

internal fun drawnNumbers(text: String, direction: LayoutDirection): String =
    if (direction == LayoutDirection.Rtl && '-' in text) text.replace(SIGNED) { "$ISOLATE${it.value}$END_ISOLATE" } else text

/** A number with a minus sign in front or in its exponent, as `formatFixed` and the file inspector write them, not inside a word or a date. */
private val SIGNED = Regex("""(?<![\p{L}\p{N}.:_-])(?:-\d+(?:\.\d+)?(?:e[-+]\d+)?|\d+(?:\.\d+)?e-\d+)(?![\p{L}\p{N}_-])""")

/**
 * One [value] for the screen that may be a number, a name, an address such as `12:AB:34` or a point such as
 * `lon 36.82000 lat -1.28600`. With a sign or a space in it the whole value gets a direction of its own, so its parts
 * keep their order in a line read from right to left. A text that is a code as a whole can use [codeDirection] instead.
 *
 * Only for drawn text, like [drawnUnit].
 */
@Composable
fun drawnValue(value: String): String = drawnValue(value, LocalLayoutDirection.current)

internal fun drawnValue(value: String, direction: LayoutDirection): String =
    if (direction == LayoutDirection.Rtl && value.any { it != '.' && !it.isLetterOrDigit() }) "$ISOLATE$value$END_ISOLATE" else value

/** The first [length] characters of a long [code] with "…" behind them, whole in a line read from right to left. A [drawnValue]. */
@Composable
fun drawnShortCode(code: String, length: Int): String = drawnShortCode(code, length, LocalLayoutDirection.current)

internal fun drawnShortCode(code: String, length: Int, direction: LayoutDirection): String = drawnValue("${code.take(length)}…", direction)

/**
 * [text] for the screen when its parts are joined with [PART_DOT], as a board and the start of an id. Each part gets a direction
 * of its own. Else Latin parts are one run in a line read from right to left, and the dot stands at the wrong end once it wraps.
 *
 * Only for drawn text, like [drawnUnit].
 */
@Composable
fun drawnParts(text: String): String = drawnParts(text, LocalLayoutDirection.current)

internal fun drawnParts(text: String, direction: LayoutDirection): String =
    if (direction == LayoutDirection.Rtl && PART_DOT in text) text.split(PART_DOT).joinToString(PART_DOT) { "$ISOLATE$it$END_ISOLATE" } else text

private const val PART_DOT = " · "

/** For a `Text` that shows [shown] with a [drawnUnit], [drawnNumbers], [drawnValue] or [drawnParts], reads it without the marks. */
fun Modifier.readsPlain(shown: String): Modifier = spokenAs(shown, shown.filterNot { it == ISOLATE || it == END_ISOLATE })

/** U+2068 and U+2069 give the text between them a direction of its own, from its first letter. */
internal const val ISOLATE = '\u2068'
internal const val END_ISOLATE = '\u2069'
