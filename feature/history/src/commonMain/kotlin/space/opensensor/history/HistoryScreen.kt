package space.opensensor.history

import androidx.compose.foundation.clickable
import androidx.compose.foundation.horizontalScroll
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.PaddingValues
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.foundation.layout.widthIn
import androidx.compose.foundation.lazy.LazyColumn
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.selection.selectableGroup
import androidx.compose.material3.FilledTonalButton
import androidx.compose.material3.FilterChip
import androidx.compose.material3.Icon
import androidx.compose.material3.IconButton
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Scaffold
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.LaunchedEffect
import androidx.compose.runtime.collectAsState
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.remember
import androidx.compose.runtime.saveable.rememberSaveable
import androidx.compose.runtime.setValue
import androidx.compose.runtime.withFrameNanos
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.layout.LayoutCoordinates
import androidx.compose.ui.layout.onPlaced
import androidx.compose.ui.layout.positionInParent
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.LiveRegionMode
import androidx.compose.ui.semantics.Role
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.liveRegion
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.stateDescription
import androidx.compose.ui.semantics.text
import androidx.compose.ui.text.AnnotatedString
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import androidx.navigationevent.NavigationEventInfo
import androidx.navigationevent.compose.NavigationBackHandler
import androidx.navigationevent.compose.rememberNavigationEventState
import kotlinx.datetime.TimeZone
import org.jetbrains.compose.resources.StringResource
import org.jetbrains.compose.resources.pluralStringResource
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.ChartAxes
import space.opensensor.data.history.Columns
import space.opensensor.data.history.HistoryColumn
import space.opensensor.data.history.HistoryPoint
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.data.history.HistoryWindow
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.localDateOf
import space.opensensor.designsystem.AppIcons
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardGap
import space.opensensor.designsystem.Eyebrow
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.FloatingControl
import space.opensensor.designsystem.InfoButton
import space.opensensor.designsystem.InfoContent
import space.opensensor.designsystem.InfoNote
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PeacockIcon
import space.opensensor.designsystem.QcFlagLine
import space.opensensor.designsystem.ScreenPadding
import space.opensensor.designsystem.SectionCard
import space.opensensor.designsystem.SegmentedChoice
import space.opensensor.designsystem.StatLine
import space.opensensor.designsystem.ThingTopBar
import space.opensensor.designsystem.drawnNumbers
import space.opensensor.designsystem.drawnParts
import space.opensensor.designsystem.drawnUnit
import space.opensensor.designsystem.drawnValue
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.metricLabel
import space.opensensor.designsystem.metricLabelRes
import space.opensensor.designsystem.pageSides
import space.opensensor.designsystem.pm25CorrectionInfo
import space.opensensor.designsystem.rangeText
import space.opensensor.designsystem.readsPlain
import space.opensensor.designsystem.spokenList
import space.opensensor.designsystem.spokenValues
import space.opensensor.designsystem.touchTarget
import space.opensensor.history.resources.Res
import space.opensensor.history.resources.history_average
import space.opensensor.history.resources.history_averages_only
import space.opensensor.history.resources.history_coverage
import space.opensensor.history.resources.history_covered
import space.opensensor.history.resources.history_current
import space.opensensor.history.resources.history_days
import space.opensensor.history.resources.history_dev_binned
import space.opensensor.history.resources.history_dev_points
import space.opensensor.history.resources.history_dev_raw
import space.opensensor.history.resources.history_dev_source
import space.opensensor.history.resources.history_dev_thing
import space.opensensor.history.resources.history_dev_tier
import space.opensensor.history.resources.history_dev_title
import space.opensensor.history.resources.history_dev_valid_rows
import space.opensensor.history.resources.history_earlier
import space.opensensor.history.resources.history_estimated
import space.opensensor.history.resources.history_estimated_time
import space.opensensor.history.resources.history_files_time
import space.opensensor.history.resources.history_from
import space.opensensor.history.resources.history_index_failed
import space.opensensor.history.resources.history_latest
import space.opensensor.history.resources.history_loading
import space.opensensor.history.resources.history_loading_short
import space.opensensor.history.resources.history_low_coverage
import space.opensensor.history.resources.history_no_readings
import space.opensensor.history.resources.history_no_readings_short
import space.opensensor.history.resources.history_no_value
import space.opensensor.history.resources.history_none_yet
import space.opensensor.history.resources.history_nothing_indexed
import space.opensensor.history.resources.history_other_format_files
import space.opensensor.history.resources.history_other_thing
import space.opensensor.history.resources.history_page_earlier
import space.opensensor.history.resources.history_page_later
import space.opensensor.history.resources.history_peak
import space.opensensor.history.resources.history_peak_value
import space.opensensor.history.resources.history_range_day
import space.opensensor.history.resources.history_range_month
import space.opensensor.history.resources.history_range_week
import space.opensensor.history.resources.history_range_year
import space.opensensor.history.resources.history_read_failed
import space.opensensor.history.resources.history_readings
import space.opensensor.history.resources.history_show_peak
import space.opensensor.history.resources.history_span_utc
import space.opensensor.history.resources.history_tap_day
import space.opensensor.history.resources.history_thing_chip
import space.opensensor.history.resources.history_title
import space.opensensor.history.resources.history_today
import space.opensensor.history.resources.history_too_large_days
import space.opensensor.history.resources.history_untimed
import space.opensensor.history.resources.history_untimed_files
import space.opensensor.history.resources.history_waiting_index
import space.opensensor.history.resources.history_week_of
import space.opensensor.history.resources.info_history_body1
import space.opensensor.history.resources.info_history_body2
import space.opensensor.history.resources.info_history_body4
import space.opensensor.history.resources.info_history_body5
import space.opensensor.history.resources.info_history_body5_simple
import space.opensensor.history.resources.info_history_scale_source
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.resources.action_back
import space.opensensor.strings.resources.chart_touch
import space.opensensor.strings.resources.history_of
import space.opensensor.strings.resources.sensor_unnamed
import space.opensensor.units.UnitFormatter
import space.opensensor.units.decimal
import kotlin.math.roundToInt
import space.opensensor.strings.resources.Res as SharedRes

