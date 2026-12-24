package space.opensensor.model

/**
 * What LIVE shows for one template. [keys] are the LIVE keys of every column that has one. [temperature] is the first `Cel` column with a LIVE key, a `physicalMeasurement`
 * before any other role, so an air temperature wins over a board temperature. [humidity] is the first
 * `physicalMeasurement` column in `%` with a LIVE key, one of the temperature's own sensor before any
 * other, so the two shown together come from one sensor where they can. Both follow from the template,
 * never from a key name.
 */
class LiveColumns private constructor(
    val keys: Set<String>,
    val temperature: Datastream?,
    val humidity: Datastream?,
) {
    companion object {
        private const val CELSIUS = "Cel"
        private const val PERCENT = "%"

        fun of(template: BoardTemplate): LiveColumns {
            val shown = template.datastreams.filter { it.liveKey != null }
            val celsius = shown.filter { it.unit == CELSIUS }
            val temperature = celsius.firstOrNull { it.role == Role.PHYSICAL_MEASUREMENT } ?: celsius.firstOrNull()
            val percent = shown.filter { it.unit == PERCENT && it.role == Role.PHYSICAL_MEASUREMENT }
            return LiveColumns(
                keys = shown.mapNotNull { it.liveKey }.toSet(),
                temperature = temperature,
                humidity = percent.firstOrNull { it.sensor?.procedure == temperature?.sensor?.procedure } ?: percent.firstOrNull(),
            )
        }
    }
}
