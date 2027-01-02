package space.opensensor.history

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.catch
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import kotlinx.datetime.DateTimeUnit
import kotlinx.datetime.TimeZone
import kotlinx.datetime.plus
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.ArchiveIndexRepair
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.MetricCatalog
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

/**
 * The chips on the History page of one sensor: its [own] generations, the newest first, then the other sensors on this phone, the
 * one with the newest reading first. So the sensor of the page is always the first chip, with the others beside it. Another
 * sensor without a reading that has a time has no chip.
 */
fun withOtherSensors(own: Flow<List<String>>, index: ArchiveIndex): Flow<List<String>> = combine(own, index.observeLatestTimed()) { mine, latest ->
    mine.asReversed() + (latest.keys - mine.toSet()).sortedWith(compareByDescending<String, Long?>(nullsFirst()) { latest[it] }.thenBy { it })
}.distinctUntilChanged()

/** The board of each Thing in [files] by the template its newest file names, null where none is known. */
internal fun boardNames(files: List<ArchiveRecord>, templates: FileTemplates): Map<String, String?> =
    files.groupBy { it.thing }.mapValues { (_, own) -> boardName(templates.newestOf(own)?.title) }

/** The board alone. The title of a template goes on with the sensors on it, which is too long for a chip. */
internal fun boardName(title: String?): String? = title?.substringBefore(" with ")?.trim()?.ifEmpty { null }

/** The [boardNames] of the whole archive, given again when a template arrives after its files. An archive that cannot be read names none. */
fun observeBoards(index: ArchiveIndex, templates: FileTemplates = FileTemplates.SERVED, catalog: MetricCatalog = MetricCatalog.shared): Flow<Map<String, String?>> =
    combine(index.observeAll(), catalog.unionOver(templates)) { records, _ -> boardNames(records, templates) }
        .distinctUntilChanged()
        .catch { emit(emptyMap()) }

/**
 * The boards of [things] for their chips. It reads the files only of those without a name in [names], as the others show their name.
 * A board comes again when a template arrives after its files.
 */
@OptIn(ExperimentalCoroutinesApi::class)
internal fun chipBoards(
    things: Flow<List<String>>,
    names: Flow<Map<String, SensorName>>,
    index: ArchiveIndex,
    templates: FileTemplates,
    catalog: MetricCatalog,
): Flow<Map<String, String?>> = combine(things, names) { list, known -> list.associateWith { known[it]?.name.isNullOrBlank() } }
    .distinctUntilChanged()
    .flatMapLatest { unnamed ->
        val none: Map<String, String?> = unnamed.mapValues { null }
        val read = unnamed.filterValues { it }.keys.map(index::observeThing)
        if (read.isEmpty()) {
            flowOf(none)
        } else {
            combine(combine(read) { it.toList().flatten() }, catalog.unionOver(templates)) { records, _ -> none + boardNames(records, templates) }
                .catch { emit(none) }
        }
    }
    .distinctUntilChanged()

/** The start of a Thing id, which its export carries in its name too. */
private const val ID_CHARS = 8

/** A saved sensor a Thing belongs to. [name] is its own name, null when it has none. [earlier] is true for an identity it had before. */
data class SensorName(val name: String?, val earlier: Boolean = false)

/**
 * The words of one chip. With [HistoryUiState.boards] the chips are different sensors ([sensorLabel]). Without boards it is
 * one of [generation] of the same sensor.
 */
internal fun thingLabel(thing: String, state: HistoryUiState, sensor: String, earlier: String, generation: String, withId: Boolean): String {
    val boards = state.boards
    if (boards == null) return if (withId) nameWithId(generation, thing) else generation
    return sensorLabel(thing, state.things, boards, sensor, state.sensorNames, earlier, withId)
}

/**
 * One of the different sensors [things] by its own name in [names], else its board in [boards], else [sensor]. An earlier
 * identity of a saved sensor says [earlier] too. The start of the id follows where that does not tell it from the others.
 */
fun sensorLabel(thing: String, things: List<String>, boards: Map<String, String?>, sensor: String, names: Map<String, SensorName> = emptyMap(), earlier: String = "", withId: Boolean = false): String {
    fun words(of: String): String {
        val saved = names[of]
        val base = saved?.name?.ifBlank { null } ?: boards[of] ?: sensor
        return if (saved?.earlier == true) "$base · $earlier" else base
    }
    val name = words(thing)
    val unclear = things.count { words(it) == name } > 1 || (names[thing]?.name.isNullOrBlank() && boards[thing] == null)
    return if (withId || unclear) nameWithId(name, thing) else name
}

private fun nameWithId(name: String, thing: String) = "$name · ${thing.take(ID_CHARS)}"

private const val NS = 1_000_000_000L