/**
 * Day, Week, Month and Year of one thing from the phone archive, the same screen on Android and
 * iOS. It works offline and without a session, because the tiers and rows come from files already
 * verified on this phone. Every number says which window it describes and how much of that window
 * has readings. [topBar] is the platform header, [HistoryTopBar] on both phones.
 */
@Composable
fun HistoryScreen(
    controller: HistoryController,
    units: UnitFormatter,
    level: DetailLevel,
    topBar: @Composable () -> Unit,
) {
    val state by controller.state.collectAsState()
    val track by controller.track.collectAsState()
    val noValue = stringResource(Res.string.history_no_value)
    // System back from a day goes to the month it was opened from, as the arrow of the header does.
    val openedFrom by controller.openedFrom.collectAsState()
    NavigationBackHandler(rememberNavigationEventState(NavigationEventInfo.None), isBackEnabled = openedFrom != null, onBackCompleted = { controller.back() })
    val pickable = pickerMetrics(state.availableMetrics, level)
    // Simple shows corrected PM2.5 only, so a raw choice made in Detailed moves to corrected.
    LaunchedEffect(pickable, state.metric) {
        if (pickable.isNotEmpty() && state.metric !in pickable && state.metric in state.availableMetrics) controller.setMetric(pickable.first())
    }
    Scaffold(topBar = topBar) { padding ->
        LazyColumn(
            modifier = Modifier.fillMaxSize().padding(padding),
            contentPadding = PaddingValues(horizontal = pageSides(), vertical = ScreenPadding),
            verticalArrangement = Arrangement.spacedBy(CardGap),
        ) {
            if (state.initializing) {
                item(key = "loading") { HistoryStateMessage(stringResource(Res.string.history_loading), PeacockExpression.WORKING) }
                return@LazyColumn
            }
            if (state.things.size > 1) {
                item(key = "thing-epochs") { ThingChips(state, level, controller::selectThing) }
            }
            item(key = "range") {
                SegmentedChoice(HistoryRange.entries, selected = state.range, onSelect = controller::setRange) { rangeLabel(it) }
            }
            item(key = "span") {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    Row(Modifier.fillMaxWidth(), verticalAlignment = Alignment.CenterVertically) {
                        // Earlier stops at the first archived day, Later at the span that holds now.
                        IconButton(onClick = { controller.page(-1) }, enabled = state.canPageBack) { Icon(AppIcons.ChevronLeft, contentDescription = stringResource(Res.string.history_page_earlier)) }
                        Text(spanLabel(state.range, state.window), Modifier.weight(1f).semantics { heading() }, style = MaterialTheme.typography.titleMedium, textAlign = TextAlign.Center)
                        IconButton(onClick = { controller.page(1) }, enabled = state.canPageForward) { Icon(AppIcons.ChevronRight, contentDescription = stringResource(Res.string.history_page_later)) }
                    }
                    // One step back to now from any past span, a picked day included.
                    if (state.canPageForward) {
                        FilledTonalButton(onClick = controller::showNow, shape = FloatingControl.SmallShape, modifier = Modifier.touchTarget()) {
                            FitText(stringResource(Res.string.history_today), style = MaterialTheme.typography.labelLarge)
                        }
                    }
                }
            }
            if (state.availableMetrics.isNotEmpty()) {
                item(key = "metric") {
                    // One choice of many, so screen readers hear the chips as a group. Above the chart, so
                    // the choice comes before what it changes.
                    Row(Modifier.fillMaxWidth().horizontalScroll(rememberScrollState()).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
                        pickable.forEach { m ->
                            FilterChip(
                                selected = state.metric.id == m.id,
                                onClick = { controller.setMetric(m) },
                                label = { Text(metricLabel(m)) },
                                shape = FloatingControl.SmallShape,
                                colors = FloatingControl.chipColors(),
                            )
                        }
                    }
                }
            }
            item(key = "chart") {
                if (state.availableMetrics.isEmpty()) {
                    HistoryStateMessage(stringResource(if (state.files.untimed > 0) Res.string.history_untimed else Res.string.history_nothing_indexed))
                } else {
                    ChartCard(state, units, controller.nowS(), level, onOpenDay = controller::openDay, onLatest = controller::showLatest)
                }
            }
            // The track of the span on screen only, never one still loading for the span before.
            val shownTrack = track?.takeIf { it.thing == state.thing && it.window == state.window }
            if (shownTrack != null) item(key = "track") { HistoryTrackCard(shownTrack) }
            item(key = "archive") { ArchiveCard(state, level) }
            if (level.developer) {
                item(key = "dev") {
                    SectionCard(stringResource(Res.string.history_dev_title)) {
                        val s = state.series
                        val tier = state.range.tier
                        StatLine(
                            stringResource(Res.string.history_dev_source),
                            when {
                                s == null -> noValue
                                tier != null -> stringResource(Res.string.history_dev_tier, (tier.seconds / 60).toInt())
                                s.binned -> stringResource(Res.string.history_dev_binned)
                                else -> stringResource(Res.string.history_dev_raw)
                            },
                        )
                        StatLine(stringResource(Res.string.history_dev_points), s?.points?.size?.toString() ?: noValue)
                        StatLine(stringResource(Res.string.history_dev_valid_rows), s?.validRows?.toString() ?: noValue)
                        StatLine(stringResource(Res.string.history_dev_thing), state.thing?.let { drawnValue(it) } ?: noValue)
                    }
                }
            }
        }
    }
}

