package space.opensensor.uitest

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasAnyAncestor
import androidx.compose.ui.test.isSelectable
import androidx.compose.ui.text.TextLayoutResult
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tick of a selected segment (18 dp) and the gap to its label (8 dp), in dp. */
private const val TICK = 26

/** What stays free at either end of a segment, in dp. Neighbours share a border, so a label at the edge is cut. */
private const val MARGIN = 3

/**
 * Every segment on screen shows its whole label on one line, and the selected one its tick on the left
 * of it, where Material draws it in Arabic too. All segments are equally tall with the label in the middle. Bounds are read before clipping, since a segment cuts off what runs past its edge.
 */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.assertSegmentsShowTheirLabels(count: Int, where: String) {
    val segments = onAllNodes(isSelectable()).fetchSemanticsNodes().associateBy { it.words() }
    val labels = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(isSelectable()), useUnmergedTree = true).fetchSemanticsNodes()
    assertEquals(count, segments.size, "$where has the segments ${segments.keys}")
    assertEquals(count, labels.size, "$where has the labels ${labels.map { it.words() }}")
    assertEquals(1, segments.values.map { it.size.height }.distinct().size, "$where has segments of the heights ${segments.values.map { it.size.height }}")
    val problems = labels.mapNotNull { label ->
        val segment = segments.getValue(label.words())
        val left = label.positionInRoot.x - segment.positionInRoot.x
        val right = segment.size.width - left - label.size.width
        val density = label.layoutInfo.density.density
        val tick = if (segment.config.getOrNull(SemanticsProperties.Selected) == true) TICK * density else 0f
        val layouts = mutableListOf<TextLayoutResult>()
        label.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.first()
        val above = label.positionInRoot.y - segment.positionInRoot.y
        val below = segment.size.height - above - label.size.height
        val centred = abs(above - below) <= 2 * density
        val fits = centred && left - tick >= MARGIN * density && right >= MARGIN * density && layout.lineCount == 1 && !layout.isLineEllipsized(0)
        if (fits) null else "'${label.words()}' has $left px left and $right px right, $above px above and $below px below, the tick needs $tick, ${layout.lineCount} lines"
    }
    assertTrue(problems.isEmpty(), "$where\n${problems.joinToString("\n")}")
}

private fun SemanticsNode.words(): String = config[SemanticsProperties.Text].joinToString()
