package space.opensensor.designsystem

import androidx.compose.foundation.BorderStroke
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.material3.ButtonColors
import androidx.compose.material3.ButtonDefaults
import androidx.compose.material3.ExperimentalMaterial3Api
import androidx.compose.material3.FilterChipDefaults
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.ScaffoldDefaults
import androidx.compose.material3.SegmentedButtonColors
import androidx.compose.material3.SegmentedButtonDefaults
import androidx.compose.material3.SelectableChipColors
import androidx.compose.material3.Surface
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.Shape
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.role
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp

/*
 * Floating controls, the one layer of chrome that sits over content (the map, a photo, a chart).
 * The rules, shared by Android and iOS (docs/screens.md, "Floating controls").
 *
 * - One layer. Controls float above content, never on top of each other, and content itself is
 *   never styled as a control.
 * - Compact at rest. A control shows only its current state and grows into its options while it
 *   is in use, then folds back.
 * - Curved cards, not circles. Every control uses a rounded card shape. Anything nested inside is
 *   concentric, its radius is the outer radius minus the inset.
 * - Tint means something. Brand colour marks the selected or primary thing only. The rest is
 *   neutral surface and text.
 * - Readable over anything. A near opaque surface, a hairline border and a soft shadow. Touch
 *   targets are at least [FloatingControl.Size].
 */
object FloatingControl {
    /** The smallest side of a control, and its 48 dp touch target. */
    val Size: Dp = MinTouchTarget

    /** Minimum gap between adjacent interactive controls. */
    val MinSpacing: Dp = MinTouchSpacing

    /** The corner radius of every floating control. */
    val Radius: Dp = 16.dp

    /** The gap between a nested element (a thumb, a selected segment) and its control's edge. */
    val Inset: Dp = 4.dp

    /** The gap between a control and the screen edge, and between neighbouring controls. */
    val Margin: Dp = 12.dp

    val Shape: Shape = RoundedCornerShape(Radius)

    /** Compact controls under 40dp tall (chips, small pills) keep a card curve, never a full circle. */
    val SmallShape: Shape = RoundedCornerShape(12.dp)

    /**
     * The selected or primary tint, the website's Signal blue `main` with its `ink` text. Both are
     * the same in the light and dark palettes, so a selection looks identical in either theme.
     */
    val Selected: Color = BrandTokens.Light.main
    val OnSelected: Color = BrandTokens.Light.ink

    /**
     * The focus tint on a map, for a place the app points at before the owner picks it, such as the
     * phone or GNSS cell in the cell picker. A teal apart from the Signal blue [Selected], darker on
     * the light basemap and lighter on the dark one, so it reaches 3:1 (WCAG 1.4.11) on land and
     * water of either basemap and on the offline paper. One colour cannot, as 3:1 on the light
     * water (#a3a3a3) needs a luminance of at most 0.089 and on the dark water (#333333) at least
     * 0.199. `FocusContrastTest` in `:ui:map` checks it against the bundled styles.
     */
    fun focused(dark: Boolean): Color = if (dark) FocusedOnDark else FocusedOnLight

    /** [focused] on the light basemap and paper. */
    val FocusedOnLight: Color = Color(0xFF005C50)

    /** [focused] on the dark basemap and paper. */
    val FocusedOnDark: Color = Color(0xFF00A08C)

    /** Badges and tags under 24dp tall (a transport tag, an eyebrow), still a card curve, not a pill. */
    val BadgeShape: Shape = RoundedCornerShape(8.dp)

    /** The shape of something nested [inset] inside a control, so the two curves stay parallel. */
    fun concentric(inset: Dp = Inset): Shape = RoundedCornerShape((Radius - inset).coerceAtLeast(0.dp))

    /**
     * Filter chip colours, Signal blue with ink text when selected, neutral otherwise. Chips that
     * float over content ([overContent]) sit on the floating surface so they read over anything.
     */
    @Composable
    fun chipColors(overContent: Boolean = false): SelectableChipColors = FilterChipDefaults.filterChipColors(
        containerColor = if (overContent) surfaceColor() else Color.Unspecified,
        selectedContainerColor = Selected,
        selectedLabelColor = OnSelected,
        selectedLeadingIconColor = OnSelected,
        selectedTrailingIconColor = OnSelected,
    )

