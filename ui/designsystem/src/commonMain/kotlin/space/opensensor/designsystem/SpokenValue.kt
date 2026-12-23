package space.opensensor.designsystem

import androidx.compose.runtime.Composable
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

/** [shown] with its leading sign in words from the [above] and [below] templates, or as it is without one. */
internal fun spokenValue(shown: String, above: String, below: String): String = when {
    shown.startsWith(UnitFormatter.ABOVE) -> above.replace("%1\$s", shown.removePrefix(UnitFormatter.ABOVE))
    shown.startsWith(UnitFormatter.BELOW) -> below.replace("%1\$s", shown.removePrefix(UnitFormatter.BELOW))
    else -> shown
}
