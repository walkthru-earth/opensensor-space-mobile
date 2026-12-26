package space.opensensor.settings

import androidx.compose.material3.CalendarLocale
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.SelectableDates
import androidx.compose.runtime.Composable
import androidx.compose.ui.platform.LocalConfiguration
import space.opensensor.units.latinDigits
import java.time.chrono.IsoChronology
import java.time.format.DateTimeFormatterBuilder
import java.time.format.FormatStyle
import java.util.Locale

@Composable
internal actual fun latinPickerStates(yearRange: IntRange, selectableDates: SelectableDates): PickerStateFactory {
    val locale = withLatinDigits(LocalConfiguration.current.locales[0])
    return { start, end, month, mode -> DateRangePickerState(locale, start, end, month, yearRange, mode, selectableDates) }
}

internal fun withLatinDigits(locale: Locale): Locale = Locale.Builder().setLocale(locale).setUnicodeLocaleKeyword("nu", "latn").build()

internal actual fun latinDatePickerFormatter(): DatePickerFormatter = object : DatePickerFormatter {
    private val material = DatePickerDefaults.dateFormatter()

    override fun formatMonthYear(monthMillis: Long?, locale: CalendarLocale): String? = material.formatMonthYear(monthMillis, locale)?.let(::latinDigits)

    override fun formatDate(dateMillis: Long?, locale: CalendarLocale, forContentDescription: Boolean): String? =
        material.formatDate(dateMillis, locale, forContentDescription)?.let(::latinDigits)
}

internal actual fun DateRangePickerState.dateText(formatter: DatePickerFormatter, millis: Long?, spoken: Boolean): String? =
    formatter.formatDate(millis, locale, forContentDescription = spoken)

@Composable
internal actual fun localDatePattern(): String = shortDatePattern(LocalConfiguration.current.locales[0])

internal fun shortDatePattern(locale: Locale): String = DateTimeFormatterBuilder.getLocalizedDateTimePattern(FormatStyle.SHORT, null, IsoChronology.INSTANCE, locale)
