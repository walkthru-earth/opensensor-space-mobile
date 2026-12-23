package space.opensensor.family.air

import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.MetricSpec
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.stateOf
import space.opensensor.data.protocol.LiveReading
import space.opensensor.model.Basis
import space.opensensor.model.Datastream
import space.opensensor.model.SensorState
import space.opensensor.model.Thing
import space.opensensor.model.stateGate

/**
 * The air metrics of one Thing, each found by `opensensor:property` ([AirColumns]) and taken from the
 * Thing's own catalog ([MetricCatalog.of]), so a new board with the air properties needs no app change.
 * Screens and flows read [pm25], [pm25Corrected] and [of].
 *
 * The named metrics below ([PM25], [PM25_CORRECTED] and the rest) are the bundled CoreS3 and Waveshare
 * columns, for tests, previews and the benchmark. Each resolves from [MetricCatalog.shared] on every
 * read, so it follows the families the app installed ([Metrics.install]). Generic code reads [Metrics]
 * and never these.
 */
object AirMetrics {
    /** The stored PM2.5 metric of [thing], or null for a thing without one. */
    fun pm25(thing: Thing): MetricSpec? = of(thing, thing.air?.pm25)

    /** The corrected view of [thing]'s PM2.5 (#92), the derived metric of its property and sensor, or null when it has none. */
    fun pm25Corrected(thing: Thing): MetricSpec? {
        val stored = pm25(thing) ?: return null
        return MetricCatalog.of(thing).firstOrNull { it.derived && it.basis == Basis.CORRECTED && it.sameSource(stored) }
    }

    /** The stored metric of [column] on [thing], or null without [column] or for a column the profile hides. */
    fun of(thing: Thing, column: Datastream?): MetricSpec? {
        val name = column?.name ?: return null
        return MetricCatalog.of(thing).firstOrNull { !it.derived && it.column == name }
    }

    /** PM2.5 with the US EPA humidity correction, from the stored CF=1 PM2.5 and RH, row by row. Nothing stored changes. */
    val PM25_CORRECTED: MetricSpec get() = named(AirFamily.PM25_CORRECTED_ID)

    /** The sensor's own atmospheric PM2.5, as stored. */
    val PM25: MetricSpec get() = named(AirFamily.PM25)
    val PM10: MetricSpec get() = named(AirFamily.PM10)
    val PM1: MetricSpec get() = named(AirFamily.PM1)

    val PARTICLES_GT03: MetricSpec get() = named("particles_gt03_per_01l")
    val PARTICLES_GT25: MetricSpec get() = named("particles_gt25_per_01l")

    /** Null on CoreS3 (SHT20 address collision), written by the Waveshare PMS5003T. A null RH leaves PM2.5 raw. */
    val AMBIENT_TEMP: MetricSpec get() = named("ambient_temperature_c")
    val HUMIDITY: MetricSpec get() = named(AirFamily.RELATIVE_HUMIDITY)

    private fun named(id: String): MetricSpec = requireNotNull(MetricCatalog.shared.byId(id)) { "no bundled template has $id" }
}

/**
 * The air columns this sample is read by, those of the sensor the thing opens on ([Thing.air]). While that
 * sensor is absent, another particle sensor of the board that is there stands in, one with a valid reading
 * first and else the first in template order. It keeps its own columns and name, so nothing is read or
 * stored under the name of the absent one. With no other sensor there, the absent one stays. A sensor
 * whose template names no status column is there while it has a value ([hasValidPm25]).
 */
val LiveReading.airNow: AirColumns?
    get() {
        val opens = thing.air ?: return null
        if (stateOf(opens.pm25.name)?.absent != true) return opens
        val there = AirColumns.all(thing.template).filter { declares(it.pm25.name) && (hasValidPm25(it) || stateOf(it.pm25.name)?.absent == false) }
        return there.firstOrNull(::hasValidPm25) ?: there.firstOrNull() ?: opens
    }

/** True while [airNow] is another sensor than the one the thing opens on. */
val LiveReading.airStandsIn: Boolean get() = airNow?.pm25?.name != thing.air?.pm25?.name

/**
 * The particle sensor state, the state of the status column that gates the PM2.5 of [airNow]
 * (`sensor_status` on every board for its plain columns). Null when the thing has no
 * PM2.5, its template gates it by no status column ([pmGated]) or the sample has no reading of its status
 * now. Absent only when no particle sensor answers.
 */
val LiveReading.pmState: SensorState? get() = airNow?.let { stateOf(it.pm25.name) }

/** True when the template gates the PM2.5 of [airNow] by a status column. A `finite` gate or none at all has no state to wait for. */
val LiveReading.pmGated: Boolean get() = airNow?.let { thing.stateGate(it.pm25.name) } != null

/** True when the particle sensor has a valid reading now, by its status, or by a finite value when no status gates it. */
val LiveReading.pmValid: Boolean get() = airNow?.let(::hasValidPm25) == true

private fun LiveReading.hasValidPm25(air: AirColumns): Boolean =
    if (thing.stateGate(air.pm25.name) != null) stateOf(air.pm25.name)?.valid == true else value(air.pm25.name) != null
