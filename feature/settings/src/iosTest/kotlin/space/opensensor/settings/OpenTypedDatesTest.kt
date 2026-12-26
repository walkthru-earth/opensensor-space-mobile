package space.opensensor.settings

import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The typed dates while their fields are open. */
@OptIn(ExperimentalTestApi::class)
class OpenTypedDatesTest {
    /** Android keeps its activity through a language change, so typed dates move to the new order and stay. */
    @Test
    fun typedDatesFollowTheLanguage() = runComposeUiTest {
        var format by mutableStateOf(TypedDateFormat.of("M/d/yy"))
        lateinit var draft: DateRangeDraft
        setContent {
            val state = rememberLatinDateRangePickerState(startMillis = null, endMillis = null)
            draft = rememberDateRangeDraft(state, format, typing = true)
        }
        waitForIdle()
        runOnIdle {
            draft.start = "12012026"
            draft.end = "12052026"
        }
        format = TypedDateFormat.of("d/M/y")
        waitForIdle()
        assertEquals(listOf("01122026", "05122026"), listOf(draft.start, draft.end))
        // Half a date has no order to move to.
        runOnIdle { draft.end = "0612" }
        format = TypedDateFormat.of("yyyy-MM-dd")
        waitForIdle()
        assertEquals(listOf("20261201", ""), listOf(draft.start, draft.end))
    }
}
