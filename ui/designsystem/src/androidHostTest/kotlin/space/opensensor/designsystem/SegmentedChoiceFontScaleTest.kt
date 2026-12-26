package space.opensensor.designsystem

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.width
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.runtime.snapshots.Snapshot
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.sp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.math.abs
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * The segmented rows under the real non-linear font scale tables of Android 14 and later, where a line of
 * 20 sp grows less than its 14 sp words. The words keep the size the person chose while
 * there is room, share one size otherwise, and stack before they get hard to read.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [35], qualifiers = "w800dp-h800dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SegmentedChoiceFontScaleTest {
    /** Settings detail level and units, the History range and the mobility of Device settings. */
    private val rows = mapOf(
        LayoutDirection.Ltr to listOf(
            listOf("Simple", "Detailed", "Developer"),
            listOf("Automatic", "Metric", "Imperial"),
            listOf("Day", "Week", "Month", "Year"),
            listOf("Fixed", "Moving"),
        ),
        LayoutDirection.Rtl to listOf(
            listOf("بسيط", "مفصّل", "للمطوّرين"),
            listOf("تلقائي", "مترية", "إمبراطورية"),
            listOf("يوم", "أسبوع", "شهر", "سنة"),
            listOf("ثابت", "متنقل"),
        ),
    )

    private data class Case(val words: List<String>, val selected: String, val width: Int, val direction: LayoutDirection, val density: Density)

    /** [need] is how wide the segment has to be for this label and a tick in the full size, in px. */
    private class Label(val text: String, val size: Float, val oneLine: Boolean, val segment: Rect, val label: Rect, val ticked: Boolean, val need: Float)

    private val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
    private var case by mutableStateOf<Case?>(null)

    private fun settle() {
        Snapshot.sendApplyNotifications()
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
    }

    private fun roots(view: View): List<RootForTest> =
        listOfNotNull(view as? RootForTest) + if (view is ViewGroup) (0 until view.childCount).flatMap { roots(view.getChildAt(it)) } else emptyList()

    private fun labels(shown: Case): List<Label> {
        case = shown
        settle()
        val nodes = roots(activity.window.decorView).single().semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
        return nodes.filter { SemanticsActions.GetTextLayoutResult in it.config }.map { node ->
            val layout = mutableListOf<TextLayoutResult>().also { node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(it) }.first()
            val segment = generateSequence(node.parent) { it.parent }.first { SemanticsProperties.Selected in it.config }
            val ticked = segment.config.getOrNull(SemanticsProperties.Selected) == true
            with(shown.density) {
                val size = layout.layoutInput.style.fontSize.toPx()
                Label(
                    text = node.words(),
                    size = size,
                    oneLine = layout.lineCount == 1 && !layout.isLineEllipsized(0) && layout.didOverflowHeight.not() && layout.getLineRight(0) - layout.getLineLeft(0) <= node.size.width + 1,
                    segment = segment.boundsUnclipped(),
                    label = node.boundsUnclipped(),
                    ticked = ticked,
                    need = layout.multiParagraph.intrinsics.maxIntrinsicWidth * (14.sp.toPx() / size) + 30.dp.toPx() + 3,
                )
            }
        }
    }

    private fun SemanticsNode.boundsUnclipped() = Rect(positionInRoot, Size(size.width.toFloat(), size.height.toFloat()))

    private fun SemanticsNode.words() = config[SemanticsProperties.Text].joinToString()

    @Test
    fun theLabelsShareOneSizeAndStackBeforeTheyGetHardToRead() {
        activity.setContent {
            val shown = case ?: return@setContent
            CompositionLocalProvider(LocalDensity provides shown.density, LocalLayoutDirection provides shown.direction) {
                OpenSensorTheme { SegmentedChoice(shown.words, shown.selected, onSelect = {}, modifier = Modifier.width(shown.width.dp)) { it } }
            }
        }
        val problems = mutableListOf<String>()
        val drawn = mutableMapOf<String, String>()
        for (scale in listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val density = Density(RuntimeEnvironment.getApplication())
            if (scale > 1f) assertTrue(with(density) { 20.sp.toPx() / 14.sp.toPx() } < 20f / 14 - 0.01f, "the table at $scale is linear")
            for ((direction, choices) in rows) {
                for (words in choices) {
                    for (width in WIDTHS) {
                        val frames = words.map { selected -> labels(Case(words, selected, width, direction, density)) }
                        for ((selected, labels) in words zip frames) problems += problemsOf(labels, words, density).map { "$selected of $words at $width dp and $scale, $it" }
                        val first = frames.first().associate { it.text to it.segment }
                        if (frames.any { frame -> frame.associate { it.text to it.segment } != first }) problems += "$words at $width dp and $scale, a selection moves the segments"
                        val labels = frames.first()
                        drawn["${words.first()} $width $scale"] = "${if (labels.stacked()) "column" else "row"} ${(labels.first().size / with(density) { 14.sp.toPx() } * 100).toInt()} %"
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} problems\n${problems.take(12).joinToString("\n")}")
        // At the usual text size nothing stacks on a 360 dp phone or wider.
        val stackedAtOne = drawn.filter { (case, layout) -> case.endsWith(" 1.0") && !case.contains(" 244 ") && layout.startsWith("column") }
        assertTrue(stackedAtOne.isEmpty(), "$stackedAtOne")
        // The two rows the phone check found shrinking at the largest text now stack in the full size.
        for (row in listOf("Simple", "Automatic")) for (width in listOf(284, 335)) assertEquals("column 100 %", drawn["$row $width 2.0"])
    }

    private fun List<Label>.stacked() = size > 1 && map { it.segment.left }.distinct().size == 1

    private fun problemsOf(labels: List<Label>, words: List<String>, density: Density): List<String> = with(density) {
        val full = 14.sp.toPx()
        val margin = 3.dp.toPx()
        buildList {
            if (labels.map { it.text }.toSet() != words.toSet()) add("shows ${labels.map { it.text }}")
            if (labels.map { it.segment.height }.distinct().size != 1) add("has the heights ${labels.map { it.segment.height }}")
            if (labels.maxOf { it.size } - labels.minOf { it.size } > 0.1f) add("has the sizes ${labels.map { it.size }}")
            val size = labels.first().size
            val stacked = labels.stacked()
            if (stacked && labels.all { it.need * words.size <= labels.first().segment.width }) add("is a column with room for a row")
            if (labels.all { it.need <= it.segment.width } && abs(size - full) > 1f) add("has $size px of $full px with room to spare")
            if (!stacked && size < full * 0.74f) add("shrinks to $size px of $full px")
            for (it in labels) {
                val tick = if (it.ticked) 20.dp.toPx() else 0f
                val free = minOf(it.label.left - it.segment.left, it.segment.right - it.label.right)
                val both = it.segment.width - it.label.width - tick
                if (!it.oneLine) add("'${it.text}' is not whole on one line")
                if (free < margin || both < margin * 2) add("'${it.text}' has $free px at an edge")
                if (abs(it.label.center.y - it.segment.center.y) > 2.dp.toPx()) add("'${it.text}' is not in the middle")
                if (it.segment.height < it.label.height + 15.dp.toPx()) add("'${it.text}' is ${it.label.height} px high in ${it.segment.height}")
            }
        }
    }

    private companion object {
        /** Inside a card and on a page of a 320, a 360 and a 411 dp phone, the last the OnePlus of the phone check, and a tablet. */
        val WIDTHS = listOf(244, 284, 328, 335, 379, 700)
    }
}
