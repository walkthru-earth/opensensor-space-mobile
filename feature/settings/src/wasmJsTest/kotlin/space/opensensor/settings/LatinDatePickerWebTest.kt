package space.opensensor.settings

import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.ui.text.intl.Locale
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** `Intl` writes dates in the digits of the locale and gives no pattern. LatinDatePickerAndroidTest is the twin on Android. */
@OptIn(ExperimentalMaterial3Api::class)
class LatinDatePickerWebTest {
    private val egypt = Locale("ar-EG")
    private val millis = 1_798_102_800_000L

    @Test
    fun monthsAndDatesAreLatinInEgypt() {
        for (locale in listOf(egypt, withLatinDigits(egypt))) {
            val latin = latinDatePickerFormatter()
            val shown = listOf(latin.formatDate(millis, locale), latin.formatDate(millis, locale, forContentDescription = true), latin.formatMonthYear(millis, locale))
            assertTrue(shown.all { it != null && "2026" in it && it.none { c -> c > '9' && c.isDigit() } }, "$shown")
        }
    }

    @Test
    fun theLanguageAndTheRegionStay() {
        val latin = withLatinDigits(egypt)
        assertEquals("ar" to "EG", latin.language to latin.region)
    }

    @Test
    fun aDateIsTypedInTheOrderOfTheBrowser() {
        for ((tag, typed) in listOf("ar-EG" to "٢٤١٢٢٠٢٦", "en-US" to "12242026", "en-GB" to "24122026", "fa-IR" to "۲۰۲۶۱۲۲۴", "de-DE" to "24122026")) {
            val format = TypedDateFormat.of(shortDatePattern(tag))
            assertEquals("2026-12-24", format.epochDay(format.digitsOf(typed))?.let(::isoDate), "$tag reads ${format.pattern}")
        }
    }
}
