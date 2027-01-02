package space.opensensor.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.ColumnScope
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.WindowInsets
import androidx.compose.foundation.layout.WindowInsetsSides
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.ime
import androidx.compose.foundation.layout.only
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.safeDrawing
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.windowInsetsPadding
import androidx.compose.foundation.rememberScrollState
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.Immutable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableIntStateOf
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.focus.FocusRequester
import androidx.compose.ui.focus.focusRequester
import androidx.compose.ui.focus.onFocusChanged
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.input.key.Key
import androidx.compose.ui.input.key.KeyEventType
import androidx.compose.ui.input.key.key
import androidx.compose.ui.input.key.onPreviewKeyEvent
import androidx.compose.ui.input.key.type
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.Measurable
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.MeasureResult
import androidx.compose.ui.layout.MeasureScope
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.findRootCoordinates
import androidx.compose.ui.layout.layout
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.layout.onGloballyPositioned
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.platform.LocalFocusManager
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Density
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.IntOffset
import androidx.compose.ui.unit.IntRect
import androidx.compose.ui.unit.IntSize
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.FloatingIconButton
import space.opensensor.designsystem.FloatingSurface
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoSheet
import space.opensensor.designsystem.MinTouchTarget
import space.opensensor.designsystem.MoodLegend
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.SwatchShape
import space.opensensor.designsystem.drawnUnit
import space.opensensor.designsystem.labelFloorWidth
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.moodLegendText
import space.opensensor.designsystem.spokenList
import space.opensensor.designsystem.touchTarget
import space.opensensor.family.air.hasWhoLine
import space.opensensor.family.air.rangeOf
import space.opensensor.family.air.who
import space.opensensor.map.LocalMapNetwork
import space.opensensor.map.Place
import space.opensensor.map.PlaceMatchHeight
import space.opensensor.map.PlaceSearchField
import space.opensensor.publicfeed.CellScale
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.SequentialRamp
import space.opensensor.publicfeed.StepScale
import kotlin.math.roundToInt

/** The widest a window can be and still stack its controls, and the shortest it can be on its side. */
private val WIDE_MIN = 480.dp
private val WIDE_MAX_HEIGHT = 300.dp

// A 212 dp scale, its start inset and the info button. Narrower when the map controls need the room.
private val LEGEND_MAX = 270.dp

// What the credit always leaves for a folded legend beside it on a phone on its side.
private val LEGEND_MIN = 96.dp

// The credit on its own row.
private val CREDIT_ROW = FloatingControl.Size + FloatingControl.MinSpacing

// The insets of the overlay, above its controls and between them and the sheet.
private val OVERLAY_INSETS = FloatingControl.Inset + FloatingControl.MinSpacing

// The least width of an open search field beside the credit, its two icons and as much text.
private val SEARCH_LEAST = FloatingControl.Size * 3

/** How tall the open search field is, one line of its text with the padding of a text field. */
private fun searchField(line: Dp): Dp = (line + 32.dp).coerceAtLeast(56.dp)

/**
 * How far the sheet rises at rest in a window [height] tall. [PEEK_HEIGHT] on most phones, so the
 * chart stays in sight. A short window keeps room for the map and its controls first, more of it at
 * a large [fontScale], down to the sheet's handle alone, which still opens it. The handle too gives
 * way to the credit under the status bar, [top] high, and while [searching] to the open search with
 * its first match.
 */
internal fun peekHeight(height: Dp, fontScale: Float, top: Dp, searching: Boolean): Dp {
    val rest = (height - 240.dp - 20.dp * fontScale).coerceIn(MinTouchTarget, PEEK_HEIGHT)
    val search = if (searching) searchField(24.dp * fontScale) + PlaceMatchHeight + FloatingControl.MinSpacing else 0.dp
    return minOf(rest, height - top - OVERLAY_INSETS - FloatingControl.Size - search).coerceAtLeast(0.dp)
}

