package space.opensensor.discover

import androidx.compose.foundation.background
import androidx.compose.foundation.border
import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.heightIn
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.statusBarsPadding
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.layout.wrapContentSize
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.lazy.items
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.shape.CircleShape
import androidx.compose.foundation.shape.RoundedCornerShape
import androidx.compose.foundation.verticalScroll
import androidx.compose.material3.BottomSheetScaffold
import androidx.compose.material3.Button
import androidx.compose.material3.FilterChip
import androidx.compose.material3.HorizontalDivider
import androidx.compose.material3.Icon
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.OutlinedButton
import androidx.compose.material3.SheetValue
import androidx.compose.material3.Text
import androidx.compose.material3.TextButton
import androidx.compose.material3.minimumInteractiveComponentSize
import androidx.compose.material3.rememberBottomSheetScaffoldState
import androidx.compose.material3.rememberBottomSheetState
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.DisposableEffect
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.produceState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.runtime.rememberUpdatedState
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.draw.clip
import androidx.compose.ui.graphics.Brush
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextDecoration
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import org.maplibre.spatialk.geojson.Position
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.FloatingIconButton
import space.opensensor.designsystem.FloatingSurface
import space.opensensor.designsystem.LocalReduceMotion
import space.opensensor.designsystem.MinTouchSpacing
import space.opensensor.designsystem.MinTouchTarget
import space.opensensor.designsystem.MoodLegend
import space.opensensor.designsystem.MoodStrip
import space.opensensor.designsystem.Peacock
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PeacockIcon
import space.opensensor.designsystem.QcFlagLine
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.metricLabel
import space.opensensor.designsystem.moodLine
import space.opensensor.designsystem.moodWord
import space.opensensor.designsystem.notAvailableText
import space.opensensor.designsystem.peacockExpressionFor
import space.opensensor.designsystem.spokenAs
import space.opensensor.designsystem.spokenList
import space.opensensor.designsystem.spokenValues
import space.opensensor.designsystem.swatchBorderColor
import space.opensensor.designsystem.touchTarget
import space.opensensor.family.air.PublicSummary
import space.opensensor.family.air.citesWho
import space.opensensor.family.air.hasWhoLine
import space.opensensor.family.air.rangeOf
import space.opensensor.family.air.stepOf
import space.opensensor.family.air.who
import space.opensensor.map.BaseMap
import space.opensensor.map.LocalMapNetwork
import space.opensensor.map.MapZoom
import space.opensensor.map.NearMeButton
import space.opensensor.map.Place
import space.opensensor.map.PlaceSearchField
import space.opensensor.map.ZoomControls
import space.opensensor.map.countryName
import space.opensensor.map.moveCamera
import space.opensensor.map.rememberMapStyle
import space.opensensor.map.rememberNearMe
import space.opensensor.model.HealthScale
import space.opensensor.publicfeed.CellRow
import space.opensensor.publicfeed.CellScale
import space.opensensor.publicfeed.FeedProperty
import space.opensensor.publicfeed.FeedWindow
import space.opensensor.publicfeed.H3Index
import space.opensensor.publicfeed.SequentialRamp
import space.opensensor.publicfeed.StepScale
import space.opensensor.settings.DetailLevel
import space.opensensor.units.UnitFormatter
import space.opensensor.units.UnitSystem
import space.opensensor.units.decimal

// Tall enough for the chart, so it stays in sight while the sheet is down and the map is explored.
internal val PEEK_HEIGHT = 200.dp

// A city and its surroundings, after a place search.
private const val PLACE_ZOOM = 9.0

// A neighbourhood, after an own Thing is picked from the sheet list.
private const val OWN_ZOOM = 13.0

// Zoom steps into an own Things cluster badge on a tap.
private const val OWN_CLUSTER_STEP = 2

/**
 * The Discover map, first screen at the Simple level (docs/devices-and-discovery.md, "First screen
 * at the Simple level"). Zero taps shows the map, the metric and window chips, the legend, the
 * feed label and the sheet at peek height. Explanations sit behind info buttons.
 *
 * While the Settings switch ([LocalMapNetwork]) is off the basemap is a plain paper background and no
 * request leaves the phone. The copy comes from this module's Compose resources. [infoButton] lets the host reuse its own info affordance. [units] is
 * the host's resolved Settings choice (METRIC or IMPERIAL). It changes labels only, never the scale.
 * [level] is the host's Settings detail level. Simple speaks in moods, Detailed and Developer show the WHO scale.
 * The public readings follow the same switch through [followPhone], the one wiring both apps use.
 */
@Composable
fun DiscoverScreen(
    controller: DiscoverController,
    level: DetailLevel,
    onAddSensor: () -> Unit,
    modifier: Modifier = Modifier,
    infoButton: @Composable (InfoText, Modifier) -> Unit = { info, m -> DefaultInfoButton(info, m) },
    units: UnitSystem = UnitSystem.METRIC,
) {
    val (now, strings) = datedStrings()
    val formatter = remember(units) { UnitFormatter(units) }
    CompositionLocalProvider(LocalDiscoverUnits provides formatter) {
        DiscoverContent(controller, strings, now, level == DetailLevel.SIMPLE, onAddSensor, modifier, infoButton)
    }
}

/**
 * A minute clock, so the age of an own reading and of the kept public data moves on, with the one
 * catalogue of both apps (composeResources/values/strings.xml). The copy takes its year from the same
 * clock, so a date of last year gains its year at New Year while the screen stays open.
 */
@Composable
internal fun datedStrings(clock: () -> Long = ::nowEpochMillis): Pair<Long, DiscoverStrings> {
    val now by produceState(clock()) {
        while (true) {
            delay(60_000)
            value = clock()
        }
    }
    return now to discoverStrings(localDay(now).year)
}

