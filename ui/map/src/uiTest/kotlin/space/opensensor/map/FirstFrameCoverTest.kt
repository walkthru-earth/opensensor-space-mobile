package space.opensensor.map

import androidx.compose.foundation.clickable
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.size
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.click
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.performTouchInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlin.test.Test
import kotlin.test.assertEquals

/** The cover of a map with no frame yet. Rendered headless on the iOS simulator and in Chrome. */
@OptIn(ExperimentalTestApi::class)
class FirstFrameCoverTest {
    private val shown = MutableSharedFlow<Any>(extraBufferCapacity = 8)

    @Test
    fun itStaysUntilTheFirstFrameShowsAndComesBackForANewMap() = runComposeUiTest {
        var map by mutableStateOf("a")
        setContent { FirstFrameCover(map, shown, Color.Gray, failed = false) }
        waitForIdle()
        onNodeWithTag(FIRST_FRAME_COVER).assertExists()
        shown.tryEmit(1)
        waitForIdle()
        onNodeWithTag(FIRST_FRAME_COVER).assertDoesNotExist()
        map = "b"
        waitForIdle()
        onNodeWithTag(FIRST_FRAME_COVER).assertExists()
    }

    @Test
    fun aFailedStyleHasNoCoverAndANewOneIsCoveredAgain() = runComposeUiTest {
        var failed by mutableStateOf(false)
        setContent { FirstFrameCover("a", shown, Color.Gray, failed) }
        onNodeWithTag(FIRST_FRAME_COVER).assertExists()
        failed = true
        waitForIdle()
        onNodeWithTag(FIRST_FRAME_COVER).assertDoesNotExist()
        failed = false
        waitForIdle()
        onNodeWithTag(FIRST_FRAME_COVER).assertExists()
    }

    @Test
    fun touchesReachTheMapUnderIt() = runComposeUiTest {
        var taps = 0
        setContent {
            Box(Modifier.size(100.dp).clickable { taps++ }) { FirstFrameCover("a", shown, Color.Gray, failed = false) }
        }
        onNodeWithTag(FIRST_FRAME_COVER, useUnmergedTree = true).performTouchInput { click() }
        waitForIdle()
        assertEquals(1, taps)
    }
}
