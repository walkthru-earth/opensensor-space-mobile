package space.opensensor.designsystem

import androidx.compose.runtime.Composable
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.layout
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalWindowInfo
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.constrainWidth
import androidx.compose.ui.unit.dp
import androidx.compose.ui.unit.offset

/** The side padding of every screen list, so cards line up from one screen to the next. */
val ScreenPadding: Dp = 16.dp

/** The one gap between the cards of a screen list. */
val CardGap: Dp = 12.dp

/**
 * The widest a page of cards gets, its side padding included. Wider, a line is long to read and a row is mostly
 * empty between its name and its value.
 */
val PageWidth: Dp = 720.dp

/**
 * The side padding of a list that fills the window. [ScreenPadding] on an upright phone, and in a wider window what
 * keeps the cards in the middle at [PageWidth], on a tablet and also on a phone on its side. As padding of the list and not as its width, so the page still scrolls
 * from anywhere. Everything that is not a lazy list takes [Modifier.pageSides], which goes by its own room.
 */
@Composable
fun pageSides(): Dp = pageSides(with(LocalDensity.current) { LocalWindowInfo.current.containerSize.width.toDp() })

/** The same sides for what stands on the page outside a lazy list, a banner or a bar, from the room it is given. */
fun Modifier.pageSides(): Modifier = layout { measurable, constraints ->
    val side = pageSides(if (constraints.hasBoundedWidth) constraints.maxWidth.toDp() else 0.dp).roundToPx()
    val placeable = measurable.measure(constraints.offset(horizontal = -2 * side))
    layout(constraints.constrainWidth(placeable.width + 2 * side), placeable.height) { placeable.placeRelative(side, 0) }
}

internal fun pageSides(room: Dp): Dp = ScreenPadding + ((room - PageWidth) / 2).coerceAtLeast(0.dp)