/**
 * The floating controls over the map, above the sheet's [peek]. The caller gives the controls that
 * move the map, [zoom] and [nearMe]. One layout measures them all and places each where nothing
 * else is, so a large font never puts one over another (#114).
 *
 * With room, the search and the add button share the first row, then the chips, then the feed label
 * at the end. The legend, the zoom pair over Near me and the credit fill the bottom, the time pill
 * sits between. In a short window, in this order, the feed label moves up beside the search, the
 * zoom pair lies beside Near me, the legend folds to its title and colours, and the pill moves down
 * beside the credit. On a phone on its side the controls make one row on top and one below.
 *
 * A split screen can be too short even for that. Then controls give way, whole and in this order.
 * First the feed label, and the chips take its place in the first row. Then the legend and the zoom
 * pair, a pinch still zooms. Then the first row, the search, the add button and the chips. Last the
 * time pill and Near me, where the credit cannot be read in full beside them. The credit always
 * stays, on one line at no less than the floor of a label.
 *
 * An open search is in use, so it wins over everything but the credit. What its field or its matches
 * would cover steps aside until it closes, and in the shortest window only the two are left, side by
 * side. Both stay above the software [keyboard], which moves nothing else. The map's own credit folds
 * for the search only where the two cannot stand below or beside each other with it. Back and Escape
 * close the search first. What gave way takes no touch, no key and no focus, and screen readers skip it.
 *
 * Screen readers go through them in the order they are written here, whatever the arrangement.
 */
@Composable
internal fun MapOverlay(
    state: DiscoverUiState,
    strings: DiscoverStrings,
    now: Long,
    simple: Boolean,
    attributionOpen: Boolean,
    searching: Boolean,
    onSearching: (Boolean) -> Unit,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
    sources: List<String>,
    onAddSensor: (() -> Unit)?,
    onPlace: (Place) -> Unit,
    onProperty: (String) -> Unit,
    onMore: () -> Unit,
    onWindow: (FeedWindow) -> Unit,
    zoom: @Composable () -> Unit,
    nearMe: @Composable () -> Unit,
    peek: Dp,
    modifier: Modifier = Modifier,
    keyboard: WindowInsets = WindowInsets.ime,
) {
    val property = state.property
    val scale = state.scale
    val sourcedInfo: @Composable (InfoText, Modifier) -> Unit = { info, m -> infoButton(info.from(sources), m) }
    // What has no place now. Written while measuring and read only for semantics, which change no size.
    var hidden by remember { mutableStateOf(emptySet<Slot>()) }
    // A chip is one line of its label, at least a touch target, with an inset above and below.
    val chipRow = with(LocalDensity.current) { MaterialTheme.typography.labelLarge.lineHeight.toDp() }.coerceAtLeast(FloatingControl.Size) + FloatingControl.Inset * 2
    val field = if (searching) searchField(with(LocalDensity.current) { MaterialTheme.typography.bodyLarge.lineHeight.toDp() }) else null
    val credit = creditSize(strings, open = attributionOpen)
    val folded = if (searching && credit.map != null) credit.copy(map = null) else null
    // What the window has under the map, the bottom bar, which the keyboard covers first.
    var underMap by remember { mutableIntStateOf(0) }
    val policy = remember(peek, chipRow, field, credit, folded, keyboard) {
        OverlayPolicy(peek, chipRow, field, credit.least, folded?.least, keyboard = { keyboard.getBottom(this) - underMap }, onHidden = { hidden = it })
    }

    // A control that gives way hands the focus to one that is there, or it would still take the keys.
    val focus = remember { Slot.entries.associateWith { FocusRequester() } }
    var focused by remember { mutableStateOf<Slot?>(null) }
    val focusManager = LocalFocusManager.current
    LaunchedEffect(hidden, focused) {
        if (focused !in hidden) return@LaunchedEffect
        val taken = listOf(Slot.SEARCH, Slot.NEAR_ME, Slot.CREDIT, Slot.FOLDED_CREDIT).any { it !in hidden && runCatching { focus.getValue(it).requestFocus() }.getOrDefault(false) }
        if (!taken) focusManager.clearFocus(force = true)
    }

    // The screen's own handler is older, so an open search takes Back before it.
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = searching,
        onBackCompleted = { onSearching(false) },
    )
    var escaped by remember { mutableStateOf(false) }
    val escape = {
        escaped = true
        onSearching(false)
    }
    LaunchedEffect(searching) {
        // Whoever closes the search with a key goes on from its button.
        if (!searching && escaped) runCatching { focus.getValue(Slot.SEARCH).requestFocus() }
        escaped = false
    }

    @Composable
    fun Control(slot: Slot, content: @Composable () -> Unit) {
        val track = Modifier.focusRequester(focus.getValue(slot)).onFocusChanged {
            if (it.hasFocus) {
                focused = slot
            } else if (focused == slot) {
                focused = null
            }
        }
        Control(slot, slot in hidden, track, content)
    }
    Layout(
        content = {
            Control(Slot.SEARCH) {
                PlaceSearchField(
                    open = searching,
                    onOpenChange = onSearching,
                    onPlace = onPlace,
                    modifier = if (searching) textFieldEscape(escape) else Modifier,
                    noMatches = { text -> DiscoverStateMessage(text, PeacockExpression.CONFUSED, Modifier.padding(16.dp)) },
                )
            }
            if (!searching) {
                if (onAddSensor != null) {
                    Control(Slot.ADD) {
                        FloatingIconButton(onClick = onAddSensor, contentDescription = strings.addSensor, primary = true) {
                            Icon(DiscoverIcons.Sensors, contentDescription = null)
                        }
                    }
                }
                Control(Slot.CHIPS) { Chips(state, strings, onProperty, onMore) }
                if (state.available && state.publicSensors == true) {
                    Control(Slot.FEED) { FeedLabel(state, strings, now, sourcedInfo) }
                }
            }
            // Off, there is no reading to pick a window for.
            if (state.publicSensors != false) {
                Control(Slot.WINDOW) { WindowSlider(state.window, state.windows, strings, onWindow, daily = state.daily, past = state.pastFeedDay(localDay(now))) }
            }
            if (property != null && scale != null) {
                Control(Slot.LEGEND) {
                    MapLegend(property, scale, state.window, strings, infoButton, state.daily, simple, sources)
                }
            }
            Control(Slot.ZOOM) { zoom() }
            Control(Slot.NEAR_ME) { nearMe() }
            if (LocalMapNetwork.current) {
                Control(Slot.CREDIT) { Attribution(strings, credit, infoButton) }
                if (folded != null) Control(Slot.FOLDED_CREDIT) { Attribution(strings, folded, infoButton) }
            }
        },
        modifier = modifier.fillMaxSize()
            .onEscapeKey(enabled = searching, escape)
            .onGloballyPositioned { underMap = it.findRootCoordinates().size.height - it.positionInRoot().y.roundToInt() - it.size.height }
            .layout { measurable, constraints ->
                policy.mapHeight = constraints.maxHeight
                val inner = measurable.measure(constraints)
                layout(inner.width, inner.height) { inner.place(0, 0) }
            }
            // The cutout of a phone on its side.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .statusBarsPadding()
            .padding(top = FloatingControl.Inset, bottom = peek + FloatingControl.MinSpacing),
        measurePolicy = policy,
    )
}