@Composable
private fun DiscoverContent(
    controller: DiscoverController,
    strings: DiscoverStrings,
    now: Long,
    simple: Boolean,
    onAddSensor: () -> Unit,
    modifier: Modifier,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
) {
    val state by controller.state.collectAsState()
    // Every info sheet of the feed label and the legend ends with where the map's data comes from (#273).
    val sources = sourceLines(state, strings, now)
    val sourcedInfo: @Composable (InfoText, Modifier) -> Unit = { info, m -> infoButton(info.copy(body = info.body + sources), m) }
    val paper = MaterialTheme.colorScheme.surfaceContainerLow
    val ink = MaterialTheme.colorScheme.onSurface
    val styleJson = rememberMapStyle(paper)
    val scope = rememberCoroutineScope()
    val sheet = rememberBottomSheetScaffoldState(rememberBottomSheetState(SheetValue.PartiallyExpanded, setOf(SheetValue.PartiallyExpanded, SheetValue.Expanded)))
    var showAll by rememberSaveable { mutableStateOf(false) }
    // Off empties the list, so Back does not first close a list nobody sees.
    LaunchedEffect(state.publicSensors) { if (state.publicSensors == false) showAll = false }
    // The chart bar being touched or pinned. It filters the map and the list (a cross filter).
    var highlight by remember { mutableStateOf<ValueBand?>(null) }
    // Bumped to let go of a pinned bar, when the map is tapped outside any area.
    var clearSignal by remember { mutableStateOf(0) }
    // Where the map moves next for an own Thing, its pin from the list or a cluster badge tapped.
    // Null zoom steps in from the current one.
    var ownMove by remember { mutableStateOf<Pair<Position, Double?>?>(null) }
    fun expand() = scope.launch { catchingNonCancel { sheet.bottomSheetState.expand() } }
    fun peek() = scope.launch { catchingNonCancel { sheet.bottomSheetState.partialExpand() } }

    // Back, the Android predictive back or the iOS edge swipe, first returns an open sheet to peek.
    // Navigation Event runs the newest handler first, so this wins over the shell's NavDisplay.
    // A sheet dragged up or showing the full list also counts as open, even with nothing selected.
    // The full list opened from an area goes back to that area first.
    val sheetOpen = sheet.bottomSheetState.targetValue == SheetValue.Expanded
    NavigationBackHandler(
        state = rememberNavigationEventState(NavigationEventInfo.None),
        isBackEnabled = state.selected != null || showAll || sheetOpen,
        onBackCompleted = {
            if (showAll && state.selected != null) {
                showAll = false
            } else {
                controller.selectCell(null)
                showAll = false
                peek()
            }
        },
    )
    val reduceMotion = LocalReduceMotion.current

    BottomSheetScaffold(
        modifier = modifier,
        scaffoldState = sheet,
        sheetPeekHeight = PEEK_HEIGHT,
        sheetDragHandle = {
            SheetHandle(open = sheetOpen, strings = strings, onToggle = { if (sheetOpen) peek() else expand() })
        },
        sheetContent = {
            SheetContent(
                state = state,
                strings = strings,
                simple = simple,
                showAll = showAll,
                infoButton = infoButton,
                onAddSensor = { controller.dismissFirstRun(); onAddSensor() },
                onExplore = { controller.dismissFirstRun() },
                onPickProperty = { id -> controller.selectProperty(id); showAll = false; peek() },
                onShowProperty = controller::selectProperty,
                onRetry = controller::retryWindows,
                onRetryLoad = controller::retry,
                onTurnOn = controller::turnOnPublicSensors,
                onPickCell = { hex -> controller.selectCell(hex) },
                onPickOwn = { pin ->
                    ownMove = Position(longitude = pin.lng, latitude = pin.lat) to OWN_ZOOM
                    peek()
                },
                highlight = highlight,
                clearSignal = clearSignal,
                onHighlight = { highlight = it },
                now = now,
            )
        },
    ) {
        Box(Modifier.fillMaxSize()) {
            val start = state.start
            val style = styleJson
            if (start != null && style != null) {
                val selectedHex = state.selected?.let { H3Index.toHex(it.h3) }
                val nearMe = rememberNearMe()
                // A rotation rebuilds the map. It resumes at the last camera, not the region fit.
                val mapStart = remember(start) { controller.resumeStart() ?: start }
                val mapState = rememberDiscoverMapState(
                    mapStart,
                    style,
                    state.geoJson,
                    selectedHex,
                    ink,
                    nearMe,
                    highlight,
                    ownGeoJson = ownGeoJsonWithAges(state.own, state.ownGeoJson, now, strings),
                    ownTrackGeoJson = state.ownTrackGeoJson,
                    paper = paper,
                    onOwnCluster = { centre -> ownMove = centre to null },
                ) { hex ->
                    controller.selectCell(hex)
                    controller.dismissFirstRun()
                    showAll = false
                    if (hex != null) expand() else peek()
                }
                LaunchedEffect(ownMove) {
                    val (centre, zoom) = ownMove ?: return@LaunchedEffect
                    catchingNonCancel { mapState.moveCamera(centre, zoom ?: MapZoom.stepped(mapState.cameraPosition.zoom, OWN_CLUSTER_STEP), reduceMotion) }
                    ownMove = null
                }
                var attributionOpen by remember { mutableStateOf(true) }
                LaunchedEffect(Unit) {
                    delay(5_000)
                    attributionOpen = false
                }
                val shownAt = remember { nowEpochMillis() }
                // Screen readers name the map, the measurement it colours and the day its data runs to. Its gestures stay as
                // they are, the sheet's list reads each area.
                val mapLabel = mapName(state, strings)
                BaseMap(
                    modifier = Modifier.semantics { contentDescription = mapLabel },
                    state = mapState,
                    viewportInsets = PaddingValues(top = 120.dp, bottom = PEEK_HEIGHT),
                    fitOnce = (mapStart as? StartView.Region)?.bounds,
                    onCameraRest = controller::onCamera,
                    onMapClick = {
                        controller.selectCell(null)
                        clearSignal++
                        highlight = null
                        showAll = false
                        peek()
                    },
                    // The fit to the start region also moves the camera, so a move only counts
                    // as the first pan once the map has settled.
                    onMoved = { if (nowEpochMillis() - shownAt > 2_000) attributionOpen = false },
                )
                TopControls(
                    state = state,
                    strings = strings,
                    now = now,
                    infoButton = sourcedInfo,
                    onAddSensor = { controller.dismissFirstRun(); onAddSensor() },
                    onPlace = { place ->
                        scope.launch { mapState.moveCamera(Position(longitude = place.lng, latitude = place.lat), PLACE_ZOOM, reduceMotion) }
                    },
                    onProperty = controller::selectProperty,
                    onMore = { showAll = true; expand() },
                    modifier = Modifier.align(Alignment.TopStart),
                )
                // Off, there is no reading to pick a window for.
                if (state.publicSensors != false) {
                    WindowSlider(
                        window = state.window,
                        windows = state.windows,
                        strings = strings,
                        onWindow = controller::selectWindow,
                        modifier = Modifier.align(Alignment.CenterStart).padding(start = FloatingControl.Margin),
                        daily = state.daily,
                    )
                }
                Column(
                    Modifier.align(Alignment.BottomStart).fillMaxWidth().padding(start = 12.dp, end = 4.dp, bottom = PEEK_HEIGHT + 8.dp),
                    horizontalAlignment = Alignment.End,
                    verticalArrangement = Arrangement.spacedBy(MinTouchSpacing),
                ) {
                    Row(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.spacedBy(8.dp), verticalAlignment = Alignment.Bottom) {
                        val property = state.property
                        val scale = state.scale
                        // The legend takes all but the one control wide column, so a large font never
                        // pushes the controls off and the attribution never narrows the legend.
                        Box(Modifier.weight(1f)) {
                            if (property != null && scale != null) {
                                MapLegend(property, scale, state.window, strings, sourcedInfo, state.daily, simple)
                            }
                        }
                        Column(Modifier.padding(end = 8.dp).width(FloatingControl.Size), verticalArrangement = Arrangement.spacedBy(MinTouchSpacing)) {
                            ZoomControls(mapState)
                            NearMeButton(nearMe, mapState, controller::nearMeTarget)
                        }
                    }
                    // Under the legend and the controls, on its own line, at the end.
                    if (LocalMapNetwork.current) Attribution(strings, attributionOpen, infoButton)
                }
            }
        }
    }
}

