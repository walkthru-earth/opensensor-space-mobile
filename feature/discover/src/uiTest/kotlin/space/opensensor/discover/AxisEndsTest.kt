package space.opensensor.discover

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Each end of a chart's axis has its value under it, so the top never stands under the guideline. */
@OptIn(ExperimentalTestApi::class)
class AxisEndsTest {
    /** A step axis, a neutral one, and one with long values. */
    private val ends = listOf("0" to "37.5", "2.9" to "35.6", "1004.25" to "1013.75")

    @Test
    fun eachValueStandsUnderItsOwnEndOfTheAxis() = renderTests {
        for (direction in LayoutDirection.entries) {
            for (width in listOf(360, 120)) {
                for (fontScale in listOf(1f, 2f, 3.1f)) {
                    for ((low, high) in ends) check(low, high, width, fontScale, direction)
                }
            }
        }
    }

    private suspend fun check(low: String, high: String, width: Int, fontScale: Float, direction: LayoutDirection) = render {
        setContent {
            CompositionLocalProvider(LocalDensity provides Density(1f, fontScale), LocalLayoutDirection provides direction) {
                MaterialTheme { Column(Modifier.width(width.dp).testTag("axis")) { AxisEnds(low, high, offScale = null, color = Color.Black) } }
            }
        }
        awaitContent()
        val case = "$low to $high, $width dp, font $fontScale, $direction"
        val axis = onNodeWithTag("axis").fetchSemanticsNode().boundsInRoot
        val first = onNodeWithText(low).fetchSemanticsNode().boundsInRoot
        val last = onNodeWithText(high).fetchSemanticsNode().boundsInRoot
        // The axis runs left to right in every language.
        assertEquals(axis.left, first.left, 1f, case)
        assertEquals(axis.right, last.right, 1f, case)
        assertTrue(first.right <= last.left, "$case, the values overlap, $first and $last")
    }
}
