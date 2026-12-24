package space.opensensor.units

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class UnitConversionTest {
    private val imperial = UnitSystem.IMPERIAL

    private fun close(expected: Double, actual: Double, eps: Double = 1e-6) =
        assertTrue(kotlin.math.abs(expected - actual) < eps, "expected $expected but was $actual")

    @Test
    fun celsiusToFahrenheitIsAffine() {
        assertEquals(32.0 to "°F", UnitConversion.convert(0.0, "°C", imperial))
        assertEquals(212.0 to "°F", UnitConversion.convert(100.0, "°C", imperial))
        close(-40.0, UnitConversion.convert(-40.0, "°C", imperial).first)
        close(70.7, UnitConversion.convert(21.5, "°C", imperial).first)
        close(32.0, UnitConversion.convert(273.15, "K", imperial).first)
    }

    @Test
    fun scaledUnits() {
        close(29.92, UnitConversion.convert(1013.25, "hPa", imperial).first, 2e-3)
        close(1.0, UnitConversion.convert(25.4, "mm", imperial).first)
        close(1.0, UnitConversion.convert(1.609344, "km/h", imperial).first)
        close(2.2369363, UnitConversion.convert(1.0, "m/s", imperial).first)
        close(3.2808399, UnitConversion.convert(1.0, "m", imperial).first)
        close(1.0, UnitConversion.convert(1.609344, "km", imperial).first)
        assertEquals("inHg", UnitConversion.displayUnit("hPa", imperial))
        assertEquals("mph", UnitConversion.displayUnit("m/s", imperial))
        assertEquals("ft", UnitConversion.displayUnit("m", imperial))
        assertEquals("mi", UnitConversion.displayUnit("km", imperial))
        assertEquals("in", UnitConversion.displayUnit("mm", imperial))
    }

    @Test
    fun roundTripsBackToSource() {
        listOf("°C", "K", "hPa", "Pa", "kPa", "mm", "cm", "m", "km", "m/s", "km/h", "mm/h", "L", "mL", "m³", "kg", "g").forEach { unit ->
            listOf(-12.5, 0.0, 3.25, 1013.0).forEach { v ->
                val shown = UnitConversion.convert(v, unit, imperial).first
                close(v, UnitConversion.toSource(shown, unit, imperial), 1e-9)
            }
        }
    }

    @Test
    fun unknownAndNonConvertibleUnitsPassThrough() {
        listOf("µg/m³", "ppm", "ppb", "%", "dB", "lux", "mV", "AQI", "per 0.1 L", "something odd", "").forEach { unit ->
            assertEquals(12.3 to unit, UnitConversion.convert(12.3, unit, imperial))
            assertFalse(UnitConversion.converts(unit, imperial))
            assertNull(UnitConversion.displayDecimals(unit, imperial))
        }
    }

    @Test
    fun metricAndAutoAreIdentity() {
        assertEquals(21.5 to "°C", UnitConversion.convert(21.5, "°C", UnitSystem.METRIC))
        assertEquals(21.5 to "°C", UnitConversion.convert(21.5, "°C", UnitSystem.AUTO))
        assertEquals(21.5, UnitFormatter(UnitSystem.AUTO).value(21.5, "°C"))
    }

    @Test
    fun nullStaysNull() {
        val f = UnitFormatter(imperial)
        assertNull(f.value(null as Double?, "°C"))
        assertNull(f.value(null as Float?, "°C"))
        close(77.0, f.value(25.0, "°C"))
    }

    @Test
    fun autoResolvesFromRegion() {
        assertEquals(UnitSystem.IMPERIAL, UnitSystem.AUTO.resolve("US"))
        assertEquals(UnitSystem.IMPERIAL, UnitSystem.AUTO.resolve("us"))
        assertEquals(UnitSystem.IMPERIAL, UnitSystem.AUTO.resolve("LR"))
        assertEquals(UnitSystem.IMPERIAL, UnitSystem.AUTO.resolve("MM"))
        assertEquals(UnitSystem.METRIC, UnitSystem.AUTO.resolve("GB"))
        assertEquals(UnitSystem.METRIC, UnitSystem.AUTO.resolve("DE"))
        assertEquals(UnitSystem.METRIC, UnitSystem.AUTO.resolve(null))
        assertEquals(UnitSystem.METRIC, UnitSystem.METRIC.resolve("US"))
        assertEquals(UnitSystem.IMPERIAL, UnitSystem.IMPERIAL.resolve("DE"))
        assertTrue(systemUnitSystem() != UnitSystem.AUTO)
    }

    @Test
    fun parsesStoredNames() {
        assertEquals(UnitSystem.IMPERIAL, UnitSystem.parse("IMPERIAL"))
        assertEquals(UnitSystem.AUTO, UnitSystem.parse(null))
        assertEquals(UnitSystem.AUTO, UnitSystem.parse("bogus"))
    }

    @Test
    fun fixedDecimals() {
        assertEquals("70.7", formatFixed(70.7, 1))
        assertEquals("-3", formatFixed(-3.0, 0))
        assertEquals("29.92", formatFixed(29.921, 2))
        assertEquals("0", formatFixed(-0.01, 0))
    }

    @Test
    fun formatUsesTheProfileDecimalsUnlessTheSystemConverts() {
        assertEquals("0.32", UnitFormatter.Metric.format(0.3151, "m3/m3", decimals = 2))
        assertEquals("25", UnitFormatter.Metric.format(24.6, "°C", decimals = 0))
        assertEquals("0.32", UnitFormatter(imperial).format(0.3151, "m3/m3", decimals = 2), "a unit that does not convert keeps the column's")
    }

    /** The decimals follow the column's precision and the factor, so no digit the board gave is lost and none is made up. */
    @Test
    fun convertedDecimalsFollowTheColumnAndTheFactor() {
        val f = UnitFormatter(imperial)
        assertEquals("4.04", f.format(1.23, "m", decimals = 2))
        assertEquals("3.9", f.format(1.2, "m", decimals = 1))
        assertEquals("39", f.format(12.0, "m", decimals = 0))
        assertEquals("0.484", f.format(12.3, "mm", decimals = 1))
        assertEquals("0.47", f.format(12.0, "mm", decimals = 0))
        assertEquals("42", f.format(1.2, "m3", decimals = 1))
    }

    @Test
    fun familiarUnitsStillReadNaturally() {
        val f = UnitFormatter(imperial)
        assertEquals("70.7", f.format(21.5, "Cel", decimals = 1))
        assertEquals("76", f.format(24.6, "°C", decimals = 0), "a whole degree Celsius gives a whole degree Fahrenheit")
        assertEquals("29.92", f.format(1013.2, "hPa", decimals = 1), "a barometer reads two decimals")
        assertEquals("29.91", f.format(1013.0, "hPa", decimals = 0))
        assertEquals("7.6", f.format(12.3, "km/h", decimals = 1))
        assertEquals("2.7", f.format(1.2, "m/s", decimals = 1))
        assertEquals("7.6", f.format(12.3, "km", decimals = 1))
    }

    @Test
    fun convertedDecimalsStayInRange() {
        listOf("Pa", "m", "m³", "Cel").forEach { unit ->
            for (d in 0..12) assertTrue(checkNotNull(UnitConversion.displayDecimals(unit, imperial, d)) in 0..UnitConversion.MAX_DECIMALS)
        }
    }

    @Test
    fun anAverageShowsAtLeastOneDecimal() {
        val f = UnitFormatter.Metric
        assertEquals("15.4", f.formatAverage(15.4, "µg/m³", decimals = 0))
        assertEquals("15", f.format(15.4, "µg/m³", decimals = 0), "one sample keeps the column's own")
        assertEquals("0.04", f.formatAverage(0.04, "m³/m³", decimals = 2))
        assertEquals("173", f.formatAverage(172.6, "µg/m³", decimals = 1), "whole from 100 up")
        assertEquals("172.60", f.formatAverage(172.6, "µg/m³", decimals = 2), "a finer column keeps its decimals")
        assertEquals("-120", f.formatAverage(-120.2, "°C", decimals = 0))
        assertEquals("70.7", UnitFormatter(imperial).formatAverage(21.5, "°C", decimals = 0))
    }

    @Test
    fun anAverageNeverRoundsAcrossABoundOfItsScale() {
        val f = UnitFormatter.Metric
        val edges = listOf(15.0, 100.0)
        assertEquals("15.4", f.formatAverage(15.4, "µg/m³", 0, edges))
        assertEquals("15.04", f.formatAverage(15.04, "µg/m³", 0, edges), "15.0 would read as within 15")
        assertEquals("15.0", f.formatAverage(15.0, "µg/m³", 0, edges))
        assertEquals("100.4", f.formatAverage(100.4, "µg/m³", 0, edges), "100 would read as within 100")
        // The bound converts with the value, 30 °C is 86 °F.
        assertEquals("86.04", UnitFormatter(imperial).formatAverage(30.02, "°C", 1, listOf(30.0)))
    }

    @Test
    fun anAverageTooCloseToABoundSaysItsSide() {
        val f = UnitFormatter.Metric
        assertEquals("> 15", f.formatAverage(15.0004, "µg/m³", 0, listOf(15.0, 25.0)))
        assertEquals("> 37.5", f.formatAverage(37.50004, "µg/m³", 0, listOf(25.0, 37.5)))
        assertEquals("< 0.9999", f.formatAverage(0.99985, "m³/m³", 0, listOf(0.9999)))
        assertEquals("0.9999", f.formatAverage(0.9999, "m³/m³", 0, listOf(0.9999)), "the bound itself")
        assertEquals("15.0", f.formatAverage(14.9996, "µg/m³", 0, listOf(15.0)), "15.0 is within 15, so nothing contradicts")
    }

    /** A converted bound has more decimals than the text prints, so the printed one lies on the side that keeps the comparison true. */
    @Test
    fun aPrintedComparisonIsTrueForEveryBound() {
        val f = UnitFormatter(imperial)
        assertEquals("> 0.35433", f.formatAverage(9.000001, "mm", 0, listOf(9.0)).trimEnd('0'))
        var compared = 0
        for (unit in listOf("mm", "hPa", "Pa", "km/h", "m/s", "m", "Cel")) {
            for (step in 1..400) {
                val bound = step * 0.7
                for (off in listOf(-1e-6, -1e-7, -1e-9, 1e-9, 1e-7, 1e-6)) {
                    val value = bound + off
                    val text = f.formatAverage(value, unit, 0, listOf(bound))
                    val shown = f.value(value, unit)
                    if (text.startsWith(UnitFormatter.ABOVE)) assertTrue(shown > text.drop(2).toDouble(), "$value $unit is $shown, not $text")
                    if (text.startsWith(UnitFormatter.BELOW)) assertTrue(shown < text.drop(2).toDouble(), "$value $unit is $shown, not $text")
                    if (text[0] in "<>") compared++
                }
            }
        }
        assertTrue(compared > 1000, "only $compared comparisons")
    }

    @Test
    fun aPascalBarometerReadsTwoDecimals() {
        assertEquals("29.92", UnitFormatter(imperial).format(101325.0, "Pa", decimals = 0))
    }

    @Test
    fun aStoredFloatIsTheDecimalItStandsFor() {
        for (v in listOf("0.1", "0.2", "0.4", "15.04", "37.5", "-0.3")) assertEquals(v.toDouble(), v.toFloat().decimal())
        assertTrue(Float.NaN.decimal().isNaN())
        assertEquals(1e-7, 1e-7f.decimal())
    }

    /** The number shown and the step agree on both sides of every bound, whole or fractional. */
    @Test
    fun theNumberAndTheStepAgreeAroundEveryBound() {
        val f = UnitFormatter.Metric
        for (bound in listOf(0.1, 0.2, 0.4, 0.75, 15.0, 37.5, 100.0, 150.0)) {
            for (off in listOf(-0.03, -0.004, -0.0004, 0.0, 0.0004, 0.004, 0.03)) {
                for (decimals in 0..2) {
                    val value = (bound + off).toFloat().decimal()
                    val shown = f.formatAverage(value, "x", decimals, listOf(bound))
                    val within = if (shown.startsWith("> ")) false else shown.removePrefix("< ").toDouble() <= bound
                    assertEquals(value <= bound, within, "$value beside $bound shows as $shown")
                }
            }
        }
    }
}