/**
 * The sheet's top edge, a full width 48 dp strip. Dragging still works, a single tap opens the
 * sheet or returns it to peek. The chevron points where a tap moves it and the spoken name says so.
 */
@Composable
internal fun SheetHandle(open: Boolean, strings: DiscoverStrings, onToggle: () -> Unit) {
    val label = if (open) strings.sheetCollapse else strings.sheetExpand
    Box(
        Modifier.fillMaxWidth().height(MinTouchTarget)
            .clickable(role = Role.Button, onClick = onToggle)
            .semantics { contentDescription = label },
        contentAlignment = Alignment.Center,
    ) {
        Icon(if (open) DiscoverIcons.ExpandMore else DiscoverIcons.ExpandLess, contentDescription = null, tint = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun TopControls(
    state: DiscoverUiState,
    strings: DiscoverStrings,
    now: Long,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
    onAddSensor: () -> Unit,
    onPlace: (Place) -> Unit,
    onProperty: (String) -> Unit,
    onMore: () -> Unit,
    modifier: Modifier = Modifier,
) {
    // The search folds to one button at rest and opens into a field over the other top controls.
    var searching by rememberSaveable { mutableStateOf(false) }
    Column(modifier.fillMaxWidth().statusBarsPadding().padding(top = FloatingControl.Inset)) {
        Row(Modifier.fillMaxWidth().padding(horizontal = FloatingControl.Margin), verticalAlignment = Alignment.Top) {
            PlaceSearchField(
                open = searching,
                onOpenChange = { searching = it },
                onPlace = onPlace,
                modifier = if (searching) Modifier.weight(1f) else Modifier,
                noMatches = { text -> DiscoverStateMessage(text, PeacockExpression.CONFUSED, Modifier.padding(16.dp)) },
            )
            if (!searching) {
                Spacer(Modifier.weight(1f))
                FloatingIconButton(onClick = onAddSensor, contentDescription = strings.addSensor, primary = true) {
                    Icon(DiscoverIcons.Sensors, contentDescription = null)
                }
            }
        }
        if (searching) return@Column
        Row(
            Modifier.fillMaxWidth().horizontalScroll(rememberScrollState())
                .padding(horizontal = FloatingControl.Margin, vertical = FloatingControl.Inset),
            horizontalArrangement = Arrangement.spacedBy(8.dp),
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
        if (state.available && state.publicSensors == true) {
            Row(Modifier.align(Alignment.End).padding(end = FloatingControl.Margin)) { FeedLabel(state, strings, now, infoButton) }
        }
    }
}

/** The map's spoken name, with the measurement it colours and the day its data runs to. */
@Composable
internal fun mapName(state: DiscoverUiState, strings: DiscoverStrings): String =
    spokenList(listOfNotNull(strings.mapLabel, state.property?.shownLabel(), state.dataDate?.let { strings.dataTo(it) }), listSeparator())

/**
 * The feed on the map, OpenAQ, with the day its data runs to, or, while the network fails and the kept
 * copy is on screen, with that day and the age of the copy, so old data never reads as new. The info
 * button explains the feed and lists the sources.
 */
@Composable
internal fun FeedLabel(state: DiscoverUiState, strings: DiscoverStrings, now: Long, infoButton: @Composable (InfoText, Modifier) -> Unit) {
    val date = state.dataDate
    val cachedAt = state.cachedAtEpochMs
    val label = when {
        date == null -> strings.realInfo.title
        cachedAt != null -> strings.realCached(date, strings.ago(now - cachedAt))
        else -> strings.realDataTo(date)
    }
    FloatingSurface(shape = FloatingControl.SmallShape) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 12.dp)) {
            // On a narrow phone the label shrinks or ends in an ellipsis, the info button keeps its place.
            FitText(label, Modifier.weight(1f, fill = false), style = MaterialTheme.typography.labelLarge)
            infoButton(strings.realInfo, Modifier.touchTarget())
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
) {
    if (simple && scale.who != null) SimpleLegend(property, strings, infoButton) else Legend(property, scale, window, strings, infoButton, daily, simple)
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
    infoButton: @Composable (InfoText, Modifier) -> Unit,
    daily: Boolean,
    simple: Boolean,
) {
    val units = LocalDiscoverUnits.current
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val unit = unitLabel(property, units)
    FloatingSurface {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(max = LEGEND_MAX).padding(start = 10.dp)) {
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
                    Column(Modifier.weight(1f).padding(vertical = 8.dp).clearAndSetSemantics { contentDescription = spoken }) {
                        FitText("${property.shownLabel()}  $unit", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(2.dp))
                        StepBar(steps, property, strings)
                        Spacer(Modifier.height(2.dp))
                        Text(caption, style = MaterialTheme.typography.labelSmall, color = muted)
                    }
                    val info = when {
                        who && daily -> strings.whoInfoReal
                        who -> strings.whoInfo
                        daily -> strings.stepsInfoReal
                        else -> strings.stepsInfo
                    }
                    infoButton(info, Modifier.touchTarget())
                }
                is CellScale.Relative -> {
                    val low = scale.percentile.low
                    val high = scale.percentile.high
                    // Read as one item, label and unit, low, high and the note. The gradient is decorative.
                    Column(Modifier.weight(1f).padding(vertical = 8.dp).semantics(mergeDescendants = true) {}) {
                        FitText("${property.shownLabel()}  $unit", style = MaterialTheme.typography.labelMedium)
                        Spacer(Modifier.height(4.dp))
                        Box(
                            Modifier.fillMaxWidth().height(8.dp).clip(RoundedCornerShape(4.dp))
                                .background(Brush.horizontalGradient(SequentialRamp.stops.map { Color(it) })),
                        )
                        Spacer(Modifier.height(2.dp))
                        Row(Modifier.fillMaxWidth()) {
                            Text(formatValue(low, property, units), style = MaterialTheme.typography.labelSmall, color = muted)
                            Spacer(Modifier.weight(1f))
                            Text(formatValue(high, property, units), style = MaterialTheme.typography.labelSmall, color = muted)
                        }
                        Text(strings.noHealthScale, style = MaterialTheme.typography.labelSmall, color = muted)
                    }
                    infoButton(if (daily) strings.scaleInfoReal else strings.scaleInfo, Modifier.touchTarget())
                }
            }
        }
    }
}

