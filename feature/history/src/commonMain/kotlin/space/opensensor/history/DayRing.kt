package space.opensensor.history

import androidx.compose.foundation.Canvas
import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.absoluteOffset
import androidx.compose.foundation.layout.fillMaxSize
import androidx.compose.foundation.layout.size
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.runtime.remember
import androidx.compose.ui.AbsoluteAlignment
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.geometry.Offset
import androidx.compose.ui.geometry.Size
import androidx.compose.ui.graphics.PathEffect
import androidx.compose.ui.graphics.StrokeCap
import androidx.compose.ui.graphics.drawscope.Stroke
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.clearAndSetSemantics
import androidx.compose.ui.semantics.contentDescription
import androidx.compose.ui.semantics.isTraversalGroup
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.semantics.traversalIndex
import androidx.compose.ui.text.font.FontWeight
import androidx.compose.ui.text.rememberTextMeasurer
import androidx.compose.ui.text.style.TextAlign
import androidx.compose.ui.unit.Dp
import androidx.compose.ui.unit.dp
import kotlinx.datetime.LocalDateTime
import kotlinx.datetime.TimeZone
import kotlinx.datetime.toInstant
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.history.HistoryColumn
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.localDateOf
import space.opensensor.designsystem.AirQualityPeacock
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.drawnNumbers
import space.opensensor.designsystem.drawnUnit
import space.opensensor.designsystem.listSeparator
import space.opensensor.designsystem.metricLabel
import space.opensensor.designsystem.preferredLanguage
import space.opensensor.designsystem.readsPlain
import space.opensensor.designsystem.spokenList
import space.opensensor.designsystem.spokenValues
import space.opensensor.history.resources.Res
import space.opensensor.history.resources.chart_average_value
import space.opensensor.history.resources.chart_ring_title
import space.opensensor.history.resources.history_day_coverage
import space.opensensor.history.resources.history_day_coverage_so_far
import space.opensensor.history.resources.history_estimated_time
import space.opensensor.history.resources.history_no_readings_short
import space.opensensor.history.resources.history_no_value
import space.opensensor.units.UnitFormatter
import space.opensensor.units.decimal
import kotlin.math.PI
import kotlin.math.cos
import kotlin.math.sin

/**
 * The day as a clock: one segment per elapsed hour (23 or 25 across DST), midnight at the top, each
 * coloured by its step (neutral ink without a scale), faded by coverage, dashed on estimated
 * time, a tick for "now" when the day is today, and the day's average with its mood in the middle.
 *
 * The colour is never the only cue. Each hour grows outward from the inner edge by its step
 * ([shareOf]), so a cleaner hour is a shorter bar, and every bar has an `outline` border that
 * keeps 3 to 1 against the card and the track ([markColors]), drawn under the track so the step colour
 * reads true. Hour labels get the room their measured size needs, and at a font
 * scale of [STACKED_FONT_SCALE] or more the value text moves below the ring, so nothing clips at
 * 200 percent. The share of the day with readings is a sentence and always stands below the ring.
 *
 * Screen readers get the day summary first, then one node per hour with a reading, in time order,
 * naming the hour, the value with its unit, its step in words ([stepWords], a WHO step only when
 * `showStep`, Simple never names WHO) and estimated time. The hour nodes are semantics only, laid over the drawn segments.
 */
