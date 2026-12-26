package space.opensensor.settings

import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import platform.Foundation.languageCode
import kotlin.test.Test
import kotlin.test.assertEquals

/** The language of the date picker while it is open. */
@OptIn(ExperimentalTestApi::class)
class OpenCalendarLanguageTest {
    /** Android keeps its activity through a language change, so an open calendar takes the new language with its range kept. */
    @Test
    fun anOpenCalendarFollowsTheLanguage() = onPhoneIn("en-US") {
        runComposeUiTest {
            // A new year range composes the picker again, as a new configuration does on Android.
            var lastYear by mutableStateOf(2100)
            lateinit var state: DateRangePickerState
            setContent {
                MaterialTheme { state = rememberLatinDateRangePickerState(startMillis = DAY * DAY_MS, endMillis = null, yearRange = 2000..lastYear) }
            }
            waitForIdle()
            assertEquals("en", state.locale.languageCode)
            val month = epochDayOf(2026, 3, 1)!! * DAY_MS
            runOnIdle {
                state.setSelection((DAY + 1) * DAY_MS, (DAY + 4) * DAY_MS)
                state.displayedMonthMillis = month
            }
            onPhoneIn("ar-EG") {
                lastYear = 2101
                waitForIdle()
            }
            assertEquals("ar", state.locale.languageCode)
            assertEquals(listOf((DAY + 1) * DAY_MS, (DAY + 4) * DAY_MS, month), listOf(state.selectedStartDateMillis, state.selectedEndDateMillis, state.displayedMonthMillis))
        }
    }

    private companion object {
        /** 24 December 2025. */
        const val DAY = 20_446L
    }
}
