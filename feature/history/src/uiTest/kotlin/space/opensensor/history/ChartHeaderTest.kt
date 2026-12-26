package space.opensensor.history

import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.getUnclippedBoundsInRoot
import androidx.compose.ui.test.hasText
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertTrue

/** The unit and the coverage of a chart never read as one number, as in "\u00B5g/m\u00B32 % covered". */
@OptIn(ExperimentalTestApi::class)
class ChartHeaderTest {
    @Test
    fun theCoverageStandsApartFromTheUnitAndLeavesTheLabelItsSize() = renderTests {
        for (scale in listOf(1f, 1.5f, 2f)) {
            render {
                setContent {
                    CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = scale)) {
                        MaterialTheme { Box(Modifier.width(320.dp)) { ChartHeader("PM2.5 mass concentration", UNIT, COVERED) } }
                    }
                }
                awaitContent()
                val unit = onNode(hasText(UNIT), useUnmergedTree = true).getUnclippedBoundsInRoot()
                val covered = onNode(hasText(COVERED), useUnmergedTree = true).getUnclippedBoundsInRoot()
                assertTrue(covered.top >= unit.bottom || covered.left - unit.right >= 8.dp, "at $scale the unit ends at ${unit.right}, the coverage starts at ${covered.left}")
                val layouts = mutableListOf<TextLayoutResult>()
                onNode(hasText("PM2.5", substring = true), useUnmergedTree = true).fetchSemanticsNode().config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
                val size = layouts.single().layoutInput.style.fontSize.value * scale
                assertTrue(size >= 10f, "at $scale the label shrinks to $size dp")
            }
        }
    }

    private companion object {
        const val UNIT = "\u00B5g/m\u00B3"
        const val COVERED = "2 % covered"
    }
}