    /** Segmented button colours, Signal blue with ink text on the active segment. */
    @Composable
    fun segmentedColors(): SegmentedButtonColors = SegmentedButtonDefaults.colors(
        activeContainerColor = Selected,
        activeContentColor = OnSelected,
    )

    /** The near opaque surface under every floating control. */
    @Composable
    fun surfaceColor(): Color = MaterialTheme.colorScheme.surface.copy(alpha = 0.92f)

    /** The primary action's colours, Signal blue with ink text in either theme. */
    @Composable
    fun primaryButtonColors(): ButtonColors = ButtonDefaults.buttonColors(
        containerColor = Selected,
        contentColor = OnSelected,
    )
}

/** The surface every floating control sits on. */
@Composable
fun FloatingSurface(
    modifier: Modifier = Modifier,
    shape: Shape = FloatingControl.Shape,
    color: Color = FloatingControl.surfaceColor(),
    content: @Composable () -> Unit,
) {
    Surface(
        modifier = modifier,
        shape = shape,
        color = color,
        shadowElevation = 3.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
        content = content,
    )
}

/**
 * A square floating button for one icon, at least [FloatingControl.Size] on each side. [primary]
 * gives the screen's main action the Signal blue tint, otherwise it sits on the neutral surface.
 */
@Composable
fun FloatingIconButton(
    onClick: () -> Unit,
    contentDescription: String,
    modifier: Modifier = Modifier,
    primary: Boolean = false,
    content: @Composable () -> Unit,
) {
    Surface(
        onClick = onClick,
        modifier = modifier
            .touchTarget(FloatingControl.Size, FloatingControl.Size)
            .semantics {
                this.contentDescription = contentDescription
                role = Role.Button
            },
        shape = FloatingControl.Shape,
        color = if (primary) FloatingControl.Selected else FloatingControl.surfaceColor(),
        contentColor = if (primary) FloatingControl.OnSelected else MaterialTheme.colorScheme.onSurface,
        shadowElevation = 3.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
    ) {
        Box(contentAlignment = Alignment.Center) { content() }
    }
}

/**
 * A floating action with a label, such as Scan or Sync all over a list. [primary] uses the Signal
 * blue tint, otherwise it sits on the neutral floating surface (a Stop while work runs).
 */
@Composable
fun FloatingTextButton(
    text: String,
    onClick: () -> Unit,
    modifier: Modifier = Modifier,
    primary: Boolean = true,
    icon: (@Composable () -> Unit)? = null,
) {
    Surface(
        onClick = onClick,
        modifier = modifier.touchTarget(minHeight = FloatingControl.Size),
        shape = FloatingControl.Shape,
        color = if (primary) FloatingControl.Selected else FloatingControl.surfaceColor(),
        contentColor = if (primary) FloatingControl.OnSelected else MaterialTheme.colorScheme.onSurface,
        shadowElevation = 3.dp,
        border = BorderStroke(0.5.dp, MaterialTheme.colorScheme.outline),
    ) {
        Row(
            Modifier.padding(start = if (icon != null) 16.dp else 20.dp, end = 20.dp, top = 14.dp, bottom = 14.dp),
            verticalAlignment = Alignment.CenterVertically,
            horizontalArrangement = Arrangement.spacedBy(10.dp),
        ) {
            icon?.invoke()
            FitText(text, style = MaterialTheme.typography.labelLarge, modifier = Modifier.weight(1f, fill = false))
        }
    }
}

/**
 * Where the floating action of a page stands, for the `bottomBar` of its Scaffold. Only [content] is drawn
 * and takes touches, so what scrolls beside it stays in sight and in reach. The Scaffold then hands its page a
 * bottom padding that clears the button at any text size. A list takes that as content padding, never as the
 * end of its own room, or the button takes the whole row. The margins keep a long label inside the page.
 */
@OptIn(ExperimentalMaterial3Api::class)
@Composable
fun FloatingActionSlot(content: @Composable () -> Unit) {
    Box(
        Modifier
            .fillMaxWidth()
            .windowInsetsPadding(ScaffoldDefaults.contentWindowInsets.only(WindowInsetsSides.Bottom + WindowInsetsSides.Horizontal))
            .padding(horizontal = ScreenPadding, vertical = FloatingControl.Margin),
        contentAlignment = Alignment.CenterEnd,
    ) { content() }
}
