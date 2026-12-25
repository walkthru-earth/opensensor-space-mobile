package space.opensensor.designsystem

import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.material3.SegmentedButton
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SingleChoiceSegmentedButtonRow
import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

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
                label = { FitText(label(option), if (option == selected) Modifier.besideTheTick() else Modifier) },
            )
        }
    }
}

/**
 * Leaves room for the tick. Material measures the label as if it had the whole segment and then puts
 * the tick in front, so a label that only just fits would run past the edge and be cut.
 */
private fun Modifier.besideTheTick(): Modifier = layout { measurable, constraints ->
    val placeable = measurable.measure(constraints.offset(horizontal = -(SegmentedButtonDefaults.IconSize + TickGap).roundToPx()))
    layout(placeable.width, placeable.height) { placeable.place(0, 0) }
}
