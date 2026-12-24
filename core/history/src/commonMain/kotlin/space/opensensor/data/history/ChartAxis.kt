package space.opensensor.data.history

import space.opensensor.model.HealthScale
import kotlin.math.abs
import kotlin.math.ceil
import kotlin.math.floor
import kotlin.math.roundToInt

data class ChartAxis(val min: Float, val max: Float, val step: Float) {
    val span: Float get() = max - min

    /** Fraction above the bottom of the plot; zero stays inside a signed axis. */
    fun fraction(value: Float): Float = ((value - min) / span).coerceIn(0f, 1f)
}

object ChartAxes {
    /**
     * Banded quantities start at zero and keep the 95th percentile cap (spikes above it get a
     * labelled cap), then snap up to the next scale edge so the guideline is always in view and two
     * days on the same scale read alike. Above the loosest edge the top is a round number.
     * Neutral quantities use the finite mean and peak range, with room below a negative minimum, held
     * inside the metric's plausible range so one suspect row cannot flatten the chart. With no data
     * the axis is the plausible range. Both signs share a zero baseline.
     */
    fun of(columns: List<HistoryColumn>, metric: MetricSpec): ChartAxis {
        val finite = columns.map {
            it.copy(mean = it.mean?.takeIf(Float::isFinite), max = it.max?.takeIf(Float::isFinite))
        }
        val scale = metric.healthScale
        if (scale != null) return snapped(Columns.axisRaw(finite, Metrics.axisFloorOf(metric) ?: 0f), scale)
        val values = finite.flatMap { listOfNotNull(it.mean, it.max) }
        val range = metric.plausibleRange
        val rangeMin = range?.min?.toFloat()
        val rangeMax = range?.max?.toFloat()
        var upper = values.maxOrNull() ?: rangeMax ?: DEFAULT_TOP
        var lowest = minOf(values.minOrNull() ?: rangeMin ?: 0f, 0f)
        if (rangeMin != null && rangeMax != null) {
            upper = upper.coerceIn(rangeMin, rangeMax)
            lowest = lowest.coerceIn(rangeMin, rangeMax)
        }
        if (upper <= lowest) upper = rangeMax?.takeIf { it > lowest } ?: (lowest + DEFAULT_TOP)
        val lower = if (lowest < 0f) lowest - abs(lowest) * 0.1f else lowest
        val step = Columns.niceStep(upper - lower)
        return ChartAxis(floor(lower / step) * step, ceil(upper / step) * step, step)
    }

    /** The top of a neutral axis with neither data nor a plausible range. */
    private const val DEFAULT_TOP = 10f

    /** A zero-based axis whose top is the first scale edge at or above [raw], with a step that divides it. */
    internal fun snapped(raw: Float, scale: HealthScale): ChartAxis {
        // Compared as floats, since 0.2f is a little above the edge 0.2.
        val edge = scale.edges.map { it.toFloat() }.firstOrNull { it >= raw }
        if (edge == null) {
            val step = Columns.niceStep(raw)
            return ChartAxis(0f, ceil(raw / step) * step, step)
        }
        return ChartAxis(0f, edge, gridStep(edge))
    }

    /** 3 to 6 gridlines on whole or half units, so 37.5 reads 0, 7.5, 15 and 75 reads 0, 15, 30. */
    internal fun gridStep(max: Float): Float {
        for (k in intArrayOf(4, 5, 3, 6)) {
            val s = max / k
            if (abs(s * 2 - (s * 2).roundToInt()) < 1e-4f) return s
        }
        return Columns.niceStep(max)
    }

    /** The line a chart draws for [metric], in its own unit, the declared guideline or else the first edge, or null without a scale. */
    fun guidelineOf(metric: MetricSpec): Float? = metric.healthScale?.line?.toFloat()
}
