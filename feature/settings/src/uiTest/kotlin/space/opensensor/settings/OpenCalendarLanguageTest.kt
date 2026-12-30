package space.opensensor.settings

import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertContains
import kotlin.test.assertEquals

/** The language of the date picker while it is open. */
@OptIn(ExperimentalTestApi::class)
class OpenCalendarLanguageTest {
    private fun DateRangePickerState.december() = dateText(latinDatePickerFormatter(), DAY * DAY_MS, spoken = true).orEmpty()

    /** Android keeps its activity through a language change, so an open calendar takes the new language with its range kept. */
    @Test
    fun anOpenCalendarFollowsTheLanguage() = renderTests {
        inLanguage("en-US") {
            render {
                // A new year range composes the picker again, as a new configuration does on Android.
                var lastYear by mutableStateOf(2100)
                lateinit var state: DateRangePickerState
                setContent {
                    MaterialTheme { state = rememberLatinDateRangePickerState(startMillis = DAY * DAY_MS, endMillis = null, yearRange = 2000..lastYear) }
                }
                awaitContent()
                assertContains(state.december(), "December")
                val month = epochDayOf(2026, 3, 1)!! * DAY_MS
                runOnIdle {
                    state.setSelection((DAY + 1) * DAY_MS, (DAY + 4) * DAY_MS)
                    state.displayedMonthMillis = month
                }
                inLanguage("ar-EG") {
                    lastYear = 2101
                    awaitContent()
                }
                assertContains(state.december(), "ديسمبر")
                assertEquals(listOf((DAY + 1) * DAY_MS, (DAY + 4) * DAY_MS, month), listOf(state.selectedStartDateMillis, state.selectedEndDateMillis, state.displayedMonthMillis))
            }
        }
    }

    private companion object {
        /** 24 December 2025. */
        const val DAY = 20_446L
    }
}
