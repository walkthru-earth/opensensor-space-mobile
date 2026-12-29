package space.opensensor.history

import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.ArchiveIndexRepair
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.localDateOf
import space.opensensor.data.history.startOfDay

/** The archive card's counts. A copy whose Hive path names another producer thing is kept apart. */
data class HistoryFileCounts(
    val withTime: Int = 0,
    val total: Int = 0,
    val pending: Int = 0,
    val failed: Int = 0,
    val otherThing: Int = 0,
    val estimated: Int = 0,
    val untimed: Int = 0,
    /** Files of a footer version this app does not read. They stay in Files. */
    val otherFormat: Int = 0,
)

fun countHistoryFiles(files: List<ArchiveRecord>): HistoryFileCounts {
    val (other, own) = files.partition { file ->
        val producer = ArchiveIndexRepair.producerThing(file.name)
        producer != null && producer != file.thing
    }
    val telemetry = own.filter { it.isTelemetry }
    return HistoryFileCounts(
        withTime = telemetry.count { it.isIndexed && it.hasUtc },
        total = own.size,
        pending = own.count { it.awaitsIndex },
        failed = own.count { it.indexError != null && !it.isOtherFormat },
        otherFormat = own.count { it.isOtherFormat },
        otherThing = other.size,
        estimated = telemetry.count { it.isIndexed && it.hasEstimatedUtc },
        untimed = telemetry.count { it.isIndexed && !it.hasUtc && !it.hasEstimatedUtc },
    )
}

/**
 * The thing History opens on. An explicit chip choice wins. Otherwise [current], unless it has no
 * timed readings yet while another of [things] has, then the one with the latest reading. [latest]
 * is [ArchiveIndex.latestTimedEnds], per thing the end of its latest timed reading, null when its
 * timed files have no end, which ranks below any real end.
 */
fun preferredHistoryThing(current: String?, things: List<String>, latest: Map<String, Long?>, selected: String?): String? {
    if (selected != null && selected in things) return selected
    if (current == null || current !in things) return current
    if (current in latest) return current
    return things.filter { it in latest }.maxWithOrNull(compareBy(nullsFirst()) { latest[it] }) ?: current
}

/** End of the local calendar day containing the thing's most recent archived reading. */
fun latestHistoryDayEnd(files: List<ArchiveRecord>, zone: TimeZone): Long? = files.asSequence()
    .filter { it.isIndexed && it.isTelemetry }
    .mapNotNull { it.timelineLastNs }
    .maxOrNull()
    ?.let { ns -> startOfDay(localDateOf(ns.floorDiv(NS), zone).plus(1, DateTimeUnit.DAY), zone) }

/**
 * The archived things ordered oldest reading first, so the last one is the most recent. A thing
 * with no timed reading comes first, below any real end. iOS has no thing epoch table yet, so its
 * chips are the things of the phone archive.
 */
fun archiveThings(files: List<ArchiveRecord>): List<String> = files.groupBy { it.thing }
    .map { (thing, rows) -> thing to rows.filter { it.isIndexed && it.isTelemetry }.mapNotNull { it.timelineLastNs }.maxOrNull() }
    .sortedWith(compareBy<Pair<String, Long?>, Long?>(nullsFirst()) { it.second }.thenBy { it.first })
    .map { it.first }

/** The board of each Thing in [files] by the template its newest file names, null where none is known. */
internal fun boardNames(files: List<ArchiveRecord>, templates: FileTemplates): Map<String, String?> =
    files.groupBy { it.thing }.mapValues { (_, own) -> boardName(templates.newestOf(own)?.title) }

/** The board alone. The title of a template goes on with the sensors on it, which is too long for a chip. */
internal fun boardName(title: String?): String? = title?.substringBefore(" with ")?.trim()?.ifEmpty { null }

/** The start of a Thing id, which its export carries in its name too. */
private const val ID_CHARS = 8

/** A saved sensor a Thing belongs to. [name] is its own name, null when it has none. [earlier] is true for an identity it had before. */
data class SensorName(val name: String?, val earlier: Boolean = false)

/**
 * The words of one chip. With [HistoryUiState.boards] the chips are different sensors, each by its own name, else
 * its board, else [sensor], and an earlier identity of a saved sensor says [earlier] too. The start of the id follows
 * where that does not tell it from the others. Without boards it is one of [generation] of the same sensor.
 */
internal fun thingLabel(thing: String, state: HistoryUiState, sensor: String, earlier: String, generation: String, withId: Boolean): String {
    val boards = state.boards
    fun words(of: String): String {
        val saved = state.sensorNames[of]
        val base = saved?.name?.ifBlank { null } ?: boards?.get(of) ?: sensor
        return if (saved?.earlier == true) "$base · $earlier" else base
    }
    val name = if (boards == null) generation else words(thing)
    val unclear = boards != null && (state.things.count { words(it) == name } > 1 || (state.sensorNames[thing]?.name.isNullOrBlank() && boards[thing] == null))
    return if (withId || unclear) "$name · ${thing.take(ID_CHARS)}" else name
}

private const val NS = 1_000_000_000L