/**
 * The header on both phones, the shared [ThingTopBar] of every page of one sensor. A back arrow to the
 * Station page, the title, the [transport] chip when the caller passes one (Detailed and up), and the name of the [sensor] on a
 * page of one sensor.
 */
@Composable
fun HistoryTopBar(onBack: (() -> Unit)?, transport: TransportKind? = null, sensor: String? = null) {
    ThingTopBar(
        title = { Text(stringResource(Res.string.history_title), Modifier.semantics { heading() }) },
        onBack = onBack,
        backLabel = stringResource(SharedRes.string.action_back),
        transport = transport,
        subtitle = sensor?.let { { FitText(it, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant) } },
    )
}

/**
 * What [sensorLabel] calls each of [things], for another page that lists the files of several sensors. [boards] is from
 * [observeBoards].
 */
@Composable
fun sensorLabels(things: List<String>, boards: Map<String, String?>, names: Map<String, SensorName> = emptyMap()): Map<String, String> {
    val sensor = stringResource(SharedRes.string.sensor_unnamed)
    val earlier = stringResource(Res.string.history_earlier)
    return things.associateWith { sensorLabel(it, things, boards, sensor, names, earlier) }
}

/** The screen title, for a platform header that hosts [HistoryScreen]. */
@Composable
fun historyTitle(): String = stringResource(Res.string.history_title)

/**
 * Thing generations as chips. The newest is "Current", older ones "Earlier", and Developer adds
 * the first characters of the thing id and reads the full id. Simple and Detailed read the label only.
 * Chips of different sensors ([HistoryUiState.boards]) name the sensor instead ([thingLabel]). A chip is
 * never wider than most of the row, so the end of a long name, which can be all that tells two apart, stays in view and a piece
 * of the next chip shows that there are more.
 *
 * The row scrolls to the selected chip when it is first shown, and again when another one is selected or the names change its
 * width. It moves nothing but itself, and not again when the list around it brings it back on the screen.
 */
