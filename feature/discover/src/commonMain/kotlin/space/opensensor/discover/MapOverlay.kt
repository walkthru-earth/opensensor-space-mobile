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
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.layout.Layout
import androidx.compose.ui.layout.MeasurePolicy
import androidx.compose.ui.layout.Placeable
import androidx.compose.ui.layout.layoutId
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.Constraints
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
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
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.moodLegendText
import space.opensensor.designsystem.spokenList
import space.opensensor.designsystem.touchTarget
import space.opensensor.family.air.rangeOf
import space.opensensor.family.air.who
import space.opensensor.map.LocalMapNetwork
import space.opensensor.map.Place
import space.opensensor.map.PlaceSearchField
import space.opensensor.publicfeed.CellScale
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.SequentialRamp
import space.opensensor.publicfeed.StepScale

/** The widest a window can be and still stack its controls, and the shortest it can be on its side. */
private val WIDE_MIN = 480.dp
private val WIDE_MAX_HEIGHT = 300.dp

// A 212 dp scale, its start inset and the info button. Narrower when the map controls need the room.
private val LEGEND_MAX = 270.dp

// What the credit always leaves for a folded legend beside it on a phone on its side.
private val LEGEND_MIN = 96.dp

/**
 * How far the sheet rises at rest in a window [height] tall. [PEEK_HEIGHT] on most phones, so the
 * chart stays in sight. A short window keeps room for the map and its controls first, more of it at
 * a large [fontScale], down to the sheet's handle alone, which still opens it.
 */
internal fun peekHeight(height: Dp, fontScale: Float): Dp =
    (height - 240.dp - 20.dp * fontScale).coerceIn(MinTouchTarget, PEEK_HEIGHT)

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
 * Screen readers go through them in the order they are written here, whatever the arrangement.
 */
@Composable
internal fun MapOverlay(
    state: DiscoverUiState,
    strings: DiscoverStrings,
    now: Long,
    simple: Boolean,
    attributionOpen: Boolean,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
    sources: List<String>,
    onAddSensor: () -> Unit,
    onPlace: (Place) -> Unit,
    onProperty: (String) -> Unit,
    onMore: () -> Unit,
    onWindow: (FeedWindow) -> Unit,
    zoom: @Composable () -> Unit,
    nearMe: @Composable () -> Unit,
    peek: Dp,
    modifier: Modifier = Modifier,
) {
    // The search folds to one button at rest and opens into a field over the other top controls.
    var searching by rememberSaveable { mutableStateOf(false) }
    val property = state.property
    val scale = state.scale
    val sourcedInfo: @Composable (InfoText, Modifier) -> Unit = { info, m -> infoButton(info.from(sources), m) }
    Layout(
        content = {
            Control(Slot.SEARCH) {
                PlaceSearchField(
                    open = searching,
                    onOpenChange = { searching = it },
                    onPlace = onPlace,
                    noMatches = { text -> DiscoverStateMessage(text, PeacockExpression.CONFUSED, Modifier.padding(16.dp)) },
                )
            }
            if (!searching) {
                Control(Slot.ADD) {
                    FloatingIconButton(onClick = onAddSensor, contentDescription = strings.addSensor, primary = true) {
                        Icon(DiscoverIcons.Sensors, contentDescription = null)
                    }
                }
                Control(Slot.CHIPS) { Chips(state, strings, onProperty, onMore) }
                if (state.available && state.publicSensors == true) {
                    Control(Slot.FEED) { FeedLabel(state, strings, now, sourcedInfo) }
                }
            }
            // Off, there is no reading to pick a window for.
            if (state.publicSensors != false) {
                Control(Slot.WINDOW) { WindowSlider(state.window, state.windows, strings, onWindow, daily = state.daily) }
            }
            if (property != null && scale != null) {
                Control(Slot.LEGEND) {
                    // Simple shows mood words for the WHO scale. Any other property keeps its steps or gradient.
                    if (simple && scale is CellScale.Steps && scale.who != null) {
                        SimpleLegend(property, scale.scale, strings, sources, infoButton)
                    } else {
                        Legend(property, scale, state.window, strings, sources, infoButton, state.daily)
                    }
                }
            }
            Control(Slot.ZOOM) { zoom() }
            Control(Slot.NEAR_ME) { nearMe() }
            if (LocalMapNetwork.current) Control(Slot.CREDIT) { Attribution(strings, attributionOpen, infoButton) }
        },
        modifier = modifier.fillMaxSize()
            // The cutout of a phone on its side.
            .windowInsetsPadding(WindowInsets.safeDrawing.only(WindowInsetsSides.Horizontal))
            .statusBarsPadding()
            .padding(top = FloatingControl.Inset, bottom = peek + FloatingControl.MinSpacing),
        measurePolicy = OverlayPolicy,
    )
}