// A 212 dp scale, its start inset and the info button. Narrower when the map controls need the room.
private val LEGEND_MAX = 270.dp

/** The Simple legend. The six moods with their colours, the property as title, no numbers. */
@Composable
private fun SimpleLegend(property: FeedProperty, strings: DiscoverStrings, infoButton: @Composable (InfoText, Modifier) -> Unit) {
    FloatingSurface {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.widthIn(max = LEGEND_MAX).padding(start = 10.dp)) {
            MoodLegend(Modifier.weight(1f).padding(vertical = 8.dp), title = property.shownLabel())
            infoButton(strings.moodInfo, Modifier.touchTarget())
        }
    }
}

/** A small swatch in step [i]'s colour and its name, so the step never rests on colour alone. */
@Composable
private fun StepLabel(scale: StepScale, i: Int, strings: DiscoverStrings, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically) {
        Box(
            Modifier.size(12.dp).clip(RoundedCornerShape(3.dp)).background(Color(scale.colors[i]))
                .border(1.dp, swatchBorderColor(MaterialTheme.colorScheme), RoundedCornerShape(3.dp)),
        )
        Spacer(Modifier.width(6.dp))
        Text(strings.stepName(scale, i), style = MaterialTheme.typography.bodyMedium)
    }
}

@Composable
private fun Attribution(strings: DiscoverStrings, open: Boolean, infoButton: @Composable (InfoText, Modifier) -> Unit) {
    val uri = LocalUriHandler.current
    FloatingSurface(shape = FloatingControl.SmallShape) {
        Row(verticalAlignment = Alignment.CenterVertically, modifier = Modifier.padding(start = 10.dp)) {
            if (open) {
                Text(strings.osm, style = MaterialTheme.typography.labelSmall)
                Spacer(Modifier.width(8.dp))
            }
            // The data stays credited while the map is on screen, and opens the OpenAQ licenses.
            Text(
                strings.dataOpenAq,
                style = MaterialTheme.typography.labelSmall,
                textDecoration = TextDecoration.Underline,
                // A 48 dp touch target around the small label.
                modifier = Modifier.clickable(role = Role.Button) { runCatching { uri.openUri(OPENAQ_LICENSES) } }
                    .minimumInteractiveComponentSize()
                    .wrapContentSize(),
            )
            infoButton(strings.mapInfo, Modifier.touchTarget())
        }
    }
}

/** Where the data attribution leads, the licenses of the OpenAQ data. */
private const val OPENAQ_LICENSES = "https://docs.openaq.org/resources/licenses"

@Composable
internal fun SheetContent(
    state: DiscoverUiState,
    strings: DiscoverStrings,
    simple: Boolean,
    showAll: Boolean,
    infoButton: @Composable (InfoText, Modifier) -> Unit,
    onAddSensor: () -> Unit,
    onExplore: () -> Unit,
    onPickProperty: (String) -> Unit,
    onShowProperty: (String) -> Unit,
    onRetry: () -> Unit,
    onRetryLoad: () -> Unit,
    onTurnOn: () -> Unit,
    onPickCell: (String) -> Unit,
    onPickOwn: (OwnPin) -> Unit,
    highlight: ValueBand?,
    clearSignal: Int,
    onHighlight: (ValueBand?) -> Unit,
    now: Long,
) {
    Column(Modifier.fillMaxWidth().heightIn(min = PEEK_HEIGHT - 24.dp).padding(horizontal = 20.dp).padding(bottom = 24.dp)) {
        val body = state.sheetBody(showAll, simple)
        when (body) {
            SheetBody.UNAVAILABLE -> DiscoverStateMessage(strings.unavailable, PeacockExpression.CONCERNED)
            SheetBody.ALL_PROPERTIES -> AllProperties(state, strings, onPickProperty)
            SheetBody.SIMPLE_CELL -> SimpleCellDetail(state, strings, now, onShowProperty, onRetry)
            SheetBody.CELL -> CellDetail(state.selected!!, state, strings, now, clearSignal, onHighlight, onShowProperty)
            SheetBody.PUBLIC_OFF -> PublicOff(strings.publicOff, strings.publicTurnOn, onTurnOn)
            SheetBody.LOAD_FAILED -> LoadFailed(strings, onRetryLoad)
            SheetBody.FIRST_RUN -> FirstRunCard(state, strings, onAddSensor, onExplore)
            SheetBody.IN_VIEW -> InView(state, strings, simple, now, highlight, clearSignal, onHighlight, onPickCell)
        }
        if (body.listsOwn) OwnList(state.own, state.ownStatus, now, strings, simple, onPickOwn)
    }
}