@Composable
internal fun ThingChips(state: HistoryUiState, level: DetailLevel, onSelect: (String) -> Unit) = BoxWithConstraints {
    val rowWidth = maxWidth
    val scroll = rememberScrollState()
    // Where the selected chip starts and ends, counted from the start of the row in either reading direction.
    var chosen by remember { mutableStateOf(0..0) }
    val shows = listOf(state.thing, state.things, state.boards, state.sensorNames).hashCode()
    var shown by rememberSaveable { mutableStateOf<Int?>(null) }
    LaunchedEffect(shows) {
        if (shown == shows) return@LaunchedEffect
        // The chips have no place before their first frame.
        withFrameNanos {}
        val target = scrollToShow(chosen, scroll.value, scroll.viewportSize)
        if (shown == null) scroll.scrollTo(target) else scroll.animateScrollTo(target)
        shown = shows
    }
    val rtl = LocalLayoutDirection.current == LayoutDirection.Rtl
    Column {
        Text(stringResource(Res.string.history_from), style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
        Row(Modifier.fillMaxWidth().horizontalScroll(scroll).selectableGroup(), horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            state.things.forEach { thing ->
                val current = thing == state.things.last()
                val earlier = stringResource(Res.string.history_earlier)
                val generation = if (current) stringResource(Res.string.history_current) else earlier
                val label = thingLabel(thing, state, stringResource(SharedRes.string.sensor_unnamed), earlier, generation, withId = level.developer)
                val chipDescription = if (level.developer) stringResource(Res.string.history_thing_chip, label, thing) else null
                val spoken = if (chipDescription != null) Modifier.semantics { contentDescription = chipDescription } else Modifier
                FilterChip(
                    selected = state.thing == thing,
                    onClick = { onSelect(thing) },
                    // A screen reader gets the plain name, and the text keeps its layout.
                    label = { FitText(drawnParts(label), Modifier.semantics { text = AnnotatedString(label) }) },
                    shape = FloatingControl.SmallShape,
                    colors = FloatingControl.chipColors(),
                    modifier = Modifier.widthIn(max = rowWidth * CHIP_SHARE)
                        .then(if (state.thing == thing) spoken.onPlaced { chip -> chosen = chip.spanInRow(rtl) } else spoken),
                )
            }
        }
    }
}

/** How much of the row one chip may take. */
private const val CHIP_SHARE = 0.8f

private fun LayoutCoordinates.spanInRow(rtl: Boolean): IntRange {
    val left = positionInParent().x.roundToInt()
    val start = if (rtl) (parentLayoutCoordinates?.size?.width ?: 0) - left - size.width else left
    return start..start + size.width
}

/** The scroll that shows [chip], with the least movement from [now]. One wider than the [viewport] shows its start. */
internal fun scrollToShow(chip: IntRange, now: Int, viewport: Int): Int = when {
    chip.first < now || chip.last - chip.first > viewport -> chip.first
    chip.last > now + viewport -> chip.last - viewport
    else -> now
}

@Composable
internal fun ArchiveCard(state: HistoryUiState, level: DetailLevel) {
    val archiveTitle = stringResource(historyCopy.archive)
    val files = state.files
    SectionCard(
        archiveTitle,
        trailing = {
            InfoButton(
                InfoContent(
                    archiveTitle,
                    stringResource(Res.string.info_history_body1),
                    stringResource(Res.string.info_history_body2),
                    stringResource(Res.string.info_history_body4),
                    *metricInfo(pickerMetrics(state.availableMetrics, level), level).toTypedArray(),
                ),
            )
        },
    ) {
        StatLine(stringResource(Res.string.history_days), if (state.days.count == 0) stringResource(Res.string.history_none_yet) else state.days.count.toString())
        val firstDay = state.days.firstDayS
        val lastDay = state.days.lastDayS
        if (firstDay != null && lastDay != null && level.developer) {
            StatLine(stringResource(Res.string.history_span_utc), formatEpoch(firstDay, TimeZone.UTC, UTC_DAY) + " · " + formatEpoch(lastDay, TimeZone.UTC, UTC_DAY))
        }
        StatLine(stringResource(Res.string.history_files_time), stringResource(SharedRes.string.history_of, files.withTime, files.total))
        if (files.pending > 0) StatLine(stringResource(Res.string.history_waiting_index), files.pending.toString())
        if (files.failed > 0) StatLine(stringResource(Res.string.history_index_failed), files.failed.toString())
        val unreadable = state.series?.unreadableSources ?: 0
        if (unreadable > 0) StatLine(stringResource(Res.string.history_read_failed), unreadable.toString())
        if (files.estimated > 0) StatLine(stringResource(Res.string.history_estimated), files.estimated.toString())
        if (files.otherThing > 0) InfoNote(pluralStringResource(Res.plurals.history_other_thing, files.otherThing, files.otherThing))
        val tooLarge = state.days.tooLarge
        if (tooLarge > 0) InfoNote(pluralStringResource(Res.plurals.history_too_large_days, tooLarge, tooLarge))
        if (files.otherFormat > 0) InfoNote(pluralStringResource(Res.plurals.history_other_format_files, files.otherFormat, files.otherFormat))
        if (files.untimed > 0) InfoNote(pluralStringResource(Res.plurals.history_untimed_files, files.untimed, files.untimed))
    }
}

/**
 * The History metric chips. Detailed and Developer offer every metric with data, auxiliary ones last,
 * a corrected view first and its raw column second. Simple offers only the primary metric, its
 * corrected view only ([Metrics.withoutViewedRaw]), and raw only when no corrected value exists, so it
 * is still labelled raw. A board with no primary
 * metric offers its measurements, never an auxiliary one unless nothing else exists, so Simple is
 * never empty.
 */
internal fun pickerMetrics(available: List<MetricSpec>, level: DetailLevel): List<MetricSpec> {
    if (level.detailed) return available
    val shown = available.filter { it.primary }.ifEmpty { available.filterNot { it.auxiliary } }.ifEmpty { available }
    return Metrics.withoutViewedRaw(shown)
}

/**
 * The info lines about the metrics History [listed], none for a board they do not apply to. The PM
 * colours for a scale with moods, the source of every other scale above Simple, and the humidity correction for a raw or corrected PM2.5.
 */
@Composable
internal fun metricInfo(listed: List<MetricSpec>, level: DetailLevel): List<String> {
    val separator = listSeparator()
    val lines = ArrayList<String>()
    if (listed.any { it.moodScale != null }) lines += stringResource(colourInfoRes(level))
    if (level.detailed) {
        for ((source, metrics) in listed.filter { it.moodScale == null && it.banded }.groupBy { it.healthScale?.source.orEmpty() }) {
            lines += stringResource(Res.string.info_history_scale_source, metrics.map { metricLabel(it) }.joinToString(separator), source)
        }
    }
    if (listed.any { metricLabelRes(it) != null }) lines += pm25CorrectionInfo()
    return lines
}

/** The archive info line about PM colours. Simple never names WHO. */
internal fun colourInfoRes(level: DetailLevel): StringResource = if (level.detailed) Res.string.info_history_body5 else Res.string.info_history_body5_simple

/** The metric of the chart with its unit, and how much of the span has readings, below them when one line has no room for all. */
@Composable
internal fun ChartHeader(label: String, unit: String, covered: String?) {
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
        // A label that names its sensor is long, so it wraps and the unit keeps its room.
        Row(Modifier.padding(end = 12.dp), verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(label, Modifier.weight(1f, fill = false), heading = true)
            Spacer(Modifier.width(6.dp))
            val drawn = drawnUnit(unit)
            Eyebrow(drawn, Modifier.readsPlain(drawn), uppercase = false)
        }
        if (covered != null) Eyebrow(covered, uppercase = false)
    }
}

