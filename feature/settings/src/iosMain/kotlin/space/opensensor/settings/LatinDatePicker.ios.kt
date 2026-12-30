package space.opensensor.settings

import androidx.compose.material3.CalendarLocale
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.SelectableDates
import androidx.compose.runtime.Composable
import platform.Foundation.NSDateFormatter
import platform.Foundation.NSDateFormatterNoStyle
import platform.Foundation.NSDateFormatterShortStyle
import platform.Foundation.NSLocale
import platform.Foundation.canonicalLocaleIdentifierFromString
import platform.Foundation.preferredLanguages
import space.opensensor.units.latinDigits

/** The first preferred language, as Material picks it. */
@Composable
internal actual fun latinPickerStates(yearRange: IntRange, selectableDates: SelectableDates): PickerStateFactory {
    val locale = withLatinDigits(NSLocale.preferredLanguages.first() as String)
    return { start, end, month, mode -> DateRangePickerState(locale, start, end, month, yearRange, mode, selectableDates) }
}

private fun withLatinDigits(language: String): NSLocale {
    val identifier = NSLocale.canonicalLocaleIdentifierFromString(language)
    return NSLocale(identifier + (if ('@' in identifier) ";" else "@") + "numbers=latn")
}

internal actual fun latinDatePickerFormatter(): DatePickerFormatter = object : DatePickerFormatter {
    private val material = DatePickerDefaults.dateFormatter()

    override fun formatMonthYear(monthMillis: Long?, locale: CalendarLocale): String? = material.formatMonthYear(monthMillis, locale)?.let(::latinDigits)

    override fun formatDate(dateMillis: Long?, locale: CalendarLocale, forContentDescription: Boolean): String? =
        material.formatDate(dateMillis, locale, forContentDescription)?.let(::latinDigits)
}

internal actual fun DateRangePickerState.dateText(formatter: DatePickerFormatter, millis: Long?, spoken: Boolean): String? =
    formatter.formatDate(millis, locale, forContentDescription = spoken)

@Composable
internal actual fun localDatePattern(): String = NSDateFormatter().apply {
    locale = NSLocale(NSLocale.preferredLanguages.first() as String)
    dateStyle = NSDateFormatterShortStyle
    timeStyle = NSDateFormatterNoStyle
}.dateFormat
