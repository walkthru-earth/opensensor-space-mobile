package space.opensensor.map

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.size
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.getBoundsInRoot
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import space.opensensor.designsystem.MinTouchTarget
import space.opensensor.uitest.awaitContent
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Zoom has two named buttons that act on one tap, each at least 48 dp (#116). Rendered headless on
 * the iOS simulator and in a browser.
 */
@OptIn(ExperimentalTestApi::class)
class ZoomControlsSemanticsTest {
    private fun SemanticsNodeInteraction.assertTarget() {
        val b = getBoundsInRoot()
        val (w, h) = (b.right - b.left) to (b.bottom - b.top)
        assertTrue(w >= MinTouchTarget && h >= MinTouchTarget, "target $w x $h is under $MinTouchTarget")
    }

    private fun SemanticsNodeInteraction.role(): Role? = fetchSemanticsNode().config.getOrElseNullable(SemanticsProperties.Role) { null }

    @Test
    fun zoomHasTwoNamedButtonsThatActOnOneTap() = runComposeUiTest {
        var zoomIns = 0
        var zoomOuts = 0
        setContent {
            MaterialTheme {
                ZoomPair(onZoomIn = { zoomIns++ }, onZoomOut = { zoomOuts++ })
            }
        }
        awaitContent()
        val zoomIn = onNodeWithContentDescription("Zoom in")
        val zoomOut = onNodeWithContentDescription("Zoom out")
        for (button in listOf(zoomIn, zoomOut)) {
            assertEquals(Role.Button, button.role())
            button.assertTarget()
        }
        zoomIn.performClick()
        zoomOut.performClick()
        zoomOut.performClick()
        awaitContent()
        assertEquals(1, zoomIns)
        assertEquals(2, zoomOuts)
    }

    /** A phone on its side with an area chosen leaves the map too low for the buttons one over the other. */
    @Test
    fun onALowMapBothZoomButtonsAreWholeUnderTheLocationButton() = runComposeUiTest {
        setContent {
            MaterialTheme {
                Row(Modifier.size(width = 400.dp, height = 130.dp)) {
                    Box(Modifier.weight(1f))
                    PickerControls(controls = { Box(Modifier.size(MinTouchTarget)) }) { ZoomPair(onZoomIn = {}, onZoomOut = {}) }
                }
            }
        }
        awaitContent()
        onNodeWithContentDescription("Zoom in").assertTarget()
        onNodeWithContentDescription("Zoom out").assertTarget()
    }
}
