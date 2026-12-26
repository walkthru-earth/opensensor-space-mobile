package space.opensensor.designsystem

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A range that needs two lines breaks beside the word between its dates, never inside a date. */
@OptIn(ExperimentalTestApi::class)
class RangeBreakTest {
    @Test
    fun aWrappedRangeKeepsEachDateWhole() = renderTests {
        render {
            setContent {
                CompositionLocalProvider(LocalDensity provides Density(LocalDensity.current.density, fontScale = 2f)) {
                    MaterialTheme {
                        Column {
                            for (width in 160..400 step 20) {
                                BodyText(rangeText("15 Sep 2026", "16 Sep 2026"), Modifier.width(width.dp), style = MaterialTheme.typography.titleMedium, heading = true)
                            }
                        }
                    }
                }
            }
            awaitContent()
            val lines = onAllNodes(HAS_TEXT).fetchSemanticsNodes().map { node ->
                val out = mutableListOf<TextLayoutResult>()
                node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(out)
                val text = out.single().layoutInput.text.text
                (0 until out.single().lineCount).map { text.substring(out.single().getLineStart(it), out.single().getLineEnd(it)).replace('\u00A0', ' ').replace("\u2068", "").replace("\u2069", "").trim() }
            }
            assertTrue(lines.any { it.size > 1 }, "no width wraps the range")
            val whole = setOf("15 Sep 2026", "15 Sep 2026 to", "to", "to 16 Sep 2026", "16 Sep 2026", "15 Sep 2026 to 16 Sep 2026")
            assertEquals(emptyList(), lines.filterNot { whole.containsAll(it) })
        }
    }

    private companion object {
        val HAS_TEXT = SemanticsMatcher.keyIsDefined(SemanticsProperties.Text)
    }
}
