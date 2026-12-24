package space.opensensor.discover

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.units.UnitConversion
import space.opensensor.units.UnitFormatter
import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/** The phone's IANA time zone, used only to pick the region the map first opens on. */
internal expect fun currentTimeZoneId(): String

internal expect fun nowEpochMillis(): Long

/** Calls [onEscape] for an Escape key that a focused text field inside keeps from the key events. Nothing where it keeps none. */
@Composable
internal expect fun textFieldEscape(onEscape: () -> Unit): Modifier

/**
 * An axis end, a bar border or an edge at the property's precision from the dictionary (1 → "14", 0.5 → "21.5"). Without a
 * precision, one decimal. A mean takes [formatMean]. Under [units] a convertible unit is converted for display
 * with the decimals that keep that precision (21.5 °C → "70.7" °F). Scales, colours and statistics stay
 * on the feed's SI values.
 */
fun formatValue(value: Double, property: FeedProperty?, units: UnitFormatter = UnitFormatter.Metric): String {
    val decimals = decimalsOf(property?.precision)
    return if (property == null) formatDecimals(value, decimals) else units.format(value, property.unit, decimals)
}

/**
 * The mean of an area, or the lowest or highest beside it, by the average rule of History
 * ([UnitFormatter.formatAverage]), so the number and its step never contradict each other. It may start
 * with a sign beside a bound, "> 15", which a screen reader gets as a word.
 */
internal fun formatMean(value: Double, property: FeedProperty, units: UnitFormatter): String =
    units.formatAverage(value, property.unit, decimalsOf(property.precision), property.scale?.steps?.mapNotNull { it.upper }.orEmpty())

/**
 * The decimals a declared [precision] needs, 1 → 0, 0.5 → 1, 0.001 → 3, at most [UnitConversion.MAX_DECIMALS].
 * Without one, or for one that is not above zero, one decimal.
 */
internal fun decimalsOf(precision: Double?): Int {
    if (precision == null || !(precision > 0.0)) return 1
    return (0..UnitConversion.MAX_DECIMALS).firstOrNull { 10.0.pow(-it) <= precision * (1 + 1e-9) } ?: UnitConversion.MAX_DECIMALS
}

/** The property's unit as shown under [units] ("°C" → "°F" for imperial). */
fun unitLabel(property: FeedProperty, units: UnitFormatter = UnitFormatter.Metric): String = units.unit(property.unit)

internal fun formatDecimals(value: Double, decimals: Int): String {
    if (!value.isFinite()) return value.toString()
    var scale = 1L
    repeat(decimals) { scale *= 10 }
    val scaled = (abs(value) * scale).roundToLong()
    val whole = scaled / scale
    val frac = scaled % scale
    val sign = if (value < 0 && scaled != 0L) "-" else ""
    return if (decimals == 0) "$sign$whole" else "$sign$whole." + frac.toString().padStart(decimals, '0')
}