/**
 * The picture depends on the span: a day is a ring plus hourly columns, a week hourly columns, a
 * month or a year a calendar of days plus daily or weekly columns. Touch a column to read it.
 */
@Composable
private fun ChartCard(state: HistoryUiState, units: UnitFormatter, nowS: Long, level: DetailLevel, onOpenDay: (Long) -> Unit, onLatest: () -> Unit) {
    // Simple charts and judges the step on the rows that passed the stored checks, and names no flag (#91).
    val s = remember(state.series, level.detailed) { if (level.detailed) state.series else state.series?.withoutFlagged() }
    val zone = state.zone
    var selected by remember(state.range, state.toS, state.metric) { mutableStateOf<HistoryColumn?>(null) }
    BrandCard(contentPadding = PaddingValues(horizontal = 20.dp, vertical = 16.dp)) {
        ChartHeader(
            metricLabel(state.metric),
            units.unit(state.metric.unit),
            // A day says it once, at its ring.
            if (s != null && !s.isEmpty && state.range != HistoryRange.DAY) stringResource(Res.string.history_covered, (s.coverage * 100).toInt()) else null,
        )
        Spacer(Modifier.height(8.dp))
        when {
            state.thing == null -> HistoryStateMessage(stringResource(historyCopy.noThing))
            s == null -> HistoryStateMessage(stringResource(Res.string.history_loading_short), PeacockExpression.WORKING)
            s.isEmpty -> EmptySpan(state, onLatest)
            else -> {
                val columns = remember(s, zone) {
                    when (state.range) {
                        HistoryRange.DAY, HistoryRange.WEEK -> Columns.rebinHours(s)
                        HistoryRange.MONTH -> Columns.rebinLocalDays(s, zone)
                        HistoryRange.YEAR -> Columns.rebinLocalWeeks(s, zone)
                    }
                }
                when (state.range) {
                    HistoryRange.DAY -> {
                        Box(Modifier.fillMaxWidth(), contentAlignment = Alignment.Center) {
                            DayRing(
                                columns = columns,
                                metric = state.metric,
                                dayStartS = s.fromS,
                                dayEndS = s.toS,
                                mean = s.mean,
                                coverage = s.coverage,
                                nowS = nowS,
                                selected = selected,
                                zone = zone,
                                units = units,
                                showStep = level.detailed,
                            )
                        }
                        Spacer(Modifier.height(8.dp))
                    }
                    HistoryRange.MONTH, HistoryRange.YEAR -> {
                        val days = remember(s, zone) { Columns.rebinLocalDays(s, zone) }
                        CalendarHeatmap(days, state.metric, s.fromS, s.toS, onPickDay = { onOpenDay(it.startS) }, zone = zone, units = units, showStep = level.detailed)
                        InfoNote(stringResource(Res.string.history_tap_day))
                        Spacer(Modifier.height(8.dp))
                    }
                    HistoryRange.WEEK -> Unit
                }
                BandColumnChart(
                    columns = columns,
                    metric = state.metric,
                    range = state.range,
                    fromS = s.fromS,
                    toS = s.toS,
                    selected = selected,
                    onSelect = { selected = it },
                    height = if (state.range == HistoryRange.DAY) 170.dp else 200.dp,
                    zone = zone,
                    units = units,
                    level = level,
                )
                Text(
                    averagingNote(state.range, state.metric, level),
                    style = MaterialTheme.typography.labelSmall,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                    modifier = Modifier.padding(top = 4.dp),
                )
                SelectedColumn(selected, columns, state, units, level.detailed)
                Spacer(Modifier.height(8.dp))
                Summary(s, units, level.detailed, zone) { top ->
                    // A day or a week has the column on screen, a month or a year opens the day.
                    if (state.range == HistoryRange.DAY || state.range == HistoryRange.WEEK) {
                        selected = columns.firstOrNull { top.chartS >= it.startS && top.chartS < it.endS }
                    } else {
                        onOpenDay(top.chartS)
                    }
                }
                if (level.detailed && s.flags != 0) QcFlagLine(s.flags, Modifier.padding(top = 4.dp), rows = s.flaggedRows)
            }
        }
    }
}

