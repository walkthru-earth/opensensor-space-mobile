package space.opensensor.settings

import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.SelectableDates
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable
import space.opensensor.designsystem.appLocale

/** Makes a picker state from the start, end and displayed month in UTC milliseconds and the mode. */
internal typealias PickerStateFactory = (Long?, Long?, Long?, DisplayMode) -> DateRangePickerState

/**
 * Picker states in the app's calendar locale with Latin digits, so the days and the typed date match every
 * other number. Material's locale type has no common metadata, so each platform names it.
 */
@Composable
internal expect fun latinPickerStates(yearRange: IntRange, selectableDates: SelectableDates): PickerStateFactory

/**
 * The picker's headline, months and spoken dates with Latin digits. Material formats them with the
 * phone's own locale, so the digits are corrected after it.
 */
internal expect fun latinDatePickerFormatter(): DatePickerFormatter

/** [millis] by [formatter] in the locale of this state, [spoken] for a screen reader, or null without a date. */
internal expect fun DateRangePickerState.dateText(formatter: DatePickerFormatter, millis: Long?, spoken: Boolean): String?

/** The picker state shown now, replaced by a copy in the new language when the app's language changes under it. */
private class HeldPickerState(var state: DateRangePickerState, var language: String)

/**
 * Material's `rememberDateRangePickerState` with Latin digits. Material does not let a caller pass a locale
 * there, and a state never changes its own.
 */
@Composable
internal fun rememberLatinDateRangePickerState(
    startMillis: Long?,
    endMillis: Long?,
    displayedMonthMillis: Long? = startMillis,
    yearRange: IntRange = DatePickerDefaults.YearRange,
    selectableDates: SelectableDates = DatePickerDefaults.AllDates,
): DateRangePickerState {
    val state = latinPickerStates(yearRange, selectableDates)
    val language = appLocale().toLanguageTag()
    val saver = listSaver<HeldPickerState, Any?>(
        save = { held -> held.state.let { listOf(it.selectedStartDateMillis, it.selectedEndDateMillis, it.displayedMonthMillis, it.displayMode == DisplayMode.Input) } },
        restore = { HeldPickerState(state(it[0] as Long?, it[1] as Long?, it[2] as Long?, if (it[3] == true) DisplayMode.Input else DisplayMode.Picker), language) },
    )
    val held = rememberSaveable(saver = saver) { HeldPickerState(state(startMillis, endMillis, displayedMonthMillis, DisplayMode.Picker), language) }
    return remember(held, language) {
        if (held.language != language) {
            held.state = held.state.let { state(it.selectedStartDateMillis, it.selectedEndDateMillis, it.displayedMonthMillis, it.displayMode) }
            held.language = language
        }
        held.state
    }
}
