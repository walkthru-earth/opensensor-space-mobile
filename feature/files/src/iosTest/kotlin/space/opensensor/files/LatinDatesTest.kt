package space.opensensor.files

import kotlinx.datetime.LocalDate
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The day titles keep Latin digits where the region has its own. */
class LatinDatesTest {
    private val egypt = NSLocale("ar_EG")

    /** What the system writes, so the test means something. */
    private fun raw() = NSDateFormatter().apply {
        locale = egypt
        dateFormat = "EEE d MMM y"
    }.stringFromDate(NSDate.dateWithTimeIntervalSince1970(1_798_102_800.0))

    private fun String.localDigits() = any { it > '9' && it.isDigit() }

    @Test
    fun dayTitlesAreLatinInEgypt() {
        assertTrue(raw().localDigits(), raw())
        val shown = formatLocalDay(LocalDate(2026, 12, 24), egypt)
        assertEquals(false, shown.localDigits(), shown)
        assertTrue("24" in shown && "2026" in shown, shown)
    }
}
