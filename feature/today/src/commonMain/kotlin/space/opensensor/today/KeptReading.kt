package space.opensensor.today

import androidx.compose.foundation.layout.Arrangement
import androidx.compose.foundation.layout.BoxWithConstraints
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.FlowRow
import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.foundation.layout.height
import androidx.compose.foundation.layout.padding
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.platform.LocalDensity
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.LatestDays
import space.opensensor.data.history.LatestReading
import space.opensensor.data.history.LatestReadings
import space.opensensor.data.history.MetricSpec
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.CardTone
import space.opensensor.designsystem.Eyebrow
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.PeacockExpression
import space.opensensor.designsystem.PeacockPortrait
import space.opensensor.designsystem.QcFlagLine
import space.opensensor.designsystem.drawnNumbers
import space.opensensor.designsystem.drawnUnit
import space.opensensor.designsystem.metricLabel
import space.opensensor.designsystem.readsPlain
import space.opensensor.designsystem.rememberNowMillis
import space.opensensor.family.air.AirMood
import space.opensensor.family.air.hasMoods
import space.opensensor.family.air.stepOf
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.kept_none
import space.opensensor.today.resources.kept_not_connected
import space.opensensor.today.resources.kept_quarter
import space.opensensor.today.resources.kept_time_unknown
import space.opensensor.today.resources.now_last_reading
import space.opensensor.today.resources.now_unrated_simple
import space.opensensor.units.decimal

/** What this phone kept of a sensor, from the archive and never from a link. [metrics] can stand for its main reading, best first. */
data class KeptThing(val thing: String, val metrics: List<MetricSpec>)

/** The newest reading of a sensor on this phone. [reading] is null when the archive was read and has none. */
data class KeptReading(val reading: LatestReading?) {
    /** Whether its time lies ahead of [nowMs], so a clock was wrong and nobody can say how old it is. The quarter that runs ends a little ahead. */
    fun isAheadOf(nowMs: Long): Boolean = reading != null && reading.endEpochS * 1000 > nowMs + QUARTER_MS
}

private const val QUARTER_MS = 15 * 60_000L

/** The [KeptThing] of the saved Thing UUID in [thing], from the History tiers. Null without a saved one. */
@OptIn(ExperimentalCoroutinesApi::class)
fun keptThing(thing: Flow<String?>, tiers: HistoryTiers, metrics: (thing: String) -> Flow<List<MetricSpec>>): Flow<KeptThing?> =
    thing.distinctUntilChanged().flatMapLatest { id ->
        if (id.isNullOrBlank()) {
            flowOf(null)
        } else {
            combine(tiers.observeMetricsWithData(id), metrics(id)) { ids, known -> KeptThing(id, LatestDays.candidatesOf(known.filter { it.id in ids })) }
        }
    }.distinctUntilChanged()

/** The [KeptReading] of the saved Thing UUID in [thing], the same one the own pin of Discover shows. */
@OptIn(ExperimentalCoroutinesApi::class)
fun keptReading(thing: Flow<String?>, tiers: HistoryTiers, metrics: (thing: String) -> Flow<List<MetricSpec>>): Flow<KeptReading> =
    thing.distinctUntilChanged().flatMapLatest { id ->
        if (id.isNullOrBlank()) flowOf(KeptReading(null)) else LatestReadings.observe(tiers, id, metrics(id)).map(::KeptReading)
    }

/**
 * The hero while the sensor is away or has not answered yet: the last 15 minutes this phone has of it, with their age. It is
 * told as the past, so the peacock sleeps and there is no advice, only the name of the mood. [notConnected] adds how new
 * readings come, which a link that failed for a known reason leaves to the banner.
 */
