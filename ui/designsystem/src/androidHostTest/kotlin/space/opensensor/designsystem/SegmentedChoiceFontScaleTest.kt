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
 * 20 sp grows less than its 14 sp words. A label with room keeps the size the person chose, and the row grows with it.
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

    private class Label(val text: String, val size: Float, val oneLine: Boolean, val segmentHeight: Int, val room: Float)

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
            // The layout reports the size the text asked for, so the drawn size is read from its line, 20 to 14.
            val size = (layout.getLineBottom(0) - layout.getLineTop(0)) * 14 / 20
            with(shown.density) {
                Label(
                    text = node.words(),
                    size = size,
                    oneLine = layout.lineCount == 1 && !layout.isLineEllipsized(0),
                    segmentHeight = segment.size.height,
                    room = segment.size.width - (if (ticked) 26.dp else 0.dp).toPx() - 10.dp.toPx() - layout.multiParagraph.intrinsics.maxIntrinsicWidth * (14.sp.toPx() / size),
                )
            }
        }
    }

    private fun SemanticsNode.words() = config[SemanticsProperties.Text].joinToString()

    @Test
    fun aLabelWithRoomKeepsItsSizeAndTheRowGrowsWithIt() {
        activity.setContent {
            val shown = case ?: return@setContent
            CompositionLocalProvider(LocalDensity provides shown.density, LocalLayoutDirection provides shown.direction) {
                OpenSensorTheme { SegmentedChoice(shown.words, shown.selected, onSelect = {}, modifier = Modifier.width(shown.width.dp)) { it } }
            }
        }
        val problems = mutableListOf<String>()
        var heightAtOne = 0
        for (scale in listOf(1f, 1.15f, 1.3f, 1.5f, 1.8f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val density = Density(RuntimeEnvironment.getApplication())
            if (scale > 1f) assertTrue(with(density) { 20.sp.toPx() / 14.sp.toPx() } < 20f / 14 - 0.01f, "the table at $scale is linear")
            for ((direction, choices) in rows) {
                for (words in choices) {
                    for (width in listOf(236, 276, 700)) {
                        for (selected in words) {
                            val where = "$selected of $words at $width dp and $scale"
                            val labels = labels(Case(words, selected, width, direction, density))
                            assertEquals(words.toSet(), labels.map { it.text }.toSet(), where)
                            val full = with(density) { 14.sp.toPx() }
                            for (label in labels) {
                                if (!label.oneLine) problems += "$where, '${label.text}' is not whole on one line"
                                if (label.room >= 0 && abs(label.size - full) > 1f) problems += "$where, '${label.text}' has ${label.size} px of $full px with ${label.room} px to spare"
                                if (width == 700) assertTrue(label.room >= 0, "$where has no room, so the test shows nothing")
                            }
                            if (labels.map { it.segmentHeight }.distinct().size != 1) problems += "$where has the heights ${labels.map { it.segmentHeight }}"
                            val needed = with(density) { full * 20 / 14 + 16.dp.toPx() }
                            if (labels.first().segmentHeight < needed - 1) problems += "$where is ${labels.first().segmentHeight} px high and needs $needed"
                            if (scale == 1f) heightAtOne = labels.first().segmentHeight
                            if (scale == 2f) assertTrue(labels.first().segmentHeight > heightAtOne, "$where did not grow")
                        }
                    }
                }
            }
        }
        assertTrue(problems.isEmpty(), "${problems.size} problems\n${problems.sortedBy { "to spare" !in it }.take(12).joinToString("\n")}")
    }
}