/**
 * What the touched column says: slot in local time, value with its step in words, peak, coverage, estimated or not.
 * The peak shows when it is far from the value, or above the axis of [columns], where the chart can have left its label out.
 */
@Composable
internal fun SelectedColumn(c: HistoryColumn?, columns: List<HistoryColumn>, state: HistoryUiState, units: UnitFormatter, stepNamed: Boolean) {
    val zone = state.zone
    val say = spokenValues()
    // The shown line, and the same line for a screen reader, which gets a word for a sign beside a bound.
    val (text, spoken) = if (c == null) {
        stringResource(SharedRes.string.chart_touch).let { it to it }
    } else {
        val pattern = when (state.range) {
            HistoryRange.DAY -> "HH:mm"
            HistoryRange.WEEK -> "EEE HH:mm"
            HistoryRange.MONTH -> "EEE d MMM"
            HistoryRange.YEAR -> "d MMM"
        }
        val start = formatEpoch(c.startS, zone, pattern)
        val slot = when (state.range) {
            HistoryRange.MONTH -> start
            HistoryRange.YEAR -> stringResource(Res.string.history_week_of, start)
            else -> rangeText(start, formatEpoch(c.endS, zone, "HH:mm"))
        }
        val m = c.mean
        val unit = units.unit(state.metric.unit)
        val words = stepWords(state.metric, stepNamed)
        if (m == null) {
            (slot + " · " + stringResource(Res.string.history_no_readings_short)).let { it to it }
        } else {
            val value = state.metric.valueText(m, units)
            val axisMax = remember(columns, state.metric) { ChartAxes.of(columns, state.metric).max }
            val peak = c.max?.takeIf { it > m * 1.15f || it > axisMax }?.let { state.metric.valueText(it, units) }?.takeIf { it != value }
            val rest = listOfNotNull(
                stringResource(Res.string.history_covered, (c.coverage * 100).toInt()),
                if (c.estimated) stringResource(Res.string.history_estimated_time) else null,
            )
            val steps = words(m.decimal())

            @Composable
            fun line(value: String, unit: String, peak: String?) = (
                listOf(slot, "$value $unit") + steps +
                    listOfNotNull(peak?.let { stringResource(Res.string.history_peak_value, it) }) + rest
                ).joinToString(" · ")
            line(drawnNumbers(value), drawnUnit(unit), peak?.let { drawnNumbers(it) }) to line(say(value), unit, peak?.let(say))
        }
    }
    // Wraps between words at any size, and a new pick is read out without moving focus.
    BodyText(
        text,
        style = MaterialTheme.typography.bodySmall,
        color = if (c == null) MaterialTheme.colorScheme.onSurfaceVariant else MaterialTheme.colorScheme.onSurface,
        modifier = Modifier.padding(top = 6.dp).semantics {
            liveRegion = LiveRegionMode.Polite
            if (spoken != text) contentDescription = spoken
        },
    )
}