/** Calls [onEscape] for the Escape key inside this node, whichever of its controls has the focus. */
private fun Modifier.onEscapeKey(enabled: Boolean, onEscape: () -> Unit): Modifier = onPreviewKeyEvent { event ->
    val escape = enabled && event.key == Key.Escape
    if (escape && event.type == KeyEventType.KeyDown) onEscape()
    escape
}

/** The controls over the map, in the order a screen reader goes through them. One of the two credits shows at a time. */
private enum class Slot { SEARCH, ADD, CHIPS, FEED, WINDOW, LEGEND, ZOOM, NEAR_ME, CREDIT, FOLDED_CREDIT }

@Composable
private fun Control(slot: Slot, hidden: Boolean, modifier: Modifier, content: @Composable () -> Unit) {
    val semantics = if (hidden) {
        Modifier.clearAndSetSemantics {}
    } else {
        Modifier.semantics {
            isTraversalGroup = true
            traversalIndex = minOf(slot, Slot.CREDIT).ordinal.toFloat()
        }
    }
    Box(modifier.layoutId(slot).then(semantics)) { content() }
}

/**
 * Places every [Slot] of [MapOverlay] where nothing else is, by the sizes measured. [chipRow] is how
 * high the chips are, needed before they can be measured, [field] how high the search field is while
 * it is open, and [creditLeast] the least width that holds the credit in full. [foldedLeast] is that
 * of the folded credit, where there is one to choose. [keyboard] is how much of the map's end the
 * keyboard covers, in px. [onHidden] hears which slots got no place.
 */
