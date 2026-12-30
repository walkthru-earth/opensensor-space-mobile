package space.opensensor.designsystem

import androidx.compose.ui.unit.LayoutDirection
import kotlin.test.Test
import kotlin.test.assertEquals

/** Which parts of a drawn text get a direction of their own, on every platform's regular expressions. */
class DrawnNumbersTest {
    /** The marks as brackets, so a failure can be read. */
    private fun marked(text: String) = drawnNumbers(text, LayoutDirection.Rtl).replace(ISOLATE, '[').replace(END_ISOLATE, ']')

    @Test
    fun aNumberBelowZeroIsMarked() {
        assertEquals("[-5]", marked("-5"))
        assertEquals("> [-5.25] hPa", marked("> -5.25 hPa"))
        assertEquals("الأدنى [-5]  الأقصى 3", marked("الأدنى -5  الأقصى 3"))
        assertEquals("lon [-0.200] lat 5.600", marked("lon -0.200 lat 5.600"))
        assertEquals("[-1.200e-05] · [1.200e-05] · 1.200e+05", marked("-1.200e-05 · 1.200e-05 · 1.200e+05"))
    }

    @Test
    fun eachPartOfANameIsMarked() {
        fun parts(text: String, direction: LayoutDirection = LayoutDirection.Rtl) = drawnParts(text, direction).replace(ISOLATE, '[').replace(END_ISOLATE, ']')
        assertEquals("[Board A] · [aaaaaaaa]", parts("Board A · aaaaaaaa"))
        assertEquals("Board A", parts("Board A"))
        assertEquals("Board A · aaaaaaaa", parts("Board A · aaaaaaaa", LayoutDirection.Ltr))
    }

    @Test
    fun aDashThatIsNoMinusSignStaysUnmarked() {
        for (text in listOf("2026-12-05", "OS-7500", "13:00-14:00", "v0.1-5", "a4:cf-12", "-", "n/a", "5", "idf-5.5", "2e-05-x")) assertEquals(text, marked(text))
    }
}
