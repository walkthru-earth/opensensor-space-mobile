package space.opensensor.units

import kotlin.math.abs
import kotlin.math.pow
import kotlin.math.roundToLong

/**
 * The measurement system the user picked in Settings. [AUTO] follows the phone (its region, or the
 * system measurement setting where the platform exposes one). Display only: stored readings,
 * Parquet files, exports, scales, bands and colours always stay on the original SI values.
 */
enum class UnitSystem {
    AUTO,
    METRIC,
    IMPERIAL,
    ;

    /** [METRIC] or [IMPERIAL]. [AUTO] resolves from [regionCode] (ISO 3166 alpha-2, any case). */
    fun resolve(regionCode: String?): UnitSystem = if (this == AUTO) forRegion(regionCode) else this

    companion object {
        /**
         * Regions whose everyday units are US customary (CLDR `measurementSystem` US), plus the US
         * territories that inherit them. The United Kingdom uses Celsius and hectopascals for weather,
         * so it stays metric here.
         */
        val IMPERIAL_REGIONS: Set<String> = setOf("US", "LR", "MM", "PR", "GU", "VI", "AS", "MP", "UM")

        /** The system a region uses. Unknown or missing regions are metric. */
        fun forRegion(regionCode: String?): UnitSystem =
            if (regionCode?.trim()?.uppercase() in IMPERIAL_REGIONS) IMPERIAL else METRIC

        /** The stored name back to a value. Anything unknown is [AUTO]. */
        fun parse(name: String?): UnitSystem = entries.firstOrNull { it.name == name } ?: AUTO
    }
}

/** The phone's own measurement system, [UnitSystem.METRIC] or [UnitSystem.IMPERIAL]. */
expect fun systemUnitSystem(): UnitSystem

/**
 * The one conversion table. Keys are the SI unit strings that appear in the metric registry and the
 * public feed dictionary, the UCUM codes of the board templates (`Cel`, `m3`), plus a few spellings
 * of each. A unit missing from the table (µg/m³, ppm, ppb, %, dB, lux, mV, AQI, counts, indices) keeps
 * its value and shows the [UcumDisplay] symbol of its code, so an unknown string passes through.
 */
object UnitConversion {
    /** The most decimals a converted value shows. */
    const val MAX_DECIMALS = 6

    /**
     * [decimals] show a value whose own precision the caller does not know. [factor] is how much the
     * shown value moves per source unit. [most] caps the decimals of a unit people read at a fixed precision.
     */
    private class Rule(
        val to: String,
        val decimals: Int,
        val factor: Double,
        val most: Int = MAX_DECIMALS,
        val forward: (Double) -> Double = { it * factor },
        val inverse: (Double) -> Double = { it / factor },
    )

    private fun scale(to: String, factor: Double, decimals: Int, most: Int = MAX_DECIMALS) = Rule(to, decimals, factor, most)

    private val celsius = Rule("°F", 1, 1.8, forward = { it * 9.0 / 5.0 + 32.0 }, inverse = { (it - 32.0) * 5.0 / 9.0 })
    private val kelvin = Rule("°F", 1, 1.8, forward = { (it - 273.15) * 9.0 / 5.0 + 32.0 }, inverse = { (it - 32.0) * 5.0 / 9.0 + 273.15 })

    private const val IN_HG_PER_HPA = 1.0 / 33.86389
    private const val FT_PER_M = 1.0 / 0.3048
    private const val MI_PER_KM = 1.0 / 1.609344
    private const val MPH_PER_MS = 3600.0 / 1609.344
    private const val IN_PER_MM = 1.0 / 25.4