private class OverlayPolicy(
    private val peek: Dp,
    private val chipRow: Dp,
    private val field: Dp?,
    private val creditLeast: Dp,
    private val foldedLeast: Dp?,
    private val keyboard: Density.() -> Int,
    private val onHidden: (Set<Slot>) -> Unit,
) : MeasurePolicy {
    /** The whole map in px, with the parts behind the status bar and the sheet. Set before each measure. */
    var mapHeight: Int = 0

    override fun MeasureScope.measure(measurables: List<Measurable>, constraints: Constraints): MeasureResult {
        val width = constraints.maxWidth
        val height = constraints.maxHeight
        val gap = FloatingControl.MinSpacing.roundToPx()
        val margin = FloatingControl.Margin.roundToPx()
        val size = FloatingControl.Size.roundToPx()
        val room = (width - 2 * margin).coerceAtLeast(0)
        fun measure(slot: Slot, maxWidth: Int = room, maxHeight: Int = height): Placeable? =
            measurables.firstOrNull { it.layoutId == slot }
                ?.measure(Constraints(maxWidth = maxWidth.coerceAtLeast(0), maxHeight = maxHeight.coerceAtLeast(0)))

        val hidden = mutableSetOf<Slot>()
        val hasCredit = measurables.any { it.layoutId == Slot.CREDIT }
        val creditRow = if (hasCredit) CREDIT_ROW.roundToPx() else 0
        // The search and the credit end above the keyboard, the rest stays where it is, behind it.
        val free = if (field == null) height else (height + peek.roundToPx() - keyboard()).coerceIn(minOf(size, height), height)
        val raised = free < height
        val beside = field != null && field.roundToPx() + PlaceMatchHeight.roundToPx() + creditRow > free
        // The map's own credit folds only where the row cannot hold it.
        val creditSpace = if (beside) room - gap - SEARCH_LEAST.roundToPx() else room
        val folds = foldedLeast != null && creditLeast.roundToPx() > creditSpace
        val creditSlot = if (folds) Slot.FOLDED_CREDIT else Slot.CREDIT
        val creditNeed = if (hasCredit) (if (folds) foldedLeast else creditLeast).roundToPx() else 0
        if (beside) {
            // Too short for the field, a match and the credit in one column. Only the two are left, side by side.
            onHidden(Slot.entries.toSet() - Slot.SEARCH - creditSlot)
            val credit = measure(creditSlot, maxOf(creditNeed, (room - gap) / 2))
            val open = measure(Slot.SEARCH, room - (credit?.let { it.width + gap } ?: 0), free)
            return layout(width, height) {
                open?.placeRelative(margin, 0)
                credit?.placeRelative(width - margin - credit.width, free - credit.height)
            }
        }
        hidden += if (folds) Slot.CREDIT else Slot.FOLDED_CREDIT
        // On its side there is height for one row on top and one below.
        val wide = width >= WIDE_MIN.roundToPx() && height < WIDE_MAX_HEIGHT.roundToPx()
        val zoomLong = 2 * size + 1.dp.roundToPx()

        val search = measure(Slot.SEARCH, maxHeight = if (field == null) height else free - creditRow)
        val add = measure(Slot.ADD)
        val near = measure(Slot.NEAR_ME)
        val pill = measure(Slot.WINDOW)
        val nearHeight = near?.height ?: 0
        val pillRoom = pill?.let { it.width + gap } ?: 0

        // The top. The feed label has its own line at the end while the zoom pair can stand under it.
        // Open, the search field is the first row and its matches move nothing.
        val firstRow = maxOf(size, add?.height ?: 0, field?.roundToPx() ?: 0)
        val between = room - (search?.width ?: 0) - (add?.width ?: 0) - 2 * gap
        val stacked = firstRow + chipRow.roundToPx() + gap + size + creditRow
        val chipsBeside = wide || stacked > height
        if (chipsBeside && !wide) hidden += Slot.FEED
        val feedBeside = wide || stacked + zoomLong + gap + size > height
        val feed = if (Slot.FEED in hidden) {
            null
        } else {
            measure(
                Slot.FEED,
                if (wide) {
                    between / 2
                } else if (feedBeside) {
                    between
                } else {
                    room
                }
            )
        }
        val chips = measure(Slot.CHIPS, if (chipsBeside) between - (feed?.width ?: 0) else width)
        val chipsHeight = chips?.height ?: 0
        val rowHeight = maxOf(firstRow, if (feedBeside) feed?.height ?: 0 else 0, if (chipsBeside) chipsHeight else 0)
        val topStart = if (chipsBeside) rowHeight else rowHeight + chipsHeight
        val topEnd = if (feedBeside) topStart else topStart + (feed?.height ?: 0)

        // Too short for two rows below, the last one holds what always stays.
        val oneRow = !wide && topStart + gap + size + creditRow > height
        if (oneRow) hidden += setOf(Slot.LEGEND, Slot.ZOOM)
        val oneRowOnly = (wide || oneRow) && topStart + gap + size > height
        if (oneRowOnly) hidden += setOf(Slot.ADD, Slot.CHIPS, Slot.FEED)
        if (oneRowOnly && field == null) hidden += Slot.SEARCH

        val mainBottom = if (wide || oneRow) height else height - creditRow

        // The start. The pill keeps its folded place above the legend, or moves down to the last row.
        // A feed label wide enough to reach over them pushes both down.
        val startTop = if (width - margin - (feed?.width ?: 0) < margin + pillRoom) topEnd else topStart
        val legendRoom = mainBottom - startTop - gap
        val hasLegend = measurables.any { it.layoutId == Slot.LEGEND }
        fun pillLow() = pill != null && Slot.WINDOW !in hidden &&
            (wide || oneRow || (hasCredit && hasLegend && Slot.LEGEND !in hidden && legendRoom - size - gap < size))

        // The credit gets what the last row leaves, and always enough to be read in full.
        val creditMargin = if (wide || oneRow) margin else FloatingControl.Inset.roundToPx()
        fun creditRoom(): Int {
            var left = width - margin - creditMargin
            if (raised) return left
            if (pillLow()) left -= pillRoom
            if ((wide || oneRow) && near != null && Slot.NEAR_ME !in hidden) left -= near.width + gap
            if (wide && Slot.ZOOM !in hidden) left -= 2 * size + gap
            if (wide && hasLegend && Slot.LEGEND !in hidden) left -= LEGEND_MIN.roundToPx() + gap
            return left
        }
        for (slot in GIVE_WAY) {
            val before = creditRoom()
            if (before >= creditNeed) break
            if (hidden.add(slot) && creditRoom() == before) hidden -= slot
        }
        val pillLow = pillLow()
        val credit = measure(creditSlot, creditRoom())
        val nearWidth = if (Slot.NEAR_ME in hidden) 0 else near?.width ?: 0

        // The end column. The zoom pair stands on Near me, or lies beside it.
        val zoom = if (Slot.ZOOM in hidden) null else measure(Slot.ZOOM, maxHeight = maxOf(size, mainBottom - nearHeight - gap - topEnd - gap))
        val zoomStands = zoom != null && zoom.height > zoom.width
        val controlsWidth = if (zoomStands || zoom == null) nearWidth else nearWidth + gap + zoom.width

        val legend = if (Slot.LEGEND in hidden) {
            null
        } else {
            measure(
                Slot.LEGEND,
                maxWidth = room - controlsWidth - gap - if (wide) (if (pillLow) pillRoom else 0) + (credit?.let { it.width + gap } ?: 0) else 0,
                maxHeight = maxOf(size, if (pill == null || pillLow) legendRoom else legendRoom - size - gap),
            )
        }

        val end = width - margin
        val addX = end - (add?.width ?: 0)
        val nearY = mainBottom - nearHeight
        val legendY = mainBottom - (legend?.height ?: 0)
        val at = mutableMapOf<Slot, Pair<Placeable, IntOffset>>()
        fun put(slot: Slot, placeable: Placeable?, x: Int, y: Int) {
            if (placeable != null && slot !in hidden) at[slot] = placeable to IntOffset(x, y)
        }
        put(Slot.SEARCH, search, margin, 0)
        put(Slot.ADD, add, addX, 0)
        if (chipsBeside) {
            put(Slot.CHIPS, chips, margin + (search?.width ?: 0), (rowHeight - chipsHeight) / 2)
        } else {
            put(Slot.CHIPS, chips, 0, rowHeight)
        }
        if (feed != null) put(Slot.FEED, feed, if (feedBeside) addX - gap - feed.width else end - feed.width, if (feedBeside) 0 else topStart)
        put(Slot.NEAR_ME, near, end - nearWidth, nearY)
        if (zoom != null) {
            put(Slot.ZOOM, zoom, if (zoomStands) end - zoom.width else end - nearWidth - gap - zoom.width, if (zoomStands) nearY - gap - zoom.height else mainBottom - zoom.height)
        }
        val creditX = width - creditMargin - (credit?.width ?: 0) - if ((wide || oneRow) && !raised && controlsWidth > 0) controlsWidth + gap else 0
        val creditY = free - (credit?.height ?: 0)
        put(creditSlot, credit, creditX, creditY)
        put(Slot.LEGEND, legend, if (wide && pillLow) margin + pillRoom else margin, legendY)
        fun stepAside(over: IntRect, slots: List<Slot>) {
            val covered = slots.filter { slot -> at[slot]?.let { (p, xy) -> over.overlaps(IntRect(xy, IntSize(p.width, p.height))) } == true }
            hidden += covered
            at -= covered.toSet()
        }
        if (pill != null) {
            val pillY = if (pillLow) {
                (height - pill.height).coerceAtLeast(0)
            } else {
                // Halfway down the whole map, or as near to it as the free part allows.
                val padding = mapHeight - height - peek.roundToPx() - gap
                val first = startTop + gap
                (mapHeight / 2 - padding - pill.height / 2).coerceIn(first, maxOf(first, legendY - gap - pill.height))
            }
            put(Slot.WINDOW, pill, margin, pillY)
            // Open, the pill may need the place of others. They step aside until it folds.
            if (field == null && Slot.WINDOW !in hidden) stepAside(IntRect(IntOffset(margin, pillY), IntSize(pill.width, pill.height)), UNDER_PILL)
        }
        if (field != null) {
            // The open search needs its place more than any other but the credit, which it leaves free.
            val others = Slot.entries - Slot.SEARCH - creditSlot
            if (search != null) stepAside(IntRect(IntOffset(margin, 0), IntSize(search.width, search.height)), others)
            if (raised) {
                if (credit != null) stepAside(IntRect(IntOffset(creditX, creditY), IntSize(credit.width, credit.height)), others)
                stepAside(IntRect(0, free, width, height), others)
            }
        }
        onHidden(hidden)

        return layout(width, height) {
            for ((placeable, xy) in at.values) placeable.placeRelative(xy)
        }
    }

    private companion object {
        /** What an open time pill may cover. */
        val UNDER_PILL = listOf(Slot.SEARCH, Slot.CHIPS, Slot.FEED, Slot.LEGEND)

        /** What leaves the last row for the credit, first to last. */
        val GIVE_WAY = listOf(Slot.LEGEND, Slot.ZOOM, Slot.WINDOW, Slot.NEAR_ME)
    }
}

