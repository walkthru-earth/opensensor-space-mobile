package space.opensensor.designsystem

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.LocalTextStyle
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.IntrinsicMeasurable
import androidx.compose.ui.layout.IntrinsicMeasureScope
import androidx.compose.ui.layout.LayoutModifier
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset
import kotlin.math.ceil

/** The gap Material leaves between the tick and the label. */
private val TickGap = 8.dp

/**
 * The least space between a label and the edge of its segment. Material's own 12 dp would shrink
 * "Automatic" on a 360 dp phone. A label with room to spare is centred, so this does not move it.
 */
private val SegmentPadding = 4.dp

/**
 * One choice out of a few short words, in a row of equal segments. Signal blue and a tick mark the
 * selected one, and a label shrinks to fit its segment ([FitText]).
 */
@Composable
fun <T> SegmentedChoice(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: @Composable (T) -> String,
) {
    SingleChoiceSegmentedButtonRow(modifier.fillMaxWidth()) {
        options.forEachIndexed { i, option ->
            SegmentedButton(
                selected = option == selected,
                onClick = { onSelect(option) },
                enabled = enabled,
                shape = FloatingControl.segmentShape(i, options.size),
                colors = FloatingControl.segmentedColors(),
                contentPadding = PaddingValues(
                    start = SegmentPadding,
                    top = SegmentedButtonDefaults.ContentPadding.calculateTopPadding(),
                    end = SegmentPadding,
                    bottom = SegmentedButtonDefaults.ContentPadding.calculateBottomPadding(),
                ),
                label = {
                    FitText(label(option), SegmentLabel(ticked = option == selected, linePx = LocalTextStyle.current.linePx(LocalDensity.current)))
                },
            )
        }
    }
}

/**
 * One line of this style as [FitText] draws it, where the line follows the font size. Android scales a large
 * sp less than a small one, so the line height read as sp would be too low for the words, which then shrink.
 */
private fun TextStyle.linePx(density: Density): Int =
    ceil(with(density) { fontSize.toPx() } * lineHeight.value / fontSize.value).toInt()

/**
 * What Material's segment gets wrong for a label that has to shrink.
 *
 * - It measures the label as if it had the whole segment and then puts the tick in front, so a label
 *   that only just fits would run past the edge and be cut. This leaves room for the tick.
 * - It asks how tall the label is before the label shrinks, and a word too wide for its segment answers
 *   with two lines. That segment would stand taller than the others. This answers with one line of the
 *   text size the person chose.
 */
private data class SegmentLabel(val ticked: Boolean, val linePx: Int) : LayoutModifier {
    override fun MeasureScope.measure(measurable: Measurable, constraints: Constraints): MeasureResult {
        val tick = if (ticked) (SegmentedButtonDefaults.IconSize + TickGap).roundToPx() else 0
        val placeable = measurable.measure(constraints.copy(minHeight = 0).offset(horizontal = -tick))
        return layout(placeable.width, placeable.height) { placeable.place(0, 0) }
    }

    override fun IntrinsicMeasureScope.minIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = linePx

    override fun IntrinsicMeasureScope.maxIntrinsicHeight(measurable: IntrinsicMeasurable, width: Int): Int = linePx
}