internal enum class SheetBody { UNAVAILABLE, ALL_PROPERTIES, SIMPLE_CELL, CELL, PUBLIC_OFF, LOAD_FAILED, FIRST_RUN, IN_VIEW }

/**
 * Whether the sheet lists the own Things under its body. The map draws their pins in every state,
 * so every body that is not a cell or the property list lists them for screen readers.
 */
internal val SheetBody.listsOwn: Boolean
    get() = this == SheetBody.UNAVAILABLE || this == SheetBody.PUBLIC_OFF || this == SheetBody.LOAD_FAILED || this == SheetBody.FIRST_RUN || this == SheetBody.IN_VIEW

/**
 * What the sheet shows. Public sensors off comes before a property list left open, which would be empty.
 * A failed load comes before the first run card, so a first open without a network still shows the error
 * and its Retry.
 */
internal fun DiscoverUiState.sheetBody(showAll: Boolean, simple: Boolean): SheetBody = when {
    !available -> SheetBody.UNAVAILABLE
    publicSensors == false -> SheetBody.PUBLIC_OFF
    showAll -> SheetBody.ALL_PROPERTIES
    selected != null && simple -> SheetBody.SIMPLE_CELL
    selected != null -> SheetBody.CELL
    loadFailed -> SheetBody.LOAD_FAILED
    firstRun -> SheetBody.FIRST_RUN
    else -> SheetBody.IN_VIEW
}

/**
 * "Show public sensors" is off. Says so, with a button that turns it on. No request was made. It
 * scrolls, so the button stays in reach at a large font on a short screen.
 */
@Composable
internal fun PublicOff(message: String, action: String, onTurnOn: () -> Unit) = Column(Modifier.verticalScroll(rememberScrollState())) {
    DiscoverStateMessage(message, PeacockExpression.SLEEPING, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
    Spacer(Modifier.height(12.dp))
    Button(onClick = onTurnOn) { FitText(action) }
}

/** The feed could not be read. An error with Retry, never a stand in value in its place. */
@Composable
private fun LoadFailed(strings: DiscoverStrings, onRetry: () -> Unit) {
    Row(verticalAlignment = Alignment.CenterVertically) {
        DiscoverStateMessage(strings.loadFailed, PeacockExpression.CONCERNED, Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite })
        Spacer(Modifier.width(8.dp))
        TextButton(onClick = onRetry) { Text(strings.retry) }
    }
}

@Composable
private fun CoverageText(state: DiscoverUiState, strings: DiscoverStrings) {
    coverageLine(state, strings)?.let { Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant) }
}

/** What is known of the areas in view. */
internal enum class ViewContent { LOADING, EMPTY, AREAS }

internal val DiscoverUiState.viewContent: ViewContent
    get() = when {
        rows.isNotEmpty() -> ViewContent.AREAS
        loading -> ViewContent.LOADING
        else -> ViewContent.EMPTY
    }

/** "Data covers Ghana, Egypt", from the feed's own cells. Null while they are not known. */
@Composable
private fun coverageLine(state: DiscoverUiState, strings: DiscoverStrings): String? {
    if (state.covered.isEmpty()) return null
    val names = state.covered.take(COVERED_SHOWN).map { countryName(it, strings.language) }
    return strings.covers(spokenList(names, listSeparator()), more = state.covered.size > COVERED_SHOWN)
}

private const val COVERED_SHOWN = 3

/**
 * The first run card. Its line says what the map has. Loading, no public data here with the countries
 * the data covers, or the areas on the map, "near you" only when one is ([DiscoverUiState.nearYou]).
 */
@Composable
internal fun FirstRunCard(state: DiscoverUiState, strings: DiscoverStrings, onAddSensor: () -> Unit, onExplore: () -> Unit) {
    val content = state.viewContent
    val (line, expression) = when (content) {
        ViewContent.LOADING -> strings.loading to PeacockExpression.WORKING
        ViewContent.EMPTY -> strings.noAreas to PeacockExpression.CONFUSED
        ViewContent.AREAS -> (if (state.nearYou) strings.firstRunNear else strings.firstRunLine) to PeacockExpression.WELCOME
    }
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Peacock(size = 80.dp, expression = expression)
        // Read out when the areas arrive or turn out to be none.
        Column(Modifier.weight(1f).semantics { liveRegion = LiveRegionMode.Polite }) {
            Text(line, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
            if (content == ViewContent.EMPTY) CoverageText(state, strings)
        }
    }
    Spacer(Modifier.height(12.dp))
    Row(horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        Button(onClick = onAddSensor) { Text(strings.addSensor) }
        OutlinedButton(onClick = onExplore) { Text(strings.explore) }
    }
}

@Composable
private fun freshness(strings: DiscoverStrings, freshness: Freshness?): String? = when (freshness) {
    null -> null
    Freshness.Stale -> strings.stale
    Freshness.Recent -> strings.updatedRecently
    is Freshness.HoursAgo -> strings.updatedHoursAgo(freshness.hours)
    is Freshness.DataTo -> strings.dataTo(freshness.day)
}

