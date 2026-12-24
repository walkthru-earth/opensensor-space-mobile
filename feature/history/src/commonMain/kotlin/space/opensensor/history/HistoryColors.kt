package space.opensensor.history

import androidx.compose.material3.ColorScheme
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.graphics.Color
import space.opensensor.data.history.MetricSpec
import space.opensensor.designsystem.hintColor
import space.opensensor.designsystem.moodWord
import space.opensensor.designsystem.preferredLanguage
import space.opensensor.family.air.AirMood
import space.opensensor.family.air.WhoStep
import space.opensensor.family.air.citesWho
import space.opensensor.family.air.hasMoods
import space.opensensor.family.air.hasWhoLine
import space.opensensor.family.air.stepOf
import space.opensensor.model.HealthScale
import space.opensensor.units.UnitFormatter
import space.opensensor.units.decimal
import space.opensensor.designsystem.color as designSystemColor
import space.opensensor.designsystem.contrastRatio as designSystemContrastRatio
import space.opensensor.designsystem.onBand as designSystemOnBand
import space.opensensor.designsystem.relativeLuminance as designSystemRelativeLuminance

// History's WHO colour helpers delegate to :ui:designsystem (ColorContrast.kt). The ARGB values live
// only in :family:air (WhoStep). Any other scale brings its own colours, names, source and period.

internal fun WhoStep.color(): Color = designSystemColor()

internal fun AirMood.color(): Color = step.color()

/** This metric's scale when it speaks in moods ([hasMoods]), with the WHO colours. */
internal val MetricSpec.moodScale: HealthScale? get() = healthScale?.takeIf { it.hasMoods }

/** True when the dashed line is the WHO 24 hour guideline ([hasWhoLine]), so it may carry those words. */
internal val MetricSpec.whoLine: Boolean get() = healthScale?.hasWhoLine == true

/** The mood of [value], or null for a metric whose scale has none. */
internal fun MetricSpec.scaleMoodOf(value: Double): AirMood? = moodScale?.stepOf(value)?.let { AirMood.of(it) }

/** True when the step names of this metric may show. Simple ([detailed] false) leaves out those of a scale that [citesWho]. */
internal fun MetricSpec.namesSteps(detailed: Boolean): Boolean = detailed || healthScale?.citesWho != true

/** The colour of [value]'s step, WHO's own or the scale's hint. [neutral] for no scale, no step or no hint. */
internal fun MetricSpec.valueColor(value: Double, neutral: Color): Color {
    moodScale?.let { return it.stepOf(value)?.color() ?: neutral }
    val scale = healthScale ?: return neutral
    return scale.stepIndexOf(value)?.let { scale.steps.getOrNull(it)?.colorHint }?.let(::hintColor) ?: neutral
}

/** [valueColor] as large text on the surface, or the normal text colour without a step or below 3 to 1. */
@Composable
internal fun MetricSpec.valueTextColor(value: Double?): Color {
    val normal = MaterialTheme.colorScheme.onSurface
    val color = value?.let { valueColor(it, normal) } ?: return normal
    return if (contrastRatio(color, MaterialTheme.colorScheme.surface) >= LARGE_TEXT_CONTRAST) color else normal
}

/** The colours under a WHO mark. [track] sits under the see-through step colour, [border] outlines it with 3 to 1 on the card. */
internal data class MarkColors(val border: Color, val track: Color)

internal fun markColors(scheme: ColorScheme): MarkColors = MarkColors(border = scheme.outline, track = scheme.surfaceContainerHighest)

/**
 * How much of a mark a step fills, the cue that does not rely on colour. The first step fills a
 * little over a third, each step after it more, the last step all of it, whatever the number of
 * [steps]. A value without a step (null) fills the whole mark.
 */
internal fun stepShare(step: Int?, steps: Int): Float =
    if (step == null || steps < 2) 1f else MIN_STEP_SHARE + (1f - MIN_STEP_SHARE) * step / (steps - 1)

/** [stepShare] of [value] on this metric's scale. */
internal fun MetricSpec.shareOf(value: Double): Float = healthScale?.let { stepShare(it.stepIndexOf(value), it.size) } ?: 1f

private const val MIN_STEP_SHARE = 0.35f

/** Ink drawn on a band colour, whichever of dark or light contrasts more. */
internal fun onBand(band: Color): Color = designSystemOnBand(band)

internal const val LARGE_TEXT_CONTRAST = space.opensensor.designsystem.LARGE_TEXT_CONTRAST

/** WCAG 2 relative luminance of an opaque sRGB colour. */
internal fun relativeLuminance(c: Color): Double = designSystemRelativeLuminance(c)

/** WCAG 2 contrast ratio, 1 to 21. */
internal fun contrastRatio(a: Color, b: Color): Double = designSystemContrastRatio(a, b)

@Composable
internal fun AirMood.titleText(): String = moodWord(step)

/**
 * The name this metric's scale gives the step [value] falls in, in [language], or null for a metric
 * without a scale or a non-finite value. The words are the scale's own (the stac-opensensor registry's
 * for a family scale, the Collection's for a feed), so the app keeps no copy of them.
 */
internal fun MetricSpec.stepName(value: Double, language: String): String? = healthScale?.stepName(value, language)

/**
 * How History writes [value], a mean of this metric, by the average rule of [UnitFormatter.formatAverage].
 * A peak beside a mean takes the same rule, so one card shows one precision.
 */
internal fun MetricSpec.valueText(value: Float, units: UnitFormatter): String =
    units.formatAverage(value.decimal(), unit, decimals, healthScale?.edges.orEmpty())

/**
 * The words for a value of [metric], by its scale. The mood on a scale that has moods, then the step's
 * own name where it may show ([namesSteps]), so Simple never names WHO and any other scale names its
 * step at every level. Empty without a scale.
 */
@Composable
internal fun stepWords(metric: MetricSpec, stepNamed: Boolean): (Double) -> List<String> {
    val moods = AirMood.entries.associateWith { it.titleText() }
    val language = preferredLanguage()
    val named = metric.namesSteps(stepNamed)
    return { value -> listOfNotNull(metric.scaleMoodOf(value)?.let { moods[it] }, if (named) metric.stepName(value, language) else null) }
}