    private val rules: Map<String, Rule> = buildMap {
        listOf("°C", "℃", "degC", "Cel").forEach { put(it, celsius) }
        put("K", kelvin)
        listOf("hPa", "mbar", "mb").forEach { put(it, scale("inHg", IN_HG_PER_HPA, 2, most = 2)) }
        put("Pa", scale("inHg", IN_HG_PER_HPA / 100.0, 2, most = 2))
        put("kPa", scale("inHg", IN_HG_PER_HPA * 10.0, 2))
        put("mm", scale("in", IN_PER_MM, 2))
        put("cm", scale("in", IN_PER_MM * 10.0, 1))
        put("m", scale("ft", FT_PER_M, 0))
        put("km", scale("mi", MI_PER_KM, 1))
        put("m/s", scale("mph", MPH_PER_MS, 1))
        listOf("km/h", "kmh", "kph").forEach { put(it, scale("mph", MI_PER_KM, 1)) }
        listOf("mm/h", "mm/hr").forEach { put(it, scale("in/h", IN_PER_MM, 2)) }
        put("L", scale("gal", 1.0 / 3.785411784, 2))
        put("mL", scale("fl oz", 1.0 / 29.5735295625, 1))
        listOf("m³", "m3").forEach { put(it, scale("ft³", 35.31466672148859, 1)) }
        put("kg", scale("lb", 1.0 / 0.45359237, 1))
        put("g", scale("oz", 1.0 / 28.349523125, 1))
    }

    private fun rule(unit: String, system: UnitSystem): Rule? = if (system == UnitSystem.IMPERIAL) rules[unit.trim()] else null

    /** True when [unit] changes under [system]. */
    fun converts(unit: String, system: UnitSystem): Boolean = rule(unit, system) != null

    /**
     * [value] in [unit] as shown under [system]: the converted value and its unit string. [system]
     * should be resolved. [UnitSystem.AUTO] and [UnitSystem.METRIC] keep the value and show the
     * [UcumDisplay] symbol of [unit].
     */
    fun convert(value: Double, unit: String, system: UnitSystem): Pair<Double, String> {
        val r = rule(unit, system) ?: return value to UcumDisplay.of(unit)
        return r.forward(value) to r.to
    }

    /** The unit string shown under [system], the converted unit or else the [UcumDisplay] symbol. */
    fun displayUnit(unit: String, system: UnitSystem): String = rule(unit, system)?.to ?: UcumDisplay.of(unit)

    /**
     * Usual decimals of a converted value, for a caller that does not know the column's own, or null
     * when [unit] does not convert (keep the caller's).
     */
    fun displayDecimals(unit: String, system: UnitSystem): Int? = rule(unit, system)?.decimals

    /**
     * Decimals that keep the precision of a column that shows [decimals] in [unit] once converted, or
     * null when [unit] does not convert. It takes the fewest decimals whose last digit is worth at most
     * two of the column's own, so 1.23 m is 4.04 ft, 21.5 °C is 70.7 °F and 12.3 km/h is 7.6 mph.
     * Barometric hPa and Pa stop at the usual two decimals of inHg.
     */
    fun displayDecimals(unit: String, system: UnitSystem, decimals: Int): Int? {
        val r = rule(unit, system) ?: return null
        val coarsest = 2.0 * r.factor * 10.0.pow(-decimals) * (1 + 1e-9)
        return (0..r.most).firstOrNull { 10.0.pow(-it) <= coarsest } ?: r.most
    }

    /** A shown value back to [unit] (the SI side). The inverse of [convert]. */
    fun toSource(shown: Double, unit: String, system: UnitSystem): Double = rule(unit, system)?.inverse?.invoke(shown) ?: shown
}

/**
 * A resolved [UnitSystem] for screens. Construct it once per composition with the resolved system;
 * [UnitSystem.AUTO] is treated as metric. Missing values stay null.
 */
class UnitFormatter(system: UnitSystem) {
    val system: UnitSystem = if (system == UnitSystem.AUTO) UnitSystem.METRIC else system

    fun value(value: Double, unit: String): Double = UnitConversion.convert(value, unit, system).first

    fun value(value: Double?, unit: String): Double? = value?.let { value(it, unit) }

    fun value(value: Float, unit: String): Float = value(value.toDouble(), unit).toFloat()

    fun value(value: Float?, unit: String): Float? = value?.let { value(it, unit) }

    fun unit(unit: String): String = UnitConversion.displayUnit(unit, system)

    /** Decimals for a column that shows [decimals] in [unit], kept as they are when the unit does not convert. */
    fun decimals(unit: String, decimals: Int): Int = UnitConversion.displayDecimals(unit, system, decimals) ?: decimals

