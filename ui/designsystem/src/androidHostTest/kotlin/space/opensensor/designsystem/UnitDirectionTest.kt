package space.opensensor.designsystem

import androidx.compose.ui.unit.LayoutDirection
import space.opensensor.units.UcumDisplay
import java.text.Bidi
import kotlin.test.Test
import kotlin.test.assertEquals

/** The order a unit is drawn in, from the Unicode bidirectional algorithm, alone, beside its number and inside a sentence. */
class UnitDirectionTest {
    private val units = listOf("Cel", "[degF]", "deg/s", "deg", "ug/m3", "%", "hPa", "[ppm]", "m3/m3", "s-1", "lx", "kPa", "dB", "mV", "10*3/uL", "%{RH}").map(UcumDisplay::of)

    @Test
    fun arabicKeepsEveryUnitWhole() {
        for (unit in units) {
            val drawn = drawnUnit(unit, LayoutDirection.Rtl)
            assertEquals(unit, drawn(drawn, Bidi.DIRECTION_RIGHT_TO_LEFT))
            // The number is read first, so it stands on the right of its unit.
            val beside = "$unit 21.5"
            assertEquals(beside, drawn("21.5 $drawn", Bidi.DIRECTION_RIGHT_TO_LEFT))
            assertEquals("${"اليوم".reversed()} $beside ${"المتوسط".reversed()}", drawn("المتوسط 21.5 $drawn اليوم", Bidi.DIRECTION_RIGHT_TO_LEFT))
        }
    }

    /** Without the marks, which proves the test sees the fault. */
    @Test
    fun aPlainDegreeUnitTurnsAroundInArabic() = assertEquals("C° 21.5", drawn("21.5 °C", Bidi.DIRECTION_RIGHT_TO_LEFT))

    @Test
    fun englishAddsNothing() {
        for (unit in units) {
            assertEquals(unit, drawnUnit(unit, LayoutDirection.Ltr))
            assertEquals("21.5 $unit", drawn("21.5 $unit", Bidi.DIRECTION_LEFT_TO_RIGHT))
        }
    }

    @Test
    fun arabicMarksOnlyAUnitThatTurnsAround() {
        val marked = units.filter { drawnUnit(it, LayoutDirection.Rtl) != it }
        assertEquals(listOf("°C", "°F", "°/s", "10*3/uL", "%RH"), marked)
    }

    private fun arabic(text: String) = drawn(drawnNumbers(text, LayoutDirection.Rtl), Bidi.DIRECTION_RIGHT_TO_LEFT)

    private val celsius = drawnUnit("°C", LayoutDirection.Rtl)

    /** Without the marks, which proves the test sees the fault. */
    @Test
    fun aPlainNumberBelowZeroTurnsAroundInArabic() = assertEquals("°C 5-", drawn("-5 $celsius", Bidi.DIRECTION_RIGHT_TO_LEFT))

    @Test
    fun arabicKeepsTheSignBeforeANumberBelowZero() {
        assertEquals("-5", arabic("-5"))
        assertEquals("°C -5", arabic("-5 $celsius"))
        assertEquals("dBm -67", arabic("-67 dBm"))
        assertEquals("hPa -0.25", arabic("-0.25 hPa"))
        assertEquals("-1.200e-05", arabic("-1.200e-05"))
        assertEquals("1.200e-05", arabic("1.200e-05"))
        // The sign beside a bound mirrors, so read from the right this is "> -5".
        assertEquals("-5 >", arabic("> -5"))
    }

    @Test
    fun arabicKeepsBothEndsOfARange() {
        val to = "إلى".reversed()
        assertEquals("°C 3 $to -5", arabic("-5 إلى 3 $celsius"))
        assertEquals("°C -2 $to -5", arabic("-5 إلى -2 $celsius"))
        assertEquals("-2 ${"الأقصى".reversed()}  -5 ${"الأدنى".reversed()}", arabic("الأدنى -5  الأقصى -2"))
    }

    @Test
    fun englishAddsNothingToANumberBelowZero() {
        for (text in listOf("-5 °C", "-5 to 3 °C", "-67 dBm", "-1.200e-05", "> -5")) assertEquals(text, drawnNumbers(text, LayoutDirection.Ltr))
    }

    private fun arabicValue(value: String) = drawn("الأول ${drawnValue(value, LayoutDirection.Rtl)}", Bidi.DIRECTION_RIGHT_TO_LEFT)

    /** South of the equator the latitude alone is below zero, and must not land beside `lon`. */
    @Test
    fun arabicKeepsAPointWhole() {
        val first = "الأول".reversed()
        for (point in listOf("lon 36.82000 lat -1.28600", "lon -70.66000 lat -33.45000", "lon -0.18700 lat 5.60370", "lon 31.23570 lat 30.04440")) {
            assertEquals("$point $first", arabicValue(point))
        }
        val row = listOf("-5", "lon 36.82000 lat -1.28600", "7").joinToString(" · ") { drawnValue(it, LayoutDirection.Rtl) }
        assertEquals("7 · lon 36.82000 lat -1.28600 · -5", drawn(row, Bidi.DIRECTION_RIGHT_TO_LEFT))
    }

    @Test
    fun arabicKeepsAnyOtherValueWithASignOrASpace() {
        val first = "الأول".reversed()
        for (value in listOf("-5.200", "-1.200e-05", "2026-12-05 14:15", "Lab -12", "OS-787b", "12:AB:34:CD:56:EF", "7 A-B")) assertEquals("$value $first", arabicValue(value))
        assertEquals("Lab -12", drawnValue("Lab -12", LayoutDirection.Ltr))
        assertEquals("5", drawnValue("5", LayoutDirection.Rtl))
    }

    /** Read from the right, an Arabic network name stands in the reverse order on the screen, a Latin one as it is. */
    @Test
    fun aNetworkNameKeepsTheOrderOfItsOwnLetters() {
        val connected = "متصل بـ"
        for ((name, shown) in listOf("5 GHz-Lab 2" to "5 GHz-Lab 2", "بيت-سما" to "بيت-سما".reversed(), "بيت 5" to "5 ${"بيت".reversed()}")) {
            assertEquals("$shown ${connected.reversed()}", drawn("$connected ${drawnValue(name, LayoutDirection.Rtl)}", Bidi.DIRECTION_RIGHT_TO_LEFT))
        }
    }

    @Test
    fun arabicKeepsTheEndOfAShortenedCode() {
        for (code in listOf("b41d37a48c04ff", "0123456789abcdef", "abcdef0123456789")) {
            assertEquals("${code.take(12)}…", drawn(drawnShortCode(code, 12, LayoutDirection.Rtl), Bidi.DIRECTION_RIGHT_TO_LEFT))
            assertEquals("${code.take(12)}…", drawnShortCode(code, 12, LayoutDirection.Ltr))
        }
    }

    /** A name such as a Wi-Fi network is drawn as given. */
    @Test
    fun arabicDrawsANameWithANumberAsItIs() = assertEquals("Lab -12", drawn("Lab -12", Bidi.DIRECTION_RIGHT_TO_LEFT))
}
