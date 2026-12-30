package space.opensensor.demo

import space.opensensor.model.BoardTemplate
import space.opensensor.model.Datastream
import space.opensensor.model.GateValue
import space.opensensor.model.ValidityGate
import kotlin.random.Random

/**
 * Readings for [streams] of [template], from the template alone.
 *
 * - A column that gates another (`valid_when` equals) carries the value that opens the gate.
 * - A coded column carries its first class that is not nodata.
 * - A ranged column wanders slowly around a resting level inside its plausible range. Every column takes
 *   the same step, so columns of one range stay equal and no row contradicts itself.
 */
internal class DemoValues(template: BoardTemplate, private val streams: List<Datastream>, private val rnd: Random) {

    /** Column to the value that opens every gate reading it. */
    private val gateOpeners: Map<String, Double> = template.datastreams
        .mapNotNull { (it.validWhen as? ValidityGate.Equals) }
        .mapNotNull { gate ->
            when (val value = gate.value) {
                is GateValue.Number -> gate.column to value.value
                is GateValue.Flag -> gate.column to if (value.value) 1.0 else 0.0
                is GateValue.Text -> null
            }
        }
        .toMap()

    private val levels: MutableMap<String, Double> = streams.associateTo(mutableMapOf()) { it.name to rest(it) }

    /** Move every ranged value one small step, pulled back towards its resting level. */
    fun step() {
        val shared = rnd.nextDouble(-1.0, 1.0)
        for (stream in streams) {
            val (min, max) = bounds(stream)
            val now = levels.getValue(stream.name)
            val pull = (rest(stream) - now) * 0.2
            levels[stream.name] = (now + pull + shared * (max - min) * 0.004).coerceIn(min, max)
        }
    }

    operator fun get(stream: Datastream): Double =
        gateOpeners[stream.name]
            ?: stream.classes.firstOrNull { !it.nodata }?.value?.toDouble()
            ?: levels.getValue(stream.name)

    private fun bounds(stream: Datastream): Pair<Double, Double> =
        stream.plausibleRange?.let { it.min to it.max } ?: (0.0 to FALLBACK_SPAN)

    /** Room temperature for a Celsius column, the middle for a share or a voltage, else just above the floor. */
    private fun rest(stream: Datastream): Double {
        val (min, max) = bounds(stream)
        val level = when (stream.unit) {
            "Cel" -> ROOM_CELSIUS
            "%", "mV", "V" -> (min + max) / 2
            else -> min + (max - min) * 0.02
        }
        return level.coerceIn(min, max)
    }

    private companion object {
        const val ROOM_CELSIUS = 22.0

        /** The span of a column whose template gives no plausible range. */
        const val FALLBACK_SPAN = 100.0
    }
}