/** The controls over the map, in the order a screen reader goes through them. */
private enum class Slot { SEARCH, ADD, CHIPS, FEED, WINDOW, LEGEND, ZOOM, NEAR_ME, CREDIT }

@Composable
private fun Control(slot: Slot, content: @Composable () -> Unit) {
    Box(
        Modifier.layoutId(slot).semantics {
            isTraversalGroup = true
            traversalIndex = slot.ordinal.toFloat()
        },
    ) { content() }
}

/** Places every [Slot] of [MapOverlay] where nothing else is, by the sizes measured. */
private val OverlayPolicy = MeasurePolicy { measurables, constraints ->
    val width = constraints.maxWidth
    val height = constraints.maxHeight
    val gap = FloatingControl.MinSpacing.roundToPx()
    val margin = FloatingControl.Margin.roundToPx()
    val size = FloatingControl.Size.roundToPx()
    val room = (width - 2 * margin).coerceAtLeast(0)
    fun measure(slot: Slot, maxWidth: Int = room, maxHeight: Int = height): Placeable? =
        measurables.firstOrNull { it.layoutId == slot }
            ?.measure(Constraints(maxWidth = maxWidth.coerceAtLeast(0), maxHeight = maxHeight.coerceAtLeast(0)))

    // On its side there is height for one row on top and one below.
    val wide = width >= WIDE_MIN.roundToPx() && height < WIDE_MAX_HEIGHT.roundToPx()
    val zoomLong = 2 * size + 1.dp.roundToPx()

    val search = measure(Slot.SEARCH)
    val add = measure(Slot.ADD)
    val near = measure(Slot.NEAR_ME)
    val pill = measure(Slot.WINDOW)
    val pillWidth = pill?.width ?: 0
    // The time pill may sit beside the credit, so its width always stays free there.
    val creditRoom = room - pillWidth - gap - if (wide) 3 * size + 3 * gap + LEGEND_MIN.roundToPx() else 0
    val credit = measure(Slot.CREDIT, creditRoom)
    val nearHeight = near?.height ?: 0
    val creditHeight = credit?.let { it.height + gap } ?: 0

    // The top. The feed label has its own line at the end while the zoom pair can stand under it.
    val between = room - (search?.width ?: 0) - (add?.width ?: 0) - 2 * gap
    val sideFeed = if (wide) measure(Slot.FEED, between / 2) else null
    val chips = measure(Slot.CHIPS, if (wide) between - (sideFeed?.width ?: 0) else width)
    // Open, the search is taller, and its matches go over the rest without moving it.
    val firstRow = maxOf(size, add?.height ?: 0)
    val chipsHeight = chips?.height ?: 0
    val stackedNeeds = firstRow + chipsHeight + size + gap + zoomLong + gap + nearHeight + creditHeight
    val feedBeside = wide || stackedNeeds > height
    val feed = if (wide) sideFeed else measure(Slot.FEED, if (feedBeside) between else room)
    val rowHeight = maxOf(firstRow, if (feedBeside) feed?.height ?: 0 else 0, if (wide) chipsHeight else 0)
    val topStart = if (wide) rowHeight else rowHeight + chipsHeight
    val topEnd = if (feedBeside) topStart else topStart + (feed?.height ?: 0)

    // The end column. The zoom pair stands on Near me, or lies beside it.
    val mainBottom = if (wide) height else height - creditHeight
    val zoom = measure(Slot.ZOOM, maxHeight = maxOf(size, mainBottom - nearHeight - gap - topEnd - gap))
    val zoomStands = zoom != null && zoom.height > zoom.width
    val nearWidth = near?.width ?: 0
    val controlsWidth = if (zoomStands || zoom == null) nearWidth else nearWidth + gap + zoom.width

    // The start. The pill keeps its folded place above the legend, or moves down to the last row.
    // A feed label wide enough to reach over them pushes both down.
    val startTop = if (width - margin - (feed?.width ?: 0) < margin + pillWidth + gap) topEnd else topStart
    val legendRoom = mainBottom - startTop - gap
    val pillLow = pill != null && (wide || (credit != null && legendRoom - size - gap < size))
    val besideLegend = if (wide) (if (pill != null) pill.width + gap else 0) + (if (credit != null) credit.width + gap else 0) else 0
    val legend = measure(
        Slot.LEGEND,
        maxWidth = room - controlsWidth - gap - besideLegend,
        maxHeight = maxOf(size, if (pill == null || pillLow) legendRoom else legendRoom - size - gap),
    )

    layout(width, height) {
        val end = width - margin
        val addX = end - (add?.width ?: 0)
        if (wide) {
            chips?.placeRelative(margin + (search?.width ?: 0), (rowHeight - chips.height) / 2)
        } else {
            chips?.placeRelative(0, rowHeight)
        }
        add?.placeRelative(addX, 0)
        feed?.let { if (feedBeside) it.placeRelative(addX - gap - it.width, 0) else it.placeRelative(end - it.width, topStart) }

        val nearY = mainBottom - nearHeight
        near?.placeRelative(end - near.width, nearY)
        if (zoom != null) {
            if (zoomStands) zoom.placeRelative(end - zoom.width, nearY - gap - zoom.height) else zoom.placeRelative(end - nearWidth - gap - zoom.width, mainBottom - zoom.height)
        }
        credit?.placeRelative(if (wide) end - controlsWidth - gap - credit.width else end - credit.width, height - credit.height)

        val legendX = if (wide && pill != null) margin + pill.width + gap else margin
        val legendY = mainBottom - (legend?.height ?: 0)
        val pillY = if (pill == null) {
            0
        } else if (pillLow) {
            height - pill.height
        } else {
            val free = legendY - gap - (startTop + gap)
            (startTop + gap + (free - pill.height) / 2).coerceAtLeast(startTop + gap)
        }
        // Open, the pill may need the legend's place. The legend steps aside until it folds.
        val covered = pill != null && !wide && pillY < legendY + (legend?.height ?: 0) && pillY + pill.height > legendY
        if (!covered) legend?.placeRelative(legendX, legendY)
        pill?.placeRelative(margin, pillY)
        // The open search shows its matches over the rest.
        search?.placeRelative(margin, 0, zIndex = 1f)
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

/**
 * The map legend. For a property with a published scale, its fixed step swatches with their edges,
 * the guideline marked and a caption. The WHO scale names the averaging. For the rest, the viridis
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
) {
    val units = LocalDiscoverUnits.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val unit = unitLabel(property, units)
    val title = "${property.shownLabel()}  $unit"
    when (scale) {
        is CellScale.Steps -> {
            val steps = scale.scale
            val who = steps.who != null
            val caption = when {
                !who -> strings.stepsTitle
                window == FeedWindow.DAY -> strings.whoCaptionDay
                else -> strings.whoCaptionCompared
            }
            val spoken = buildString {
                append("${property.shownLabel()} $unit. $caption. ")
                for (i in 0 until steps.size) {
                    val upTo = steps.rangeOf(i).second?.let { edgeLabel(steps, it, property, units) }
                    append(strings.whoStepSpoken(strings.stepName(steps, i), upTo, unit)).append(". ")
                }
            }
            val info = when {
                who && daily -> strings.whoInfoReal
                who -> strings.whoInfo
                daily -> strings.stepsInfoReal
                else -> strings.stepsInfo
            }
            LegendCard(property.shownLabel(), title, { StepStrip(steps) }, spoken, info.from(sources), infoButton) {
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
                Spacer(Modifier.height(2.dp))
                RampStrip(ramp)
                Spacer(Modifier.height(2.dp))
                Row(Modifier.fillMaxWidth()) {
                    Text(low, style = MaterialTheme.typography.labelSmall, color = muted)
                    Spacer(Modifier.weight(1f))
                    Text(high, style = MaterialTheme.typography.labelSmall, color = muted)
                }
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
        Spacer(Modifier.height(2.dp))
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
                    val name = labelText.measure(inner)
                    val bar = colors.measure(inner)
                    val inset = FloatingControl.Inset.roundToPx()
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

/** The gradient of a property without a health scale, lowest first, as the map colours it. */
@Composable
private fun RampStrip(colors: List<Color>) {
    Box(Modifier.fillMaxWidth().height(8.dp).clip(SwatchShape).background(Brush.horizontalGradient(colors)))
}

/** The map and data credits. The map's folds away after a while, the data's stays. */
@Composable
private fun Attribution(strings: DiscoverStrings, open: Boolean, infoButton: @Composable (InfoText, Modifier) -> Unit) {
    val uri = LocalUriHandler.current
    FloatingSurface(shape = FloatingControl.SmallShape) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 10.dp)) {
            if (open) {
                FitText(strings.osm, Modifier.weight(1.3f, fill = false), style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.width(8.dp))
            }
            // The data stays credited while the map is on screen, and opens the OpenAQ licenses.
            Box(
                Modifier.weight(1f, fill = false)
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
