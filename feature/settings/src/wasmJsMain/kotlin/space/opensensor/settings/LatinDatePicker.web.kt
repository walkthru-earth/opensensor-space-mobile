@file:OptIn(ExperimentalWasmJsInterop::class)

package space.opensensor.settings

import androidx.compose.material3.CalendarLocale
import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.SelectableDates
import androidx.compose.runtime.Composable
import androidx.compose.ui.text.intl.Locale
import space.opensensor.designsystem.appLocale
import space.opensensor.units.latinDigits

@Composable
internal actual fun latinPickerStates(yearRange: IntRange, selectableDates: SelectableDates): PickerStateFactory {
    val locale = withLatinDigits(appLocale())
    return { start, end, month, mode -> DateRangePickerState(locale, start, end, month, yearRange, mode, selectableDates) }
}

/** The language, script and region of [locale] with the Unicode extension for Latin digits. */
internal fun withLatinDigits(locale: Locale): Locale = Locale(latinDigitsTag(locale.toLanguageTag()))

private fun latinDigitsTag(tag: String): String = js("new Intl.Locale(tag, { numberingSystem: 'latn' }).toString()")

internal actual fun latinDatePickerFormatter(): DatePickerFormatter = object : DatePickerFormatter {
    private val material = DatePickerDefaults.dateFormatter()

    override fun formatMonthYear(monthMillis: Long?, locale: CalendarLocale): String? = material.formatMonthYear(monthMillis, locale)?.let(::latinDigits)

    override fun formatDate(dateMillis: Long?, locale: CalendarLocale, forContentDescription: Boolean): String? =
        material.formatDate(dateMillis, locale, forContentDescription)?.let(::latinDigits)
}

internal actual fun DateRangePickerState.dateText(formatter: DatePickerFormatter, millis: Long?, spoken: Boolean): String? =
    formatter.formatDate(millis, locale, forContentDescription = spoken)

@Composable
internal actual fun localDatePattern(): String = shortDatePattern(appLocale().toLanguageTag())

/** The short date of the browser's `Intl` as a pattern such as `dd/MM/y`. `Intl` gives the parts of a date and no pattern. */
internal fun shortDatePattern(languageTag: String): String = js(
    """new Intl.DateTimeFormat(languageTag, { dateStyle: 'short', calendar: 'gregory', numberingSystem: 'latn' }).formatToParts(new Date(0))
        .map(part => ({ day: 'dd', month: 'MM', year: 'y', literal: part.value }[part.type] ?? '')).join('')""",
)
