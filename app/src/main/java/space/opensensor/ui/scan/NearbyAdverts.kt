package space.opensensor.ui.scan

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collect
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.merge
import kotlinx.coroutines.flow.onCompletion
import kotlinx.coroutines.flow.onEach
import kotlinx.coroutines.flow.takeWhile
import space.opensensor.data.ble.BleScanner
import space.opensensor.data.ble.ScannedDevice

/**
 * Advertisements handled at display rate. A scan delivers every advert, so they land in a map owned
 * by [collect], [seen] publishes it at most once per [publishMs], and [touch] (a Room UPDATE that
 * makes the known device list re-emit) runs once per address per [touchMs]. A name that differs from
 * the last one written is written at once, and then at most once per [renameMs], so two names in turn stay rare. One
 * that has to wait is written when the time is up or the scan ends, also without another advert, but only by the scan that heard it.
 */
internal class NearbyAdverts(
    private val touch: suspend (ScannedDevice) -> Unit,
    private val nowMs: () -> Long = System::currentTimeMillis,
    private val publishMs: Long = 250,
    private val touchMs: Long = 60_000,
    private val staleMs: Long = 15_000,
    private val renameMs: Long = 10_000,
) {
    private val published = MutableStateFlow<Map<String, ScannedDevice>>(emptyMap())
    val seen: StateFlow<Map<String, ScannedDevice>> = published.asStateFlow()

    /** Kept across sessions, so Scan again within a minute does not write Room again. */
    private val lastTouchMs = HashMap<String, Long>()
    private val writtenName = HashMap<String, String>()
    private val lastRenameMs = HashMap<String, Long>()

    private sealed interface Input {
        data class Advert(val event: BleScanner.Event) : Input
        data object Tick : Input
        data object End : Input
    }

    /** Collects one scan session until it ends or fails. Returns the failure, if any. */
    suspend fun collect(events: Flow<BleScanner.Event>): BleScanner.Event.Failed? {
        val latest = HashMap(published.value)
        // Only the names of this scan, so one from an earlier scan never passes to a new advert.
        val names = HashMap<String, String>()
        var dirty = latest.dropStale()
        var failure: BleScanner.Event.Failed? = null
        val ticks = flow {
            while (true) {
                delay(publishMs)
                emit(Input.Tick)
            }
        }
        merge(events.map<BleScanner.Event, Input> { Input.Advert(it) }.onCompletion { if (it == null) emit(Input.End) }, ticks)
            .takeWhile { input ->
                if (input is Input.Advert && input.event is BleScanner.Event.Failed) failure = input.event
                input != Input.End && failure == null
            }
            .onEach { input ->
                when (input) {
                    is Input.Advert -> {
                        val heard = (input.event as BleScanner.Event.Seen).device
                        heard.name?.let { names[heard.address] = it }
                        // Not every advert carries the name, so one heard a moment ago stays.
                        val device = heard.copy(name = names[heard.address])
                        latest[device.address] = device
                        dirty = true
                        val last = lastTouchMs[device.address]
                        if (last == null || nowMs() - last >= touchMs || renameDue(device)) write(device)
                    }
                    Input.Tick -> {
                        latest.values.filter { it.address in names && renameDue(it) }.forEach { write(it) }
                        if (latest.dropStale()) dirty = true
                        if (dirty) {
                            published.value = latest.toMap()
                            dirty = false
                        }
                    }
                    Input.End -> Unit
                }
            }
            .collect()
        latest.values.filter { it.address in names && isNewName(it) }.forEach { write(it) }
        if (dirty) published.value = latest.toMap()
        return failure
    }

    private fun isNewName(device: ScannedDevice) = device.name != null && device.name != writtenName[device.address]

    private fun renameDue(device: ScannedDevice) =
        isNewName(device) && lastRenameMs[device.address].let { it == null || nowMs() - it >= renameMs }

    /** Only an explicit connection enrolls a device. A passive scan must not recreate a row that the user chose to forget. */
    private suspend fun write(device: ScannedDevice) {
        val now = nowMs()
        // The first write of a sensor does not count, so a rename right after it is saved at once.
        if (isNewName(device) && device.address in lastTouchMs) lastRenameMs[device.address] = now
        lastTouchMs[device.address] = now
        device.name?.let { writtenName[device.address] = it }
        touch(device)
    }

    /** Drops what was last heard more than [staleMs] ago. True when something went. */
    private fun HashMap<String, ScannedDevice>.dropStale(): Boolean {
        val cutoff = nowMs() - staleMs
        return values.removeAll { it.lastSeenEpochMs < cutoff }
    }
}
