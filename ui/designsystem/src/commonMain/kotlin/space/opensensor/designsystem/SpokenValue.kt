package space.opensensor.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import org.jetbrains.compose.resources.stringResource
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.value_above
import space.opensensor.designsystem.resources.value_below
import space.opensensor.units.UnitFormatter

/**
 * Turns a value of [UnitFormatter.formatAverage] into its spoken form in the current language. A value too
 * close to a bound shows "> 15", and a screen reader may skip the sign or name the symbol.
 */
@Composable
fun spokenValues(): (String) -> String {
    val above = stringResource(Res.string.value_above)
    val below = stringResource(Res.string.value_below)
    return { spokenValue(it, above, below) }
}

/**
 * For a `Text` that shows [shown], reads [spoken] in its place. It stays a text, so a row that merges it still
 * reads its other texts too.
 */
fun Modifier.spokenAs(shown: String, spoken: String): Modifier =
    if (spoken == shown) this else clearAndSetSemantics { text = AnnotatedString(spoken) }

/** [shown] with its leading sign in words from the [above] and [below] templates, or as it is without one. */
internal fun spokenValue(shown: String, above: String, below: String): String = when {
    shown.startsWith(UnitFormatter.ABOVE) -> above.replace("%1\$s", shown.removePrefix(UnitFormatter.ABOVE))
    shown.startsWith(UnitFormatter.BELOW) -> below.replace("%1\$s", shown.removePrefix(UnitFormatter.BELOW))
    else -> shown
}