    fun converts(unit: String): Boolean = UnitConversion.converts(unit, system)

    /**
     * One sample [value] in [unit] as this system shows it, with the column's own [decimals]. A unit this
     * system converts gets the decimals that keep that precision.
     */
    fun format(value: Double, unit: String, decimals: Int): String = formatFixed(value(value, unit), decimals(unit, decimals))

    /**
     * An average [value] (an hour, a day, a file) in [unit], of a column that shows [decimals]. An average
     * is finer than one sample, so it shows the column's decimals and at least one, except that from 100
     * up a column of 0 or 1 decimals shows none. [edges] are the bounds of the column's scale in [unit].
     * The step is judged on the unrounded value, so where rounding would print a number on the other
     * side of a bound, up to two more decimals keep the number and its step from contradicting each other.
     * A value closer than that says its side of the bound, "> 15", with [ABOVE] or [BELOW] in front. A stored `Float` comes in through [decimal].
     */
    fun formatAverage(value: Double, unit: String, decimals: Int, edges: List<Double> = emptyList()): String {
        val shown = value(value, unit)
        val own = decimals(unit, decimals)
        val usual = if (own <= 1 && abs(shown) >= WHOLE_FROM) 0 else maxOf(own, 1)
        val bounds = edges.map { value(it, unit) }

        fun step(v: Double) = bounds.indexOfFirst { v <= it }
        (usual..usual + 2).map { formatFixed(shown, it) }.firstOrNull { step(it.toDouble()) == step(shown) }?.let { return it }
        // Rounding crosses a bound whatever the decimals, so the bound itself is shown with the side the value is on.
        val above = bounds.lastOrNull { it < shown }
        if (above != null && formatFixed(shown, usual + 2).toDouble() <= above) return ABOVE + boundText(above) { it < shown }
        val below = bounds.firstOrNull { it >= shown } ?: return formatFixed(shown, usual)
        return if (below == shown) boundText(below) else BELOW + boundText(below) { it > shown }
    }

    /**
     * [bound] with only the decimals it needs. A converted bound can need more than the last one printed,
     * so it moves by one in that decimal when the rounded number does not hold the comparison [isTrue].
     */
    private fun boundText(bound: Double, isTrue: (Double) -> Boolean = { true }): String {
        val texts = (0..UnitConversion.MAX_DECIMALS).map { formatFixed(bound, it) }
        texts.firstOrNull { it.toDouble() == bound }?.let { return it }
        val last = 10.0.pow(-UnitConversion.MAX_DECIMALS)
        return (listOf(texts.last()) + listOf(bound - last, bound + last).map { formatFixed(it, UnitConversion.MAX_DECIMALS) })
            .firstOrNull { isTrue(it.toDouble()) } ?: texts.last()
    }

    companion object {
        val Metric = UnitFormatter(UnitSystem.METRIC)

        /** The sign before a bound a value is just above. A screen reader gets a word for it. */
        const val ABOVE = "> "

        /** The sign before a bound a value is just below. */
        const val BELOW = "< "

        /** From here up an average of a column with 0 or 1 decimals is whole. */
        private const val WHOLE_FROM = 100.0
    }
}

/**
 * This stored value as the decimal number it stands for. `0.1f.toDouble()` is a little above 0.1, so a
 * mean on a bound would land in the next step. Convert once, before both judging and formatting.
 */
fun Float.decimal(): Double = if (isFinite()) toString().toDouble() else toDouble()

/** [value] with exactly [decimals] decimals, `.` as separator. Common code has no `String.format`. */
fun formatFixed(value: Double, decimals: Int): String {
    if (!value.isFinite()) return value.toString()
    var scale = 1L
    repeat(decimals) { scale *= 10 }
    val scaled = (abs(value) * scale).roundToLong()
    val whole = scaled / scale
    val frac = scaled % scale
    val sign = if (value < 0 && scaled != 0L) "-" else ""
    return if (decimals == 0) "$sign$whole" else "$sign$whole." + frac.toString().padStart(decimals, '0')
}
