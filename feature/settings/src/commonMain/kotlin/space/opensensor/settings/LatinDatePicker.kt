package space.opensensor.settings

import androidx.compose.material3.DatePickerDefaults
import androidx.compose.material3.DatePickerFormatter
import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.SelectableDates
import androidx.compose.runtime.Composable
import androidx.compose.runtime.saveable.listSaver
import androidx.compose.runtime.saveable.rememberSaveable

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

/** Material's `rememberDateRangePickerState` with Latin digits. Material does not let a caller pass a locale there. */
@Composable
internal fun rememberLatinDateRangePickerState(
    startMillis: Long?,
    endMillis: Long?,
    displayedMonthMillis: Long? = startMillis,
    yearRange: IntRange = DatePickerDefaults.YearRange,
    selectableDates: SelectableDates = DatePickerDefaults.AllDates,
): DateRangePickerState {
    val state = latinPickerStates(yearRange, selectableDates)
    val saver = listSaver<DateRangePickerState, Any?>(
        save = { listOf(it.selectedStartDateMillis, it.selectedEndDateMillis, it.displayedMonthMillis, it.displayMode == DisplayMode.Input) },
        restore = { state(it[0] as Long?, it[1] as Long?, it[2] as Long?, if (it[3] == true) DisplayMode.Input else DisplayMode.Picker) },
    )
    return rememberSaveable(saver = saver) { state(startMillis, endMillis, displayedMonthMillis, DisplayMode.Picker) }
}