private fun InfoText.from(sources: List<String>) = copy(body = body + sources)

/** The measurements in view, most reported first, scrolling sideways. */
@Composable
private fun Chips(state: DiscoverUiState, strings: DiscoverStrings, onProperty: (String) -> Unit, onMore: () -> Unit) {
    Row(
        Modifier.horizontalScroll(rememberScrollState())
            .padding(horizontal = FloatingControl.Margin, vertical = FloatingControl.Inset),
        horizontalArrangement = Arrangement.spacedBy(FloatingControl.MinSpacing),
        verticalAlignment = Alignment.CenterVertically,
    ) {
        val chipColors = FloatingControl.chipColors(overContent = true)
        state.chips.forEach { p ->
            FilterChip(
                selected = p.id == state.property?.id,
                onClick = { onProperty(p.id) },
                label = { FitText(p.shownLabel()) },
                colors = chipColors,
                shape = FloatingControl.SmallShape,
            )
        }
        if (state.dictionary.size > state.chips.size) {
            FilterChip(selected = false, onClick = onMore, label = { Text(strings.more) }, colors = chipColors, shape = FloatingControl.SmallShape)
        }
    }
}

/** The legend of the map. Simple shows mood words for the WHO scale. Any other property keeps its steps or gradient. */
@Composable
internal fun MapLegend(
    property: FeedProperty,
    scale: CellScale,
    window: FeedWindow,
    strings: DiscoverStrings,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
    daily: Boolean,
    simple: Boolean,
    sources: List<String> = emptyList(),
) {
    if (simple && scale is CellScale.Steps && scale.who != null) {
        SimpleLegend(property, scale.scale, strings, sources, infoButton)
    } else {
        Legend(property, scale, window, strings, sources, infoButton, daily, simple)
    }
}

