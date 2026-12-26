package space.opensensor.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.protocol.LiveReading
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.StatLine
import space.opensensor.designsystem.StatusDot
import space.opensensor.designsystem.drawnNumbers
import space.opensensor.designsystem.drawnUnit
import space.opensensor.designsystem.hintColor
import space.opensensor.designsystem.notAvailableText
import space.opensensor.designsystem.preferredLanguage
import space.opensensor.designsystem.readsPlain
import space.opensensor.family.air.stepOf
import space.opensensor.model.ThingDatastream
import space.opensensor.strings.resources.now_waiting
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.env_unsupported
import space.opensensor.today.resources.metrics_title
import space.opensensor.today.resources.now_last_reading
import space.opensensor.today.resources.now_no_main_reading
import space.opensensor.today.resources.now_right_now
import space.opensensor.units.UnitFormatter
import space.opensensor.strings.resources.Res as SharedRes

/**
 * [value] in [column]'s display units, shown with the profile's decimals. A unit the reader's
 * system converts keeps its own decimals. A code shows the title of its class, else the class name.
 * Null for no reading, no class or a `nodata` one.
 */
internal fun formatReading(value: Double?, column: ThingDatastream, units: UnitFormatter): String? {
    val unit = column.displayUnit.orEmpty()
    val shown = units.value(value, unit)?.takeIf { it.isFinite() } ?: return null
    if (column.datastream.classes.isNotEmpty()) {
        return column.datastream.classOf(shown.toLong())?.takeUnless { it.nodata }?.let { it.title ?: it.name }
    }
    return units.format(value!!, unit, column.decimals)
}

/** The value of [column] in [reading] with its unit, both as drawn ([drawnNumbers], [drawnUnit]), or the words for a missing one. */
@Composable
internal fun readingText(reading: LiveReading?, column: ThingDatastream): String {
    val units = LocalTodayUnits.current
    val value = formatReading(reading?.value(column.name), column, units) ?: return notAvailableText()
    val unit = column.displayUnit?.takeIf { it.isNotEmpty() && column.datastream.classes.isEmpty() }?.let(units::unit)
    // The title of a class is a name, not a number.
    val drawn = if (column.datastream.classes.isEmpty()) drawnNumbers(value) else value
    return if (unit == null) drawn else "$drawn ${drawnUnit(unit)}"
}

/**
 * The hero of a thing without a family hero. The first primary column now, at the profile's display
 * step, with its label and unit. A published scale adds its step name beside the step colour, so
 * colour is never the only carrier. While `INFO` is pending it waits quietly. A thing whose primary
 * columns are all hidden or missing says it has no main reading.
 */
@Composable
internal fun GenericMetricHero(state: TodayUiState, modifier: Modifier = Modifier) {
    val receivedAt = state.snapshot.liveAtEpochMs
    val fresh = rememberIsFresh(receivedAt)
    val onCard = MaterialTheme.colorScheme.onPrimaryContainer
    val quiet = heroQuiet(onCard, MaterialTheme.colorScheme.primaryContainer)
    val column = state.capabilities.thing?.let(::heroColumn)
    BrandCard(modifier = modifier, tone = CardTone.HERO) {
        CardHeaderWithAge(stringResource(if (fresh) Res.string.now_right_now else Res.string.now_last_reading), receivedAt, color = quiet)
        Spacer(Modifier.height(8.dp))
        when {
            state.liveSupport == LiveSupport.PENDING -> BodyText(stringResource(SharedRes.string.now_waiting), style = MaterialTheme.typography.headlineSmall)
            state.liveSupport == LiveSupport.UNSUPPORTED -> BodyText(stringResource(Res.string.env_unsupported), style = MaterialTheme.typography.bodyMedium)
            column == null -> BodyText(stringResource(Res.string.now_no_main_reading), style = MaterialTheme.typography.headlineSmall)
            else -> HeroValue(column, state.reading, fresh, onCard, quiet)
        }
    }
}

@Composable
internal fun HeroValue(column: ThingDatastream, reading: LiveReading?, fresh: Boolean, onCard: Color, quiet: Color) {
    val raw = reading?.value(column.name)
    val units = LocalTodayUnits.current
    // Label, value and unit read as one element ("Soil moisture, 31, %").
    Column(Modifier.semantics(mergeDescendants = true) {}) {
        FitText(column.localLabel(), style = MaterialTheme.typography.titleMedium, color = quiet)
        val value = drawnNumbers(formatReading(raw, column, units) ?: notAvailableText())
        FitText(value, Modifier.readsPlain(value), style = MaterialTheme.typography.displayLarge, color = if (fresh) onCard else quiet, maxLines = 1)
        column.displayUnit?.takeIf { it.isNotEmpty() && column.datastream.classes.isEmpty() }?.let {
            val unit = drawnUnit(units.unit(it))
            FitText(unit, Modifier.readsPlain(unit), style = MaterialTheme.typography.titleMedium, color = quiet, maxLines = 1)
        }
    }
    val step = raw?.let { column.scale?.stepOf(it) }
    if (step != null) {
        Spacer(Modifier.height(12.dp))
        Row(Modifier.semantics(mergeDescendants = true) {}, verticalAlignment = Alignment.CenterVertically, horizontalArrangement = Arrangement.spacedBy(8.dp)) {
            StatusDot(hintColor(step.colorHint) ?: quiet, size = 12)
            FitText(step.label.get(preferredLanguage()), style = MaterialTheme.typography.titleSmall, color = onCard)
        }
    }
    if (reading == null) {
        Spacer(Modifier.height(8.dp))
        BodyText(stringResource(SharedRes.string.now_waiting), style = MaterialTheme.typography.bodySmall, color = quiet)
    }
}

/** Detailed level: the thing's other readings, from [FamilyPresenter.otherReadings], one line each. */
@Composable
internal fun MetricsCard(state: TodayUiState, modifier: Modifier = Modifier) {
    BrandCard(modifier = modifier) {
        CardHeaderWithAge(stringResource(Res.string.metrics_title), state.snapshot.liveAtEpochMs)
        Spacer(Modifier.height(8.dp))
        state.presenter.otherReadings(state).forEach { StatLine(it.localLabel(), readingText(state.reading, it)) }
    }
}
