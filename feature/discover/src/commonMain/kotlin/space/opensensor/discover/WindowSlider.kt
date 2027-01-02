package space.opensensor.discover

import androidx.compose.animation.core.animateDpAsState
import androidx.compose.animation.core.animateFloatAsState
import androidx.compose.animation.core.spring
import androidx.compose.foundation.background
import androidx.compose.foundation.gestures.detectTapGestures
import androidx.compose.foundation.gestures.detectVerticalDragGestures
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.offset
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.wrapContentHeight
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clipToBounds
import androidx.compose.ui.hapticfeedback.HapticFeedbackType
import androidx.compose.ui.input.pointer.pointerInput
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalHapticFeedback
import androidx.compose.ui.semantics.CustomAccessibilityAction
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.customActions
import androidx.compose.ui.semantics.onClick
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.dp
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.FloatingSurface
import space.opensensor.designsystem.LocalReduceMotion
import space.opensensor.designsystem.orSnap
import space.opensensor.publicfeed.FeedWindow
import kotlin.math.roundToInt

// One stop per window, a full touch target each.
private val STOP = FloatingControl.Size

// Wide enough for the longest name ("24 س") at 100 percent text, inside the thumb with a gap each side.
private val PILL_WIDTH = 56.dp

/**
 * The time window as a compact pill on the map's left edge. At rest it shows only the chosen
 * window. Touching it grows it into one snap stop per window, shortest at the top, with a tinted
 * thumb that follows a vertical drag. It stays open until a window is picked, by a tap or the end of
 * a drag, so a slow reach never lands on the map. Tapping the chosen stop folds it without a change.
 * Screen readers get one button whose state is the window name and whose actions pick the other
 * windows, and a double tap opens or folds it.
 * [windows] are the ones the feed offers, so the OpenAQ aggregates show no last hour stop. [past] is the feed's
 * newest day once it is over, and the full names then say which days they are.
 */
@Composable
internal fun WindowSlider(
    window: FeedWindow,
    windows: List<FeedWindow>,
    strings: DiscoverStrings,
    onWindow: (FeedWindow) -> Unit,
    modifier: Modifier = Modifier,
    daily: Boolean = false,
    past: PastDay? = null,
) {
    // The stop of the chosen window. A window the feed does not offer is never chosen for long.
    val index = windows.indexOf(window).coerceAtLeast(0)
    val haptics = LocalHapticFeedback.current
    val stopPx = with(LocalDensity.current) { STOP.toPx() }
    val current by rememberUpdatedState(window)
    // The gesture blocks outlive a recomposition, so they call the newest callback, not the first.
    val report by rememberUpdatedState(onWindow)
    var expanded by remember { mutableStateOf(false) }
    // While dragging, the thumb follows the finger. Otherwise it springs to the chosen stop. With
    // reduce motion on, the thumb, the pill and its stops jump instead.
    val reduce = LocalReduceMotion.current
    var drag by remember { mutableStateOf<Float?>(null) }
    val settled by animateFloatAsState(index.toFloat(), spring<Float>(dampingRatio = 0.7f).orSnap(reduce))
    val thumb = drag ?: settled
    val height by animateDpAsState(if (expanded) STOP * windows.size else STOP, spring<Dp>(dampingRatio = 0.8f).orSnap(reduce))
    // Collapsed, the column scrolls so the chosen stop sits inside the pill.
    val shift by animateFloatAsState(if (expanded) 0f else index.toFloat(), spring<Float>(dampingRatio = 0.8f).orSnap(reduce))

    // The window on screen is always reported too, so choosing a coerced one (24 hours standing in
    // for a saved last hour) saves it. The controller ignores a repeat.
    fun pick(w: FeedWindow) {
        if (w != current) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
        report(w)
        expanded = false
    }

    val title = strings.timeWindow
    val state = windowName(window, strings, daily, past)
    val actions = windows.filter { it != window }.map { w -> CustomAccessibilityAction(windowName(w, strings, daily, past)) { pick(w); true } }
    FloatingSurface(
        modifier = modifier.width(PILL_WIDTH).height(height).clearAndSetSemantics {
            contentDescription = title
            stateDescription = state
            role = Role.Button
            customActions = actions
            onClick {
                expanded = !expanded
                true
            }
        },
    ) {
        Box(
            Modifier.clipToBounds()
                .pointerInput(windows) {
                    detectTapGestures { at ->
                        if (!expanded) {
                            expanded = true
                        } else {
                            pick(windows[(at.y / stopPx).toInt().coerceIn(0, windows.lastIndex)])
                        }
                    }
                }
                .pointerInput(windows) {
                    detectVerticalDragGestures(
                        onDragStart = {
                            expanded = true
                            drag = windows.indexOf(current).coerceAtLeast(0).toFloat()
                        },
                        onDragEnd = {
                            val stop = (drag ?: 0f).roundToInt().coerceIn(0, windows.lastIndex)
                            drag = null
                            pick(windows[stop])
                        },
                        onDragCancel = { drag = null },
                    ) { change, dy ->
                        change.consume()
                        val before = (drag ?: 0f).roundToInt()
                        val next = ((drag ?: 0f) + dy / stopPx).coerceIn(0f, windows.lastIndex.toFloat())
                        if (next.roundToInt() != before) haptics.performHapticFeedback(HapticFeedbackType.SegmentTick)
                        drag = next
                    }
                },
        ) {
            Box(Modifier.offset { IntOffset(0, (-shift * stopPx).roundToInt()) }.wrapContentHeight(unbounded = true, align = Alignment.Top)) {
                // The only tint is the thumb, so the chosen window is the one thing that stands out. It
                // sits one inset inside the pill with a concentric corner.
                Box(
                    Modifier.offset { IntOffset(0, (thumb * stopPx).roundToInt()) }
                        .padding(FloatingControl.Inset)
                        .size(width = PILL_WIDTH - FloatingControl.Inset * 2, height = STOP - FloatingControl.Inset * 2)
                        .background(FloatingControl.Selected, FloatingControl.concentric()),
                )
                Column {
                    windows.forEachIndexed { i, w ->
                        val selected = if (drag != null) i == thumb.roundToInt() else w == window
                        StopLabel(strings.windowShort(w, daily), selected)
                    }
                }
            }
        }
    }
}

/** One stop's short name, shrunk to stay inside the thumb at any font size. */
@Composable
internal fun StopLabel(text: String, selected: Boolean) {
    Box(Modifier.size(width = PILL_WIDTH, height = STOP).padding(horizontal = FloatingControl.Inset * 2), contentAlignment = Alignment.Center) {
        FitText(
            text,
            style = MaterialTheme.typography.labelLarge,
            fontWeight = if (selected) FontWeight.Bold else FontWeight.Medium,
            color = if (selected) FloatingControl.OnSelected else MaterialTheme.colorScheme.onSurfaceVariant,
            maxLines = 1,
        )
    }
}

internal fun DiscoverStrings.windowShort(w: FeedWindow, daily: Boolean = false): String = when (w) {
    FeedWindow.LAST_HOUR -> windowShortHour
    FeedWindow.DAY -> if (daily) windowShortLatestDay else windowShortDay
    FeedWindow.WEEK -> windowShortWeek
}
