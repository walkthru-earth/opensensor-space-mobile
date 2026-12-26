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
import androidx.compose.ui.unit.LayoutDirection
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The tick of a selected segment (16 dp) and the gap to its label (4 dp), in dp. */
private const val TICK = 20

/** What stays free at either end of a segment, in dp. Neighbours share a border, so a label at the edge is cut. */
private const val MARGIN = 3

/**
 * Every segment on screen shows its whole label on one line, and the selected one has room for its tick beside
 * it, in a row and in a column. The segments of one choice are equally tall, in a row or a column, with the label in the middle. Bounds are read before clipping, since a segment cuts off what runs past its edge.
 */
@OptIn(ExperimentalTestApi::class)
fun ComposeUiTest.assertSegmentsShowTheirLabels(count: Int, where: String) {
    val segments = onAllNodes(isSelectable()).fetchSemanticsNodes().associateBy { it.words() }
    val labels = onAllNodes(SemanticsMatcher.keyIsDefined(SemanticsActions.GetTextLayoutResult) and hasAnyAncestor(isSelectable()), useUnmergedTree = true).fetchSemanticsNodes()
    assertEquals(count, segments.size, "$where has the segments ${segments.keys}")
    assertEquals(count, labels.size, "$where has the labels ${labels.map { it.words() }}")
    for (choice in segments.values.groupBy { it.parent?.id }.values) {
        assertEquals(1, choice.map { it.size.height }.distinct().size, "$where has segments of the heights ${choice.map { "${it.words()} ${it.size.height}" }}")
        val across = choice.map { it.positionInRoot.x }.distinct().size
        assertTrue(across == choice.size || across == 1, "$where has ${choice.map { it.words() }} in neither a row nor a column")
    }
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
        // The tick is where the words start.
        val tickRight = label.layoutInfo.layoutDirection == LayoutDirection.Rtl
        val free = if (tickRight) minOf(left, right - tick) else minOf(left - tick, right.toFloat())
        val fits = centred && free >= MARGIN * density && layout.lineCount == 1 && !layout.isLineEllipsized(0)
        if (fits) null else "'${label.words()}' has $left px left and $right px right, $above px above and $below px below, the tick needs $tick, ${layout.lineCount} lines"
    }
    assertTrue(problems.isEmpty(), "$where\n${problems.joinToString("\n")}")
}

private fun SemanticsNode.words(): String = config[SemanticsProperties.Text].joinToString()