/**
 * The full legend. For a property with a published scale, its fixed step swatches with their edges,
 * the guideline marked and a caption. The WHO guideline names the averaging. [simple] never names WHO. For the rest, the viridis
 * gradient with the 5th and 95th percentile in view and a note that no health scale is published.
 */
@Composable
private fun Legend(
    property: FeedProperty,
    scale: CellScale,
    window: FeedWindow,
    strings: DiscoverStrings,
    sources: List<String>,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
    daily: Boolean,
    simple: Boolean,
) {
    val units = LocalDiscoverUnits.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val unit = unitLabel(property, units)
    val title = "${property.shownLabel()}  ${drawnUnit(unit)}"
    when (scale) {
        is CellScale.Steps -> {
            val steps = scale.scale
            val who = steps.hasWhoLine
            val caption = when {
                !who -> strings.stepsTitle
                window == FeedWindow.DAY -> strings.whoCaptionDay
                else -> strings.whoCaptionCompared
            }
            val separator = listSeparator()
            val spoken = buildString {
                append("${property.shownLabel()} $unit. $caption. ")
                if (steps.namesSteps(simple)) {
                    for (i in 0 until steps.size) {
                        val upTo = steps.rangeOf(i).second?.let { edgeLabel(steps, it, property, units) }
                        append(strings.whoStepSpoken(strings.stepName(steps, i), upTo, unit)).append(". ")
                    }
                } else {
                    append("${spokenList(steps.edges.map { edgeLabel(steps, it, property, units) }, separator)} $unit.")
                }
            }
            val info = when {
                who && daily -> strings.whoInfoReal
                who -> strings.whoInfo
                daily -> strings.stepsInfoReal
                else -> strings.stepsInfo
            }
            LegendCard(property.shownLabel(), title, { StepStrip(steps) }, spoken, info.from(sources), infoButton) {
                Spacer(Modifier.height(2.dp))
                StepBar(steps, property, strings)
                Spacer(Modifier.height(2.dp))
                BodyText(caption, style = MaterialTheme.typography.labelSmall, color = muted)
            }
        }
        is CellScale.Relative -> {
            val low = formatValue(scale.percentile.low, property, units)
            val high = formatValue(scale.percentile.high, property, units)
            val ramp = SequentialRamp.stops.map { Color(it) }
            // Read as one item, label and unit, low, high and the note. The gradient is decorative.
            val spoken = spokenList(listOf("${property.shownLabel()} $unit", low, high, strings.noHealthScale), listSeparator())
            LegendCard(property.shownLabel(), title, { RampStrip(ramp) }, spoken, (if (daily) strings.scaleInfoReal else strings.scaleInfo).from(sources), infoButton) {
                Spacer(Modifier.height(4.dp))
                RampScale(ramp, low, high)
                BodyText(strings.noHealthScale, style = MaterialTheme.typography.labelSmall, color = muted)
            }
        }
    }
}