@Composable
internal fun DayRing(
    columns: List<HistoryColumn>,
    metric: MetricSpec,
    dayStartS: Long,
    dayEndS: Long,
    mean: Float?,
    coverage: Float,
    nowS: Long?,
    selected: HistoryColumn?,
    zone: TimeZone,
    units: UnitFormatter,
    modifier: Modifier = Modifier,
    size: Dp = 220.dp,
    showStep: Boolean = true,
) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val onSurface = MaterialTheme.colorScheme.onSurface
    val (border, empty) = markColors(MaterialTheme.colorScheme)
    val density = LocalDensity.current
    val stacked = density.fontScale >= STACKED_FONT_SCALE
    val measurer = rememberTextMeasurer()
    val labelStyle = remember(muted) { chartTextStyle(muted, 11) }
    // The room an hour label takes past the ring, from its measured size, so it grows with the font.
    val labelExtentPx = remember(measurer, labelStyle, density) { measurer.measure("00", labelStyle).size.let { maxOf(it.width, it.height) }.toFloat() }
    val tickPx = with(density) { RING_TICK.toPx() }
    val marginPx = tickPx + labelExtentPx + with(density) { 2.dp.toPx() }
    val borderPx = with(density) { RING_BORDER.toPx() }
    val mood = mean?.let { metric.scaleMoodOf(it.decimal()) }
    val running = nowS != null && nowS >= dayStartS && nowS < dayEndS
    // The summary for the ring and its centre: the day's average with its step in words
    // (a WHO step only when `showStep`, Simple never names WHO), the coverage, then the highest hour.
    val say = spokenValues()
    val average = mean?.let { stringResource(Res.string.chart_average_value, say(metric.valueText(it, units)), units.unit(metric.unit)) }
    val separator = listSeparator()
    val words = stepWords(metric, showStep)
    val description = spokenList(
        listOf(
            stringResource(Res.string.chart_ring_title, metricLabel(metric)),
            average ?: stringResource(Res.string.history_no_readings_short),
        ) + mean?.let { words(it.decimal()) }.orEmpty() + listOfNotNull(
            if (mean != null) dayCoverage(coverage, running) else null,
            chartHighest(columns, metric, units, stepNamed = showStep) { c -> slotLabel(c, HistoryRange.DAY, zone) },
        ),
        separator,
    )
    val estimated = stringResource(Res.string.history_estimated_time)
    val hours = columns.filter { it.mean?.isFinite() == true }.sortedBy { it.startS }
    val hourDescriptions = hours.map { col ->
        val v = col.mean!!
        val value = say(metric.valueText(v, units)) + " " + units.unit(metric.unit)
        spokenList(listOf(slotLabel(col, HistoryRange.DAY, zone), value) + words(v.decimal()) + listOfNotNull(estimated.takeIf { col.estimated }), separator)
    }
    val daySeconds = (dayEndS - dayStartS).toFloat()
    fun angle(s: Long): Float = ((s - dayStartS) / daySeconds) * 360f - 90f // midnight at the top

    Column(modifier.semantics { isTraversalGroup = true }, horizontalAlignment = Alignment.CenterHorizontally) {
        Box(Modifier.size(size), contentAlignment = Alignment.Center) {
            Canvas(
                Modifier.fillMaxSize().semantics {
                    contentDescription = description
                    traversalIndex = -1f
                },
            ) {
                val c = Offset(this.size.width / 2, this.size.height / 2)
                val outer = this.size.minDimension / 2 - marginPx
                val thickness = outer * RING_THICKNESS
                val inner = outer - thickness
                drawCircle(empty, inner + thickness / 2, c, style = Stroke(thickness))
                for (col in columns) {
                    val m = col.mean ?: continue
                    if (!m.isFinite()) continue
                    val start = angle(col.startS)
                    val sweep = ((col.endS - col.startS) / daySeconds) * 360f - 0.6f
                    val color = metric.valueColor(m.decimal(), muted)
                    val alpha = 0.3f + 0.7f * col.coverage
                    val isSel = selected != null && selected.startS == col.startS
                    // The bar grows outward from the inner edge by its step, a selected hour by a quarter more.
                    val w = thickness * metric.shareOf(m.decimal()) * (if (isSel) 1.25f else 1f)
                    val mid = inner + w / 2
                    val arcTopLeft = Offset(c.x - mid, c.y - mid)
                    val arcSize = Size(2 * mid, 2 * mid)
                    // Border, then the track, then the step colour, so a see-through colour and the gaps in a
                    // dashed hour show the track and never the border.
                    drawArc(border, start, sweep, useCenter = false, topLeft = arcTopLeft, size = arcSize, style = Stroke(w + 2 * borderPx))
                    drawArc(empty, start, sweep, useCenter = false, topLeft = arcTopLeft, size = arcSize, style = Stroke(w))
                    drawArc(
                        color = color.copy(alpha = alpha),
                        startAngle = start,
                        sweepAngle = sweep,
                        useCenter = false,
                        topLeft = arcTopLeft,
                        size = arcSize,
                        style = Stroke(w, pathEffect = if (col.estimated) PathEffect.dashPathEffect(floatArrayOf(4f, 3f)) else null),
                    )
                }
                // Hour marks 00, 06, 12 and 18 in the local zone, each label centred past its tick.
                val day = localDateOf(dayStartS, zone)
                for (h in listOf(0, 6, 12, 18)) {
                    val s = LocalDateTime(day.year, day.month, day.day, h, 0).toInstant(zone).epochSeconds
                    val a = angle(s) * PI.toFloat() / 180f
                    val lr = outer + tickPx + labelExtentPx / 2
                    val layout = measurer.measure(h.toString().padStart(2, '0'), labelStyle)
                    val x = c.x + cos(a) * lr - layout.size.width / 2
                    val top = c.y + sin(a) * lr - layout.size.height / 2
                    drawLabel(layout, x, top + layout.firstBaseline)
                    drawLine(muted.copy(alpha = 0.5f), Offset(c.x + cos(a) * (outer + 2f), c.y + sin(a) * (outer + 2f)), Offset(c.x + cos(a) * (outer + tickPx), c.y + sin(a) * (outer + tickPx)), 1.5f)
                }
                if (nowS != null && running) {
                    val a = angle(nowS) * PI.toFloat() / 180f
                    val r = inner + thickness / 2
                    drawLine(onSurface, Offset(c.x + cos(a) * (r - thickness * 0.8f), c.y + sin(a) * (r - thickness * 0.8f)), Offset(c.x + cos(a) * (r + thickness * 0.8f), c.y + sin(a) * (r + thickness * 0.8f)), 2.5f, cap = StrokeCap.Round)
                }
            }
            Column(
                horizontalAlignment = Alignment.CenterHorizontally,
                modifier = Modifier.width(size * 0.5f).clearAndSetSemantics { },
                verticalArrangement = Arrangement.Center,
            ) {
                if (mood != null) AirQualityPeacock(mood, Modifier.size((size * 0.16f).coerceAtLeast(48.dp)), contentDescription = null)
                if (!stacked) RingValue(mean, metric, units, showStep)
            }
            // One node per hour with a reading, centred on its segment, each exactly its size (#141).
            ExactTouchBounds {
                BoxWithConstraints(Modifier.fillMaxSize(), contentAlignment = AbsoluteAlignment.TopLeft) {
                    val minDim = minOf(maxWidth, maxHeight)
                    val outer = minDim / 2 - with(density) { marginPx.toDp() }
                    val thickness = outer * RING_THICKNESS
                    val r = outer - thickness / 2
                    hours.forEachIndexed { i, col ->
                        val a = angle((col.startS + col.endS) / 2) * PI.toFloat() / 180f
                        val side = thickness
                        Box(
                            Modifier
                                .absoluteOffset(x = maxWidth / 2 + r * cos(a) - side / 2, y = maxHeight / 2 + r * sin(a) - side / 2)
                                .size(side)
                                .semantics {
                                    contentDescription = hourDescriptions[i]
                                    traversalIndex = i.toFloat()
                                },
                        )
                    }
                }
            }
        }
        Column(Modifier.clearAndSetSemantics { }, horizontalAlignment = Alignment.CenterHorizontally) {
            if (stacked) RingValue(mean, metric, units, showStep)
            // A sentence is too long for the middle of the ring, so the share of the day stands below it at every text size.
            if (mean != null) BodyText(dayCoverage(coverage, running), style = MaterialTheme.typography.labelSmall, color = muted, textAlign = TextAlign.Center)
        }
    }
}

