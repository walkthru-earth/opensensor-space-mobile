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
}
