package space.opensensor.designsystem

import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals

class SpokenValueTest {
    private fun english(shown: String) = spokenValue(shown, "above %1\$s", "below %1\$s")

    private fun arabic(shown: String) = spokenValue(shown, "أعلى من %1\$s", "أقل من %1\$s")

    @Test
    fun theSignBesideABoundBecomesAWord() {
        val above = UnitFormatter.Metric.formatAverage(15.0004, "µg/m³", 0, listOf(15.0))
        val below = UnitFormatter.Metric.formatAverage(0.99985, "m³/m³", 0, listOf(0.9999))
        assertEquals("above 15", english(above))
        assertEquals("أعلى من 15", arabic(above))
        assertEquals("below 0.9999", english(below))
        assertEquals("أقل من 0.9999", arabic(below))
    }

    @Test
    fun anyOtherValueReadsAsShown() {
        for (shown in listOf("15.0", "-3.5", "120")) assertEquals(shown, english(shown))
    }
}
