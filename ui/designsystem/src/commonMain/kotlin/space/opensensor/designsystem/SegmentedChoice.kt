package space.opensensor.designsystem

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.IntrinsicSize
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.fillMaxHeight
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.selection.selectable
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.Text
import androidx.compose.material3.VerticalDivider
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.text.TextStyle
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.unit.dp

/** The tick of the selected option and its gap to the label, tighter than Material's so three words fit a 360 dp phone. */
private val TickSize = 16.dp
private val TickGap = 4.dp

private val BorderWidth = 1.dp
private val RowHeight = 40.dp

/** The least space between a label, or its tick, and the edge of its segment. */
private val SegmentPadding = 4.dp

/**
 * How far the labels of a row may shrink, as a fraction of the size the person chose. They also stay above
 * [FitTextLimits.FloorFraction] of their size at font scale 1.0. Below either, the options stack.
 */
private const val ROW_FRACTION = 0.75f

/**
 * One choice out of a few short words. Signal blue and a tick mark the selected one.
 *
 * The options are a row of equal segments, or a column with the same outline when the row would make the
 * words too small to read. All labels share one size, the one the person chose whenever it fits. Every
 * label has room for the tick, so a selection never resizes a label or a segment. The tick and its label
 * stand in the middle together, so a selected label moves over by half of the tick.
 */
@Composable
fun <T> SegmentedChoice(
    options: List<T>,
    selected: T,
    onSelect: (T) -> Unit,
    modifier: Modifier = Modifier,
    enabled: Boolean = true,
    label: @Composable (T) -> String,
) = BoxWithConstraints(modifier.fillMaxWidth()) {
    val labels = options.map { label(it) }
    val style = MaterialTheme.typography.labelLarge.wordSafe(heading = true)
    val oneScale = MaterialTheme.typography.oneScaleSize(style)
    val measurer = rememberTextMeasurer()
    val density = LocalDensity.current
    val width = maxWidth
    val (inRow, sized) = remember(measurer, density, labels, style, oneScale, width) {
        with(density) {
            val widest = labels.maxOfOrNull { measurer.measure(it, style, softWrap = false, maxLines = 1).size.width } ?: 0
            val chosen = style.fontSize.toPx()

            // The part of the chosen size that fits a segment of this many. One px less, for what rounding takes.
            fun fraction(columns: Int): Float {
                val room = (width / columns - BorderWidth * 2 - TickSize - TickGap - SegmentPadding * 2).toPx() - 1
                return (room / widest.coerceAtLeast(1)).coerceIn(0.01f, 1f)
            }
            val row = fraction(options.size.coerceAtLeast(1))
            val readable = maxOf(ROW_FRACTION, minOf(oneScale.value.dp.toPx() / chosen, 1f) * FitTextLimits.FloorFraction)
            (row >= readable) to style.copy(fontSize = (chosen * if (row >= readable) row else fraction(1)).toSp())
        }
    }
    val colors = FloatingControl.segmentedColors()
    val line = if (enabled) colors.activeBorderColor else colors.disabledActiveBorderColor
    val outline = Modifier
        .fillMaxWidth()
        .clip(FloatingControl.SmallShape)
        .border(BorderWidth, line, FloatingControl.SmallShape)
        .selectableGroup()

    @Composable
    fun Option(i: Int, modifier: Modifier) =
        Segment(labels[i], sized, options[i] == selected, enabled, colors, onClick = { onSelect(options[i]) }, modifier)

    if (inRow) {
        // The row is 40 dp tall at the usual text size, inside a 48 dp touch target.
        Row(Modifier.minimumInteractiveComponentSize().then(outline).height(IntrinsicSize.Min)) {
            for (i in options.indices) {
                if (i > 0) VerticalDivider(thickness = BorderWidth, color = line)
                Option(i, Modifier.weight(1f).fillMaxHeight().heightIn(min = RowHeight))
            }
        }
    } else {
        Column(outline) {
            for (i in options.indices) {
                if (i > 0) HorizontalDivider(thickness = BorderWidth, color = line)
                Option(i, Modifier.fillMaxWidth().heightIn(min = MinTouchTarget))
            }
        }
    }
}

/** One option, with the tick where the words start and both in the middle. */
@Composable
private fun Segment(text: String, style: TextStyle, active: Boolean, enabled: Boolean, colors: SegmentedButtonColors, onClick: () -> Unit, modifier: Modifier) {
    val container = when {
        active && enabled -> colors.activeContainerColor
        active -> colors.disabledActiveContainerColor
        enabled -> colors.inactiveContainerColor
        else -> colors.disabledInactiveContainerColor
    }
    val content = when {
        active && enabled -> colors.activeContentColor
        active -> colors.disabledActiveContentColor
        enabled -> colors.inactiveContentColor
        else -> colors.disabledInactiveContentColor
    }
    Row(
        modifier
            .background(container)
            .selectable(active, enabled = enabled, role = Role.RadioButton, onClick = onClick)
            .padding(horizontal = SegmentPadding, vertical = 8.dp),
        horizontalArrangement = Arrangement.spacedBy(TickGap, Alignment.CenterHorizontally),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        if (active) Icon(AppIcons.Check, contentDescription = null, Modifier.size(TickSize), tint = content)
        Text(text, color = content, style = style, maxLines = 1, softWrap = false)
    }
}
