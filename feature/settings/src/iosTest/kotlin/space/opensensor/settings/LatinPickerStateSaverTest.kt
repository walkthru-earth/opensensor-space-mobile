package space.opensensor.settings

import androidx.compose.material3.DateRangePickerState
import androidx.compose.material3.DisplayMode
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.saveable.LocalSaveableStateRegistry
import androidx.compose.runtime.saveable.SaveableStateRegistry
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotSame

/** The picker comes back as it was after Android recreates the screen, for a rotation or a new language. */
@OptIn(ExperimentalTestApi::class)
class LatinPickerStateSaverTest {
    /** [change]s a picker, then drops it and brings it back from the saved state. */
    private fun restored(change: (DateRangePickerState) -> Unit): DateRangePickerState {
        lateinit var before: DateRangePickerState
        lateinit var state: DateRangePickerState
        runComposeUiTest {
            var registry by mutableStateOf<SaveableStateRegistry?>(SaveableStateRegistry(null) { true })
            setContent {
                registry?.let {
                    CompositionLocalProvider(LocalSaveableStateRegistry provides it) {
                        MaterialTheme { state = rememberLatinDateRangePickerState(startMillis = FIRST * DAY_MS, endMillis = null) }
                    }
                }
            }
            waitForIdle()
            before = state
            runOnIdle { change(state) }
            val saved = runOnIdle { registry!!.performSave() }
            registry = null
            waitForIdle()
            registry = SaveableStateRegistry(saved) { true }
            waitForIdle()
        }
        assertNotSame(before, state, "a new state after the restore")
        return state
    }

    @Test
    fun theInputModeTheDatesAndTheMonthComeBack() {
        val month = epochDayOf(2026, 3, 1)!! * DAY_MS
        for (mode in listOf(DisplayMode.Input, DisplayMode.Picker)) {
            val state = restored {
                it.setSelection((FIRST + 1) * DAY_MS, (FIRST + 4) * DAY_MS)
                // Material moves the month to the start date with every new mode, so the month comes last.
                it.displayMode = mode
                it.displayedMonthMillis = month
            }
            assertEquals(mode, state.displayMode)
            assertEquals(FIRST + 1, state.selectedStartDateMillis?.div(DAY_MS))
            assertEquals(FIRST + 4, state.selectedEndDateMillis?.div(DAY_MS))
            assertEquals(month, state.displayedMonthMillis)
        }
    }

    private companion object {
        /** 24 December 2025. */
        const val FIRST = 20_446L
    }
}