@Composable
internal fun KeptReadingCard(kept: KeptReading, notConnected: Boolean, level: DetailLevel, modifier: Modifier = Modifier) {
    val quiet = heroQuiet(MaterialTheme.colorScheme.onPrimaryContainer, MaterialTheme.colorScheme.primaryContainer)
    val fontScale = LocalDensity.current.fontScale
    val reading = kept.reading
    BoxWithConstraints(modifier.fillMaxWidth()) {
        val stacked = heroStacked(maxWidth, fontScale)
        val portraitSize = if (maxWidth < 340.dp) 136.dp else 176.dp
        BrandCard(tone = CardTone.HERO) {
            FlowRow(Modifier.fillMaxWidth(), horizontalArrangement = Arrangement.SpaceBetween, itemVerticalAlignment = Alignment.CenterVertically) {
                Eyebrow(stringResource(Res.string.now_last_reading), color = quiet, heading = true, modifier = Modifier.padding(end = 12.dp))
                if (reading != null) KeptAge(kept, reading.endEpochS * 1000, quiet)
            }
            Spacer(Modifier.height(4.dp))
            if (reading == null) {
                BodyText(stringResource(Res.string.kept_none), style = MaterialTheme.typography.headlineSmall)
            } else if (reading.metric.healthScale == null) {
                KeptValue(reading, level, quiet)
            } else if (stacked) {
                Column(Modifier.fillMaxWidth(), horizontalAlignment = Alignment.CenterHorizontally) {
                    PeacockPortrait(PeacockExpression.SLEEPING, size = portraitSize)
                    Spacer(Modifier.height(8.dp))
                    KeptValue(reading, level, quiet, Modifier.fillMaxWidth())
                }
            } else {
                Row(verticalAlignment = Alignment.CenterVertically) {
                    PeacockPortrait(PeacockExpression.SLEEPING, size = portraitSize)
                    Spacer(Modifier.width(14.dp))
                    KeptValue(reading, level, quiet, Modifier.weight(1f))
                }
            }
            // Simple leaves the mood out when every row failed a check.
            val judged = reading?.let { if (level.detailed) it.mean else it.passedMean }
            val mood = judged?.let { mean -> reading.metric.healthScale?.takeIf { it.hasMoods }?.stepOf(mean.decimal())?.let(AirMood::of) }
            if (mood != null) {
                Spacer(Modifier.height(12.dp))
                MoodPill(mood)
            }
            if (reading != null && level.detailed && reading.flags != 0) {
                Spacer(Modifier.height(8.dp))
                QcFlagLine(reading.flags, color = quiet)
            }
            if (reading != null && !level.detailed && reading.passedMean == null) {
                Spacer(Modifier.height(12.dp))
                BodyText(stringResource(Res.string.now_unrated_simple), style = MaterialTheme.typography.bodyLarge)
            }
            if (notConnected) {
                Spacer(Modifier.height(12.dp))
                BodyText(stringResource(Res.string.kept_not_connected), style = MaterialTheme.typography.bodyLarge)
            }
        }
    }
}

/** A leaf that owns the clock, so the card around it does not recompose every second. */
@Composable
private fun KeptAge(kept: KeptReading, endEpochMs: Long, color: Color) {
    val now = rememberNowMillis()
    val age = if (kept.isAheadOf(now)) stringResource(Res.string.kept_time_unknown) else rememberAgoFormatter(seconds = false)(now - endEpochMs)
    Text(age, style = MaterialTheme.typography.titleSmall, color = color)
}

/** The value, its name and what it averages, as one element for a screen reader. */
@Composable
private fun KeptValue(reading: LatestReading, level: DetailLevel, quiet: Color, modifier: Modifier = Modifier) {
    val units = LocalTodayUnits.current
    val metric = reading.metric
    // Simple leaves out the rows that failed a check, when others are left.
    val mean = (if (level.detailed) reading.mean else reading.passedMean) ?: reading.mean
    Column(modifier.semantics(mergeDescendants = true) {}) {
        val value = drawnNumbers(units.formatAverage(mean.decimal(), metric.unit, metric.decimals, metric.healthScale?.edges.orEmpty()))
        FitText(value, Modifier.readsPlain(value), style = MaterialTheme.typography.displayMedium, color = quiet, maxLines = 1)
        val name = "${metricLabel(metric)}  ${drawnUnit(units.unit(metric.unit))}".trimEnd()
        FitText(name, Modifier.readsPlain(name), style = MaterialTheme.typography.titleMedium, color = quiet)
        FitText(stringResource(Res.string.kept_quarter), style = MaterialTheme.typography.bodyMedium, color = quiet)
    }
}