/** The figures of the span. They wrap at a large text. A day says how much of it has readings at its ring, so only the count stands here. */
@Composable
internal fun Summary(s: HistorySeries, units: UnitFormatter, stepNamed: Boolean, zone: TimeZone = TimeZone.currentSystemDefault(), onTop: ((HighestReading) -> Unit)? = null) {
    // Moods and colours read the SI value. Only the printed number converts.
    val noValue = stringResource(Res.string.history_no_value)
    // The value colours carry the step, so each figure also states it in words.
    val words = stepWords(s.metric, stepNamed)
    val comma = listSeparator()
    val meanState = s.mean?.let { words(it.decimal()) }?.takeIf { it.isNotEmpty() }?.let { spokenList(it, comma) }
    val peakState = s.max?.let { words(it.decimal()) }?.takeIf { it.isNotEmpty() }?.let { spokenList(it, comma) }
    FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, verticalArrangement = Arrangement.spacedBy(8.dp)) {
        val mean = s.mean?.let { s.metric.valueText(it, units) } ?: noValue
        Column(Modifier.padding(end = 12.dp).figureSemantics(stringResource(Res.string.history_average), mean, meanState)) {
            Eyebrow(stringResource(Res.string.history_average))
            val drawn = drawnNumbers(mean)
            Text(
                drawn,
                Modifier.readsPlain(drawn),
                style = MaterialTheme.typography.headlineSmall,
                fontWeight = FontWeight.SemiBold,
                color = s.metric.valueTextColor(s.mean?.decimal()),
            )
        }
        val peak = s.max?.let { s.metric.valueText(it, units) } ?: noValue
        val top = remember(s) { highestReading(s) }
        val time = top?.let { formatEpoch(if (s.range == HistoryRange.DAY || s.range == HistoryRange.WEEK) it.atS else it.chartS, zone, topPattern(s.range)) }
        val open = if (top == null || onTop == null) Modifier else Modifier.clickable(onClickLabel = stringResource(Res.string.history_show_peak), role = Role.Button) { onTop(top) }
        Column(Modifier.padding(end = 12.dp).then(open).figureSemantics(stringResource(Res.string.history_peak), peak, peakState, time)) {
            Eyebrow(stringResource(Res.string.history_peak))
            val drawn = drawnNumbers(peak)
            Text(
                drawn,
                Modifier.readsPlain(drawn),
                style = MaterialTheme.typography.headlineSmall,
                color = s.metric.valueTextColor(s.max?.decimal()),
            )
            if (time != null) {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    Text(time, style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
                    if (onTop != null) Icon(AppIcons.ChevronRight, contentDescription = null, Modifier.size(16.dp), tint = MaterialTheme.colorScheme.onSurfaceVariant)
                }
            }
        }
        Column(Modifier.semantics(mergeDescendants = true) {}) {
            if (s.range != HistoryRange.DAY) {
                Eyebrow(stringResource(Res.string.history_coverage))
                Text("${(s.coverage * 100).toInt()} %", style = MaterialTheme.typography.headlineSmall)
            }
            Text(pluralStringResource(Res.plurals.history_readings, s.validRows.toInt(), s.validRows), style = MaterialTheme.typography.labelSmall, color = MaterialTheme.colorScheme.onSurfaceVariant)
        }
    }
    if (s.coverage < 0.5f) InfoNote(stringResource(Res.string.history_low_coverage))
}