/** The Simple legend. The six moods with their colours, the property as title, no numbers. */
@Composable
private fun SimpleLegend(
    property: FeedProperty,
    scale: StepScale,
    strings: DiscoverStrings,
    sources: List<String>,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
) {
    val title = property.shownLabel()
    LegendCard(title, title, { StepStrip(scale) }, moodLegendText(title), strings.moodInfo.from(sources), infoButton) {
        Spacer(Modifier.height(4.dp))
        MoodLegend()
    }
}

/**
 * The legend's card. Where the whole of it does not fit the height it is given, it folds to its
 * [label] over the colours of [strip], one button that opens [info] with the whole legend on top. Screen
 * readers hear [spoken], the whole legend, either way.
 */
@Composable
private fun LegendCard(
    label: String,
    title: String,
    strip: @Composable () -> Unit,
    spoken: String,
    info: InfoText,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
    details: @Composable ColumnScope.() -> Unit,
) {
    // Written while measuring and read only for the button, which changes no size, so it settles at once.
    var folded by remember { mutableStateOf(false) }
    var open by rememberSaveable { mutableStateOf(false) }
    FloatingSurface(Modifier.widthIn(max = LEGEND_MAX)) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Layout(
                content = {
                    FitText(title, style = MaterialTheme.typography.labelMedium)
                    Column(content = details)
                    FitText(label, style = MaterialTheme.typography.labelMedium)
                    strip()
                },
                modifier = Modifier.weight(1f)
                    .then(if (folded) Modifier.clickable(role = Role.Button) { open = true } else Modifier)
                    .clearAndSetSemantics { contentDescription = spoken }
                    .padding(start = 10.dp),
            ) { (titleText, rest, labelText, colors), constraints ->
                val inner = Constraints(maxWidth = constraints.maxWidth)
                val pad = 8.dp.roundToPx()
                val head = titleText.measure(inner)
                val body = rest.measure(inner)
                val whole = pad + head.height + body.height + pad
                val fold = whole > constraints.maxHeight
                folded = fold
                if (fold) {
                    val bar = colors.measure(inner)
                    val inset = FloatingControl.Inset.roundToPx()
                    // The label shrinks to what the height leaves it, so large text is never cut.
                    val name = labelText.measure(inner.copy(maxHeight = (constraints.maxHeight - bar.height - 3 * inset).coerceAtLeast(0)))
                    val content = name.height + inset + bar.height
                    val height = maxOf(FloatingControl.Size.roundToPx(), content + 2 * inset)
                    layout(constraints.maxWidth, height) {
                        val top = (height - content) / 2
                        name.placeRelative(0, top)
                        bar.placeRelative(0, top + name.height + inset)
                    }
                } else {
                    layout(constraints.maxWidth, whole) {
                        head.placeRelative(0, pad)
                        body.placeRelative(0, pad + head.height)
                    }
                }
            }
            infoButton(info, Modifier.touchTarget())
        }
    }
    if (open) {
        InfoSheet(InfoContent(info.title, info.body), onDismiss = { open = false }) {
            Column(Modifier.fillMaxWidth().clearAndSetSemantics { contentDescription = spoken }) {
                FitText(title, style = MaterialTheme.typography.labelMedium)
                details()
            }
        }
    }
}

