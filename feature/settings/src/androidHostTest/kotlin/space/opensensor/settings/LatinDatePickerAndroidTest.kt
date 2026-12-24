package space.opensensor.settings

import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import java.text.NumberFormat
import java.util.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Material writes the days with a number format and the months with ICU, both in the locale's digits. */
@OptIn(ExperimentalMaterial3Api::class)
@RunWith(RobolectricTestRunner::class)
class LatinDatePickerAndroidTest {
    private val egypt = Locale.forLanguageTag("ar-EG")
    private val millis = 1_798_102_800_000L

    private fun String.localDigits() = any { it > '9' && it.isDigit() }

    @Test
    fun daysMonthsAndDatesAreLatinInEgypt() {
        val material = DatePickerDefaults.dateFormatter()
        assertTrue(NumberFormat.getIntegerInstance(egypt).format(24).localDigits())
        assertTrue(material.formatDate(millis, egypt)!!.localDigits())

        assertEquals("24", NumberFormat.getIntegerInstance(withLatinDigits(egypt)).format(24))
        // The headline comes with the phone's own locale, the months with the picker's.
        for (locale in listOf(egypt, withLatinDigits(egypt))) {
            val latin = latinDatePickerFormatter()
            val shown = listOf(latin.formatDate(millis, locale), latin.formatDate(millis, locale, forContentDescription = true), latin.formatMonthYear(millis, locale))
            assertTrue(shown.all { it != null && "2026" in it && !it.localDigits() }, "$shown")
        }
    }
}