@Composable
private fun InView(
    state: DiscoverUiState,
    strings: DiscoverStrings,
    simple: Boolean,
    reference: Long,
    highlight: ValueBand?,
    clearSignal: Int,
    onHighlight: (ValueBand?) -> Unit,
    onPickCell: (String) -> Unit,
) {
    val property = state.property
    val values = property?.let { p -> state.rows.mapNotNull { it.mean(p.id) } }.orEmpty()
    val health = state.scale.who
    if (state.viewContent == ViewContent.LOADING) {
        // Read out when the areas arrive or fail to, while the user waits.
        DiscoverStateMessage(strings.loading, PeacockExpression.WORKING, Modifier.semantics { liveRegion = LiveRegionMode.Polite })
        return
    }
    if (state.viewContent == ViewContent.EMPTY) {
        Column(Modifier.semantics { liveRegion = LiveRegionMode.Polite }) {
            DiscoverStateMessage(strings.noAreas, PeacockExpression.CONFUSED)
            CoverageText(state, strings)
        }
        return
    }
    // The chart comes first, so the peeking sheet shows it while the map is explored. Text follows.
    val units = LocalDiscoverUnits.current
    if (property != null && values.size >= 2) {
        if (!simple) {
            ChartTitle(property, strings, state)
            Spacer(Modifier.height(8.dp))
            SpreadChart(values, property, state.scale, strings, clearSignal = clearSignal, onHighlight = onHighlight)
            Spacer(Modifier.height(12.dp))
        } else if (health != null) {
            // Simple. Areas per mood, no axis. A property without the WHO scale shows no chart, no mood is invented.
            ChartTitle(property, strings, state)
            Spacer(Modifier.height(8.dp))
            SimpleSpread(values, health, strings, highlight, onHighlight)
            Spacer(Modifier.height(12.dp))
        }
    }
    Text(strings.areasInView(state.rows.size), style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    freshness(strings, state.inViewFreshness(reference))?.let {
        Text(it, style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
    property ?: return
    Spacer(Modifier.height(12.dp))
    HorizontalDivider()
    // The list follows the chart's touched or pinned bar, like the map.
    val sorted = state.rows
        .filter { r -> r.mean(property.id)?.let { highlight == null || it in highlight } == true }
        .sortedByDescending { it.mean(property.id) }
    val say = spokenValues()
    LazyColumn(Modifier.heightIn(max = 360.dp)) {
        items(sorted, key = { it.h3 }) { row ->
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onPickCell(H3Index.toHex(row.h3)) }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                val value = row.mean(property.id)!!
                val steps = (state.scale as? CellScale.Steps)?.scale
                val step = steps?.stepOf(value)
                val mood = if (simple) steps?.who?.stepOf(value) else null
                rowColour(state.scale, value, simple)?.let {
                    Box(Modifier.size(14.dp).clip(CircleShape).background(Color(it)))
                    Spacer(Modifier.width(12.dp))
                }
                Column(Modifier.weight(1f)) {
                    val shown = "${formatMean(value, property, units)} ${unitLabel(property, units)}"
                    Text(shown, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.spokenAs(shown, say(shown)))
                    val stepText = if (mood != null) moodWord(mood) else step?.takeIf { steps.namesSteps(simple) }?.let { strings.stepName(steps, it) }
                    if (stepText != null) Text(stepText, style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                }
                Text(strings.sensors(row.devices), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}

/**
 * The colour of the dot before an area's [value]. Null for a scale whose steps [simple] can put neither
 * a mood nor a name to, since a step colour never stands alone.
 */
internal fun rowColour(scale: CellScale?, value: Double, simple: Boolean): Int? {
    val steps = (scale as? CellScale.Steps)?.scale
    if (simple && steps != null && steps.who == null && !steps.namesSteps(simple = true)) return null
    return scale?.color(value) ?: SequentialRamp.stops.first()
}

/**
 * The user's own fixed Things, the list alternative to their pins for TalkBack and VoiceOver (#226).
 * Each row names the Thing, its newest reading on this phone and Live or the reading's age (#273),
 * read as one item. A tap moves the map to its cell. Nothing shows without own Things. Above [simple] a
 * reading with rows flagged by the stored checks gets one flag line with an info icon, and Simple shows
 * the mean of the rows that passed, no value when none did (#91).
 */
@Composable
private fun OwnList(own: List<OwnPin>, status: Map<String, OwnStatus>, now: Long, strings: DiscoverStrings, simple: Boolean, onPick: (OwnPin) -> Unit) {
    if (own.isEmpty()) return
    val ink = MaterialTheme.colorScheme.onSurface
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val units = LocalDiscoverUnits.current
    val say = spokenValues()
    Spacer(Modifier.height(16.dp))
    Text(strings.ownHeading, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    own.forEach { pin ->
        val name = pin.thing.name.ifBlank { strings.ownUnnamed }
        val label = strings.ownShow(name)
        val thingStatus = status[pin.thing.key]
        val latest = thingStatus?.reading
        val mean = latest?.let { if (simple) it.passedMean else it.mean }
        val value = if (latest == null || mean == null) null else units.formatAverage(mean.decimal(), latest.metric.unit, latest.metric.decimals, latest.metric.healthScale?.edges.orEmpty())
        val metric = latest?.metric
        val metricName = metric?.let { metricLabel(it) }

        fun line(value: String) = "$metricName $value ${units.unit(metric?.unit.orEmpty())}".trimEnd()
        val flags = if (simple) 0 else latest?.flags ?: 0
        val freshness = ownFreshness(thingStatus, now)
        Row(
            Modifier.fillMaxWidth().heightIn(min = 48.dp)
                .clickable(role = Role.Button, onClickLabel = label) { onPick(pin) }
                .semantics(mergeDescendants = true) {}
                .padding(vertical = 10.dp),
            verticalAlignment = Alignment.CenterVertically,
        ) {
            // The pin as the map draws it, a light dot ringed in ink.
            Box(Modifier.size(14.dp).clip(CircleShape).background(MaterialTheme.colorScheme.surfaceContainerLow).border(3.dp, ink, CircleShape))
            Spacer(Modifier.width(12.dp))
            Column(Modifier.weight(1f)) {
                Text(name, style = MaterialTheme.typography.bodyLarge)
                if (value != null) Text(line(value), style = MaterialTheme.typography.bodyMedium, color = muted, modifier = Modifier.spokenAs(line(value), line(say(value))))
                if (flags != 0) QcFlagLine(flags, color = muted)
            }
            when (freshness) {
                // Live in ink with a solid dot, never the brand blue, which marks a selection.
                OwnFreshness.Live -> Row(Modifier.padding(start = 8.dp), verticalAlignment = Alignment.CenterVertically) {
                    Box(Modifier.size(8.dp).clip(CircleShape).background(ink))
                    Spacer(Modifier.width(6.dp))
                    FitText(strings.live, style = MaterialTheme.typography.labelLarge, fontWeight = FontWeight.Bold, color = ink)
                }
                is OwnFreshness.Ago -> FitText(
                    strings.ago(freshness.ageMs),
                    style = MaterialTheme.typography.labelLarge,
                    color = muted,
                    modifier = Modifier.padding(start = 8.dp),
                )
                OwnFreshness.None -> Unit
            }
        }
    }
}

/**
 * The sources lines the feed label and legend info sheets end with. The user's sensors, from this phone,
 * while any own pin is on the map, then the public feed with its data day and the age of the
 * kept copy while the network fails.
 */
@Composable
private fun sourceLines(state: DiscoverUiState, strings: DiscoverStrings, now: Long): List<String> {
    val own = if (state.own.isEmpty()) null else strings.sourcesOwn(state.newestOwnReadingS()?.let { localDay(it * 1000) })
    val feed = state.dataDate?.let { day -> strings.sourcesPublic(day, state.cachedAtEpochMs?.let { strings.ago(now - it) }) }
    return listOfNotNull(own, feed)
}

/**
 * Areas in view per mood, as wide as their count. Tapping a block filters the map and the list to
 * that mood, tapping it again lets go. Leaving the list, another measurement, or a pan that empties
 * the chosen mood lets go too, like the spread chart.
 */
@Composable
private fun SimpleSpread(values: List<Double>, health: HealthScale, strings: DiscoverStrings, highlight: ValueBand?, onHighlight: (ValueBand?) -> Unit) {
    val shown = stepBlocks(values, health).filter { it.weight > 0f }
    val captions = shown.map { strings.areaCount(it.weight.toInt()) }
    val bands = shown.map { b -> b.step?.let { stepBand(health, it) } }
    val selected = spreadSelection(bands, highlight)
    val release = rememberUpdatedState(onHighlight)
    DisposableEffect(health) { onDispose { release.value(null) } }
    // A chosen mood with no area left in view has no block to tap again, so it lets go by itself.
    LaunchedEffect(highlight, selected) { if (highlight != null && selected == null) release.value(null) }
    MoodStrip(
        blocks = shown,
        captions = captions,
        selected = selected,
        onBlock = { i -> onHighlight(spreadTap(bands, i, highlight)) },
        showWords = true,
    )
}

@Composable
private fun DiscoverStateMessage(text: String, expression: PeacockExpression, modifier: Modifier = Modifier) {
    Row(modifier, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PeacockIcon(expression, Modifier.size(48.dp))
        Text(text, Modifier.weight(1f), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

/** Label, unit and window over a chart, with an optional [trailing] note. */
@Composable
internal fun ChartTitle(property: FeedProperty, strings: DiscoverStrings, state: DiscoverUiState, trailing: String? = null, trailingSpoken: String? = trailing) {
    // One heading for the chart below, read as label, unit, window and the trailing note.
    Row(Modifier.semantics(mergeDescendants = true) { heading() }, verticalAlignment = Alignment.Bottom) {
        FitText("${property.shownLabel()}  ${unitLabel(property, LocalDiscoverUnits.current)}", style = MaterialTheme.typography.titleSmall)
        Spacer(Modifier.width(8.dp))
        Text(
            "${strings.avg}  ${windowLabel(state.window, strings, state.daily)}",
            style = MaterialTheme.typography.labelMedium,
            color = MaterialTheme.colorScheme.onSurfaceVariant,
            modifier = Modifier.weight(1f),
        )
        if (trailing != null) {
            Text(
                trailing,
                style = MaterialTheme.typography.labelMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.spokenAs(trailing, trailingSpoken ?: trailing),
            )
        }
    }
}

@Composable
private fun CellDetail(
    row: CellRow,
    state: DiscoverUiState,
    strings: DiscoverStrings,
    reference: Long,
    clearSignal: Int,
    onHighlight: (ValueBand?) -> Unit,
    onShowProperty: (String) -> Unit,
) {
    // Peek shows the chart with this area marked, so it stays in sight while the map is explored.
    // The headline, the device count and the other measurements follow.
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val property = state.property
        val units = LocalDiscoverUnits.current
        val stat = property?.let { row.stats[it.id] }
        val headline = stat?.mean
        val say = spokenValues()
        val headlineSteps = (state.scale as? CellScale.Steps)?.scale
        val headlineStep = headline?.let { headlineSteps?.stepOf(it) }
        if (property != null && headline != null) {
            val min = stat.min
            val max = stat.max
            fun span(value: (String) -> String) =
                if (min != null && max != null) "${strings.min} ${value(formatMean(min, property, units))}  ${strings.max} ${value(formatMean(max, property, units))}" else null
            ChartTitle(property, strings, state, span { it }, span(say))
            Spacer(Modifier.height(8.dp))
            SpreadChart(
                state.rows.mapNotNull { it.mean(property.id) },
                property,
                state.scale,
                strings,
                here = headline,
                hereMin = min,
                hereMax = max,
                clearSignal = clearSignal,
                onHighlight = onHighlight,
            )
            Spacer(Modifier.height(12.dp))
        }
        if (property != null && headline != null) {
            val unit = unitLabel(property, units)
            val label = property.shownLabel()
            Row(
                Modifier.clearAndSetSemantics {
                    contentDescription = "$label ${say(formatMean(headline, property, units))} $unit"
                    heading()
                },
            ) {
                Text(formatMean(headline, property, units), style = MaterialTheme.typography.headlineMedium, fontWeight = FontWeight.SemiBold, modifier = Modifier.alignByBaseline())
                Spacer(Modifier.width(6.dp))
                Text(unit, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
                Spacer(Modifier.width(10.dp))
                Text(label, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
            }
            // The step in words, beside its colour.
            if (headlineSteps != null && headlineStep != null) StepLabel(headlineSteps, headlineStep, strings, Modifier.padding(vertical = 2.dp))
        } else {
            Text(strings.notMeasured, style = MaterialTheme.typography.titleMedium)
        }
        val parts = listOfNotNull(
            strings.sensors(row.devices),
            freshness(strings, state.cellFreshness(row, reference)),
            strings.includesOwn.takeIf { state.includesOwn(row) },
        )
        Text(spokenList(parts, listSeparator()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        if (property != null && headline != null) {
            percentBelow(state.rows.mapNotNull { it.mean(property.id) }, headline)?.let {
                Text(strings.higherThan(it), style = MaterialTheme.typography.bodyMedium)
            }
        }
        val others = metricRanges(row, state.rows, state.dictionary).filter { it.property.id != property?.id || headline == null }
        if (others.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            Spacer(Modifier.height(4.dp))
            // Group by the dictionary category once the list gets long.
            val groups = if (others.size > 5) others.groupBy { it.property.category } else mapOf("" to others)
            groups.forEach { (category, ranges) ->
                if (category.isNotEmpty()) {
                    FitText(shownCategory(category), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp, bottom = 2.dp).semantics { heading() })
                }
                ranges.forEach { r -> RangeRow(r, strings) { onShowProperty(r.property.id) } }
            }
        }
    }
}

/**
 * The cell at the Simple level. Peacock and mood word beside the 24 hour value, or "n/a", one plain
 * line, then the mood of the last 7 days, 24 hours and hour. A property without a health scale
 * shows its number only. Other measurements are plain value rows.
 */
@Composable
private fun SimpleCellDetail(
    state: DiscoverUiState,
    strings: DiscoverStrings,
    reference: Long,
    onShowProperty: (String) -> Unit,
    onRetry: () -> Unit,
) {
    Column(Modifier.verticalScroll(rememberScrollState())) {
        val property = state.property
        val units = LocalDiscoverUnits.current
        val summary = property?.let { state.selectedSummary(it) }
        val headline = state.simpleHeadline()
        val separator = listSeparator()
        if (headline == SimpleHeadline.SHOWN && property != null && summary != null) {
            val unit = unitLabel(property, units)
            val value = summary.value?.let { formatMean(it, property, units) }
            val say = spokenValues()
            val shown = value ?: notAvailableText()
            val word = if (summary.scaled) moodWord(summary.step) else null
            val spoken = spokenList(listOfNotNull(word, property.shownLabel(), if (value != null) "${say(value)} $unit" else shown), separator)
            Row(
                Modifier.clearAndSetSemantics {
                    contentDescription = spoken
                    heading()
                },
                verticalAlignment = Alignment.CenterVertically,
            ) {
                if (summary.scaled) {
                    PeacockIcon(peacockExpressionFor(summary.step), Modifier.size(56.dp))
                    Spacer(Modifier.width(12.dp))
                }
                Column {
                    if (word != null) Text(word, style = MaterialTheme.typography.headlineSmall, fontWeight = FontWeight.SemiBold)
                    Row {
                        Text(shown, style = MaterialTheme.typography.titleLarge, modifier = Modifier.alignByBaseline())
                        if (value != null) {
                            Spacer(Modifier.width(6.dp))
                            Text(unit, style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
                        }
                        Spacer(Modifier.width(10.dp))
                        Text(property.shownLabel(), style = MaterialTheme.typography.titleMedium, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.alignByBaseline())
                    }
                }
            }
            if (summary.scaled) {
                Spacer(Modifier.height(4.dp))
                Text(moodLine(summary.step), style = MaterialTheme.typography.bodyMedium)
                Spacer(Modifier.height(12.dp))
                // One block per window the feed offers, oldest first, so OpenAQ shows 7 days and 24 hours.
                MoodStrip(summary.blocks, captions = PublicSummary.ORDER.filter { it in state.windows }.map { windowLabel(it, strings, state.daily) })
            }
        } else if (headline == SimpleHeadline.LOADING) {
            // The 24 hour row is still on its way. Neutral, no mood and no verdict yet.
            Text(
                strings.loading,
                style = MaterialTheme.typography.titleMedium,
                color = MaterialTheme.colorScheme.onSurfaceVariant,
                modifier = Modifier.semantics { liveRegion = LiveRegionMode.Polite },
            )
        } else if (headline == SimpleHeadline.FAILED) {
            // A read failed after its retries. Never "Not measured", since nothing says so.
            Row(verticalAlignment = Alignment.CenterVertically) {
                Text(
                    strings.readFailed,
                    style = MaterialTheme.typography.titleMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.weight(1f, fill = false).semantics { liveRegion = LiveRegionMode.Polite },
                )
                Spacer(Modifier.width(8.dp))
                TextButton(onClick = onRetry) { Text(strings.retry) }
            }
        } else {
            Text(strings.notMeasured, style = MaterialTheme.typography.titleMedium)
        }
        Spacer(Modifier.height(8.dp))
        // Sensors, freshness and the other values come from the 24 hour row, like the headline.
        val facts = state.simpleCellFacts()
        val parts = listOfNotNull(
            facts.devices?.let { strings.sensors(it) },
            freshness(strings, state.simpleFreshness(reference)),
            strings.includesOwn.takeIf { state.includesOwn(state.selected) },
        )
        if (parts.isNotEmpty()) Text(spokenList(parts, listSeparator()), style = MaterialTheme.typography.bodyMedium, color = MaterialTheme.colorScheme.onSurfaceVariant)
        val others = facts.others
        if (others.isNotEmpty()) {
            Spacer(Modifier.height(16.dp))
            HorizontalDivider()
            val say = spokenValues()
            others.forEach { (p, mean) ->
                Row(
                    Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onShowProperty(p.id) }.padding(vertical = 10.dp),
                    verticalAlignment = Alignment.CenterVertically,
                ) {
                    Text(p.shownLabel(), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f))
                    val shown = mean?.let { "${formatMean(it, p, units)} ${unitLabel(p, units)}" } ?: notAvailableText()
                    Text(shown, style = MaterialTheme.typography.bodyLarge, modifier = Modifier.spokenAs(shown, say(shown)))
                }
            }
        }
    }
}

@Composable
private fun AllProperties(state: DiscoverUiState, strings: DiscoverStrings, onPick: (String) -> Unit) = Column(Modifier.verticalScroll(rememberScrollState())) {
    Text(strings.allMeasurements, style = MaterialTheme.typography.titleMedium, modifier = Modifier.semantics { heading() })
    Spacer(Modifier.height(8.dp))
    // Grouped by the category the dictionary gives each property (Air, Weather, and so on).
    state.dictionary.groupBy { it.category }.forEach { (category, properties) ->
        FitText(shownCategory(category), style = MaterialTheme.typography.labelLarge, color = MaterialTheme.colorScheme.onSurfaceVariant, modifier = Modifier.padding(top = 12.dp, bottom = 4.dp).semantics { heading() })
        properties.forEach { p ->
            val count = state.rows.count { it.mean(p.id) != null }
            Row(
                Modifier.fillMaxWidth().heightIn(min = 48.dp).clickable(role = Role.Button) { onPick(p.id) }.padding(vertical = 10.dp),
                verticalAlignment = Alignment.CenterVertically,
            ) {
                Text(p.shownLabel(), style = MaterialTheme.typography.bodyLarge, modifier = Modifier.weight(1f), color = if (count == 0) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface)
                Text(strings.areasInView(count), style = MaterialTheme.typography.bodySmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
            }
        }
    }
}
