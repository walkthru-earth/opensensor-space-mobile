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
}
