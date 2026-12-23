package space.opensensor.today

import androidx.compose.foundation.layout.Row
import androidx.compose.foundation.layout.Spacer
import androidx.compose.foundation.layout.height
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.Composable
import androidx.compose.ui.Alignment
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.heading
import androidx.compose.ui.semantics.semantics
import androidx.compose.ui.unit.dp
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.history.stateOf
import space.opensensor.data.protocol.LiveReading
import space.opensensor.designsystem.BodyText
import space.opensensor.designsystem.BrandCard
import space.opensensor.designsystem.Eyebrow
import space.opensensor.designsystem.FitText
import space.opensensor.designsystem.StatLine
import space.opensensor.model.Role
import space.opensensor.model.SensorState
import space.opensensor.model.Thing
import space.opensensor.model.ThingDatastream
import space.opensensor.today.resources.Res
import space.opensensor.today.resources.sensor_absent
import space.opensensor.today.resources.sensors_title

/** One sensor of a thing and the measured columns LIVE shows from it, in template order. */
data class SensorReadings(val name: String, val columns: List<ThingDatastream>) {
    /** What the sensor says of itself in [reading], from the status column that gates its values, null without one. */
    fun stateIn(reading: LiveReading?): SensorState? = columns.firstNotNullOfOrNull { reading?.stateOf(it.name) }
}

/**
 * The sensors of [thing] beside the one [headline] comes from, the column the hero shows, each with its own columns, so
 * two sensors that measure one quantity show side by side and never as one value. Only sensors the
 * profile names ([ThingDatastream.sensorName]), so a board with one sensor per quantity has none.
 * [unshown] are columns of the headline sensor no other card shows ([FamilyPresenter.unshown]), listed here.
 */
fun otherSensors(thing: Thing, headline: ThingDatastream, unshown: Set<String> = emptySet()): List<SensorReadings> = thing.datastreams
    .filter { it.datastream.role == Role.PHYSICAL_MEASUREMENT && it.datastream.liveKey in thing.live.keys && (it.sensorName != headline.sensorName || it.name in unshown) }
    .mapNotNull { column -> column.sensorName?.let { it to column } }
    .groupBy({ it.first }, { it.second })
    .map { (name, columns) -> SensorReadings(name, columns) }

/**
 * Detailed level: each other sensor of the board under its own name, with its state when it is not
 * valid. A sensor that is absent lists no values. One that is warming up, stale or failed lists them
 * as [NO_VALUE], never as zero.
 */
@Composable
internal fun OtherSensorsCard(state: TodayUiState, modifier: Modifier = Modifier) {
    val units = LocalTodayUnits.current
    val reading = state.reading
    BrandCard(modifier = modifier) {
        Row(verticalAlignment = Alignment.CenterVertically) {
            Eyebrow(stringResource(Res.string.sensors_title), modifier = Modifier.weight(1f), heading = true)
            FreshnessLabel(state.snapshot.liveAtEpochMs)
        }
        state.otherSensors.forEach { sensor ->
            val now = sensor.stateIn(reading)
            Spacer(Modifier.height(12.dp))
            FitText(sensor.name, style = MaterialTheme.typography.titleSmall, modifier = Modifier.semantics { heading() })
            if (now != null && !now.valid) {
                BodyText(
                    if (now.absent) stringResource(Res.string.sensor_absent) else now.titleText(),
                    style = MaterialTheme.typography.bodyMedium,
                    color = MaterialTheme.colorScheme.onSurfaceVariant,
                )
            }
            if (now?.absent != true) {
                sensor.columns.forEach { column ->
                    val unit = column.displayUnit?.takeIf { it.isNotEmpty() }?.let(units::unit)
                    val value = formatReading(reading?.value(column.name), column, units)
                    StatLine(column.localLabel(), if (unit == null || value == NO_VALUE) value else "$value $unit")
                }
            }
        }
    }
}
