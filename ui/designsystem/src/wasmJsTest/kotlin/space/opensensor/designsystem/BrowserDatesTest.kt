package space.opensensor.designsystem

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith

/** The patterns of History and Files read as on the phones. */
class BrowserDatesTest {
    /** 2026-12-24 09:05 on the wall. */
    private val time = 1_798_103_100_000L

    @Test
    fun everyPatternOfTheScreensInEnglish() {
        val shown = listOf("HH:mm", "EEE", "EEE HH:mm", "EEEE HH:mm", "MMM", "MMM yyyy", "d MMM", "d MMMM", "d MMM yyyy", "EEE d MMM", "EEE d MMM y", "EEEE d MMMM")
            .map { formatBrowserDate(time, it, "en") }
        assertEquals(
            listOf("09:05", "Thu", "Thu 09:05", "Thursday 09:05", "Dec", "Dec 2026", "24 Dec", "24 December", "24 Dec 2026", "Thu 24 Dec", "Thu 24 Dec 2026", "Thursday 24 December"),
            shown,
        )
    }

    /** Egypt writes its own digits, and Saudi Arabia has a calendar of its own. */
    @Test
    fun arabicKeepsLatinDigitsAndTheSameCalendar() {
        for (language in listOf("ar", "ar-EG", "ar-SA")) {
            assertEquals("الخميس 24 ديسمبر 2026 09:05", formatBrowserDate(time, "EEEE d MMMM yyyy HH:mm", language), language)
        }
    }

    @Test
    fun aMonthTakesTheFormItHasBesideADay() {
        assertEquals("24 декабря", formatBrowserDate(time, "d MMMM", "ru"))
        assertEquals("декабрь", formatBrowserDate(time, "MMMM", "ru"))
    }

    /** Beside a day these are the words `java.time` gives a phone. */
    @Test
    fun aCountedMonthKeepsItsWholeWord() {
        val shown = listOf("ja", "zh", "ko", "cs").map { language -> listOf("MMM", "MMMM", "d MMM", "d MMMM").map { formatBrowserDate(time, it, language) } }
        assertEquals(
            listOf(
                listOf("12月", "12月", "24 12月", "24 12月"),
                listOf("12月", "十二月", "24 12月", "24 十二月"),
                listOf("12월", "12월", "24 12월", "24 12월"),
                listOf("pro", "prosinec", "24 pro", "24 prosince"),
            ),
            shown,
        )
    }

    @Test
    fun midnightAndTheTimeBefore1970() {
        assertEquals("00:00", formatBrowserDate(0, "HH:mm", "en"))
        assertEquals("31 Dec 1969 23:59", formatBrowserDate(-60_000, "d MMM yyyy HH:mm", "en"))
    }

    @Test
    fun anUnknownFieldIsRefused() {
        assertFailsWith<IllegalStateException> { formatBrowserDate(time, "HH:mm XXX", "en") }
    }
}
