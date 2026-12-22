package space.opensensor.model

/**
 * Which sensor each column comes from, for a board where several sensors measure one quantity. Two
 * columns may share an `opensensor:property`, and only their `opensensor:procedure` tells them apart,
 * so a value is never named by its property alone there.
 */
object SensorNames {
    /**
     * The sensor name by column for [columns], the ones a template shows. A sensor is named when it
     * measures (`physicalMeasurement`) a property another sensor of the board measures too, and then on
     * every column of its procedure, so its other quantities and its status say the same name. Empty
     * for a board whose sensors share no property. [templateTitle] gives the spelling, see [of].
     */
    fun byColumn(columns: List<Datastream>, templateTitle: String?): Map<String, String> {
        val shared = columns.filter { it.role == Role.PHYSICAL_MEASUREMENT && it.property != null && it.sensor != null }
            .groupBy({ it.property!!.id }, { it.sensor!!.procedure })
            .values.map { it.toSet() }.filter { it.size > 1 }.flatten().toSet()
        if (shared.isEmpty()) return emptyMap()
        return columns.mapNotNull { ds -> ds.sensor?.procedure?.takeIf { it in shared }?.let { ds.name to of(it, templateTitle) } }.toMap()
    }

    /** The word of [templateTitle] that spells [procedure], `ABC123` for `abc123`, else [procedure] in capitals. */
    fun of(procedure: String, templateTitle: String?): String =
        templateTitle?.split(' ', ',')?.firstOrNull { it.equals(procedure, ignoreCase = true) } ?: procedure.uppercase()

    /** [label] followed by [sensor], or [label] alone without one or when it already names it. */
    fun label(label: String, sensor: String?): String =
        if (sensor == null || label.contains(sensor, ignoreCase = true)) label else "$label · $sensor"

    /** [label] of every language, each followed by [sensor]. */
    fun label(label: LocalizedText, sensor: String?): LocalizedText =
        if (sensor == null) label else LocalizedText(label.byLanguage.mapValues { (_, text) -> label(text, sensor) })
}