/** The gradient of a property without a health scale with its lowest and highest value under their own colours. */
@Composable
internal fun RampScale(colors: List<Color>, low: String, high: String) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    Column {
        RampStrip(colors)
        Spacer(Modifier.height(2.dp))
        // The colours run left to right in every language, so the numbers do too.
        CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Ltr) {
            Row(Modifier.fillMaxWidth()) {
                for ((number, end) in listOf(low to Alignment.CenterStart, high to Alignment.CenterEnd)) {
                    Box(Modifier.weight(1f), contentAlignment = end) {
                        FitText(number, style = MaterialTheme.typography.labelSmall, color = muted, maxLines = 1)
                    }
                }
            }
        }
    }
}

/** The gradient of a property without a health scale, lowest first, as the map colours it. */
@Composable
private fun RampStrip(colors: List<Color>) {
    Box(Modifier.fillMaxWidth().height(8.dp).clip(SwatchShape).background(Brush.horizontalGradient(colors)))
}

/** How wide each part of the credit is at the floor of a label. [map] is null while it is folded. */
@Immutable
private data class CreditSize(val map: Dp?, val data: Dp) {
    /** The whole credit, with its insets and the info button. */
    val least: Dp get() = CREDIT_START + (map?.let { it + CREDIT_GAP } ?: 0.dp) + data + MinTouchTarget
}

private val CREDIT_START = 10.dp
private val CREDIT_GAP = 8.dp

@Composable
private fun creditSize(strings: DiscoverStrings, open: Boolean): CreditSize {
    val style = MaterialTheme.typography.labelSmall
    return CreditSize(
        map = if (open) labelFloorWidth(strings.osm, style) else null,
        data = labelFloorWidth(strings.dataOpenAq, style).coerceAtLeast(MinTouchTarget),
    )
}

/** The map and data credits. The map's folds away after a while, the data's stays. They share the width as [size] says. */
@Composable
private fun Attribution(strings: DiscoverStrings, size: CreditSize, infoButton: @Composable (InfoText, Modifier) -> Unit) {
    val uri = LocalUriHandler.current
    FloatingSurface(shape = FloatingControl.SmallShape) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = CREDIT_START)) {
            if (size.map != null) {
                FitText(strings.osm, Modifier.weight(size.map.value, fill = false), style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.width(CREDIT_GAP))
            }
            // The data stays credited while the map is on screen, and opens the OpenAQ licenses.
            Box(
                Modifier.weight(size.data.value, fill = false)
                    .clickable(role = Role.Button) { runCatching { uri.openUri(OPENAQ_LICENSES) } }
                    // A 48 dp touch target around the small label.
                    .touchTarget(),
                contentAlignment = Alignment.Center,
            ) {
                FitText(strings.dataOpenAq, style = MaterialTheme.typography.labelSmall.copy(textDecoration = TextDecoration.Underline))
            }
            infoButton(strings.mapInfo, Modifier.touchTarget())
        }
    }
}

/** Where the data attribution leads, the licenses of the OpenAQ data. */
private const val OPENAQ_LICENSES = "https://docs.openaq.org/resources/licenses"
