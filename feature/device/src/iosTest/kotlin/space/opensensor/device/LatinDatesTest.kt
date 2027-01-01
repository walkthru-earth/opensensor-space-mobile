package space.opensensor.device

import kotlinx.datetime.TimeZone
import platform.Foundation.NSDate
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSLocale
import platform.Foundation.dateWithTimeIntervalSince1970
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Dates and times keep Latin digits where the region has its own. */
class LatinDatesTest {
    private val egypt = NSLocale("ar_EG")

    /** What the system writes, so the test means something. */
    private fun raw() = NSDateFormatter().apply {
        locale = egypt
        dateFormat = "EEE d MMM HH:mm"
    }.stringFromDate(NSDate.dateWithTimeIntervalSince1970(1_798_102_800.0))

    private fun String.localDigits() = any { it > '9' && it.isDigit() }

    @Test
    fun datesAndTimesAreLatinInEgypt() {
        assertTrue(raw().localDigits(), raw())
        val shown = formatEpoch(1_798_102_800L, TimeZone.UTC, "EEE d MMM HH:mm", egypt)
        // iOS writes the short day without the article, Android with it.
        assertEquals("خميس 24 ديسمبر 09:00", shown)
    }
}