/**
 * The highest reading of a span. [atS] is its time, or the start of the hour that holds it. [chartS] is inside the column and the
 * day to which the chart gives it, as an hour can cross midnight where the time zone is not a whole number of hours.
 */
internal data class HighestReading(val atS: Long, val chartS: Long)

/** When the highest reading of [s] was, null when nothing on screen holds it. */
internal fun highestReading(s: HistorySeries): HighestReading? {
    val max = s.max ?: return null
    s.maxAtS?.let { return HighestReading(it, it) }
    val point = s.points.firstOrNull { (if (s.metric.envelope) it.max ?: it.mean else it.mean) == max } ?: return null
    // The part that holds most of the hour gets its peak, the earlier one of two halves (Columns).
    return HighestReading(point.startS, (point.startS + point.endS - 1) / 2)
}

/** When the highest reading was, as fine as the points of the [range] are. */
private fun topPattern(range: HistoryRange): String = when (range) {
    HistoryRange.DAY -> "HH:mm"
    HistoryRange.WEEK -> "EEE HH:mm"
    HistoryRange.MONTH, HistoryRange.YEAR -> "EEE d MMM"
}

/**
 * One stop for a figure of the summary, its label, its value and its step as the state. A value with a sign
 * beside a bound is read with a word for the sign instead of the shown text.
 */
@Composable
private fun Modifier.figureSemantics(label: String, value: String, state: String?, time: String? = null): Modifier {
    val spoken = spokenValues()(value)
    val separator = listSeparator()
    return if (spoken == value) {
        semantics(mergeDescendants = true) { state?.let { stateDescription = it } }
    } else {
        clearAndSetSemantics {
            contentDescription = spokenList(listOfNotNull(label, spoken, time), separator)
            state?.let { stateDescription = it }
        }
    }
}

@Composable
internal fun EmptySpan(state: HistoryUiState, onLatest: () -> Unit = {}) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PeacockIcon(PeacockExpression.CONFUSED, Modifier.size(48.dp))
        Column(Modifier.weight(1f)) {
            val said = if (state.series?.averagesOnly == true) Res.string.history_averages_only else Res.string.history_no_readings
            Text(stringResource(said), color = MaterialTheme.colorScheme.onSurfaceVariant)
            val lastDay = state.days.lastDayS
            // Also when they are later, as after a tap on the chip of a sensor that started after this day.
            if (lastDay != null && localDateOf(lastDay, state.zone) !in localDateOf(state.window.fromS, state.zone)..localDateOf(state.window.toS - 1, state.zone)) {
                Spacer(Modifier.height(4.dp))
                FilledTonalButton(onClick = onLatest, shape = FloatingControl.SmallShape, modifier = Modifier.touchTarget()) {
                    BodyText(stringResource(Res.string.history_latest, formatEpoch(lastDay, TimeZone.UTC, UTC_DAY)), style = MaterialTheme.typography.labelLarge)
                }
            }
        }
    }
}

@Composable
private fun HistoryStateMessage(text: String, expression: PeacockExpression = PeacockExpression.CONFUSED) {
    Row(verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(12.dp)) {
        PeacockIcon(expression, Modifier.size(48.dp))
        Text(text, Modifier.weight(1f), color = MaterialTheme.colorScheme.onSurfaceVariant)
    }
}

@Composable
private fun rangeLabel(range: HistoryRange): String = stringResource(
    when (range) {
        HistoryRange.DAY -> Res.string.history_range_day
        HistoryRange.WEEK -> Res.string.history_range_week
        HistoryRange.MONTH -> Res.string.history_range_month
        HistoryRange.YEAR -> Res.string.history_range_year
    },
)

/** The visible span as a heading, its last day inclusive. */
@Composable
internal fun spanLabel(range: HistoryRange, window: HistoryWindow): String {
    val zone = window.zone
    val from = window.fromS
    val to = window.toS - 1
    return when (range) {
        HistoryRange.DAY -> formatEpoch(from, zone, "EEEE d MMMM")
        HistoryRange.WEEK, HistoryRange.MONTH -> rangeText(formatEpoch(from, zone, "d MMM"), formatEpoch(to, zone, "d MMM"))
        HistoryRange.YEAR -> rangeText(formatEpoch(from, zone, "MMM yyyy"), formatEpoch(to, zone, "MMM yyyy"))
    }
}

private const val UTC_DAY = "d MMM yyyy"
