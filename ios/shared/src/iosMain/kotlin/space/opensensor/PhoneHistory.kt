package space.opensensor

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import space.opensensor.archive.ArchiveIndex
import space.opensensor.data.history.CellTrackReader
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistorySeriesReader
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.MetricCatalog
import space.opensensor.history.HistoryController
import space.opensensor.history.SensorName
import space.opensensor.history.archiveThings
import space.opensensor.history.withOtherSensors
import space.opensensor.settings.nicknameOf

/**
 * History over the same offline index the sync runner writes. A sensor entry opens on that sensor and offers
 * the others of this iPhone beside it. The My devices shortcut ([PHONE_ARCHIVE]) offers the whole phone archive, whose
 * things are different sensors with the names saved on this iPhone.
 */
internal fun historyController(
    address: String,
    devices: DevicesBridge,
    scope: CoroutineScope,
    reader: HistorySeriesReader,
    tiers: HistoryTiers,
    index: ArchiveIndex,
    tracks: CellTrackReader,
    nicknames: Flow<Map<String, String>> = flowOf(emptyMap()),
): HistoryController {
    val wholePhone = address == PHONE_ARCHIVE
    val own = if (wholePhone) null else devices.known.map { devices.thingsFor(address).asReversed() }
    val things = own?.let { withOtherSensors(it, index) } ?: index.observeAll().map(::archiveThings)
    return HistoryController(
        scope = scope,
        reader = reader,
        tiers = tiers,
        index = index,
        catalog = MetricCatalog.shared,
        templates = FileTemplates.SERVED,
        currentThing = if (wholePhone) things.map { it.lastOrNull() } else devices.known.map { devices.thingFor(address) },
        things = things,
        trackWindow = tracks::observeWindow,
        severalSensors = true,
        sensorNames = combine(devices.known, nicknames, ::sensorNames),
        own = own,
    )
}

/** The saved sensor of each Thing, by what the person calls it, else by its own name. A Thing that is current on one record is never earlier through another. */
internal fun sensorNames(records: List<KnownRecord>, nicknames: Map<String, String> = emptyMap()): Map<String, SensorName> {
    fun name(r: KnownRecord) = nicknames.nicknameOf(r.peripheral) ?: r.name
    return records.flatMap { r -> r.olderThings.map { it to SensorName(name(r), earlier = true) } }.toMap() +
        records.filter { it.thing.isNotBlank() }.associate { it.thing to SensorName(name(it)) }
}