/** How much of the day has readings. On the [running] day, which is not over, it is the share of the day so far. */
@Composable
private fun dayCoverage(coverage: Float, running: Boolean): String =
    stringResource(if (running) Res.string.history_day_coverage_so_far else Res.string.history_day_coverage, (coverage * 100).toInt())

/** The day's average, its unit, and the step of a scale without moods, in the ring's centre or below it at large font scales. */
@Composable
private fun RingValue(mean: Float?, metric: MetricSpec, units: UnitFormatter, showStep: Boolean) {
    val muted = MaterialTheme.colorScheme.onSurfaceVariant
    val value = drawnNumbers(mean?.let { metric.valueText(it, units) } ?: stringResource(Res.string.history_no_value))
    Text(
        value,
        Modifier.readsPlain(value),
        style = MaterialTheme.typography.headlineMedium,
        fontWeight = FontWeight.SemiBold,
        color = metric.valueTextColor(mean?.decimal()),
    )
    val below = if (mean == null) stringResource(Res.string.history_no_readings_short) else drawnUnit(units.unit(metric.unit))
    Text(below, Modifier.readsPlain(below), style = MaterialTheme.typography.labelSmall, color = muted)
    // No mascot speaks for a scale without moods, so its step is named here.
    if (mean != null && metric.moodScale == null && metric.namesSteps(showStep)) {
        metric.stepName(mean.decimal(), preferredLanguage())?.let { FitText(it, style = MaterialTheme.typography.labelSmall, textAlign = TextAlign.Center) }
    }
}

/** At this font scale or more the ring's value text moves below the ring, where it has room. */
internal const val STACKED_FONT_SCALE = 1.3f

/** The ring's track width as a share of its outer radius. */
private const val RING_THICKNESS = 0.22f

private val RING_TICK = 6.dp
private val RING_BORDER = 1.dp
