package space.opensensor.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.UploadTestResult

/** How a sensor gets a new ID, the only way from one store to the other once it was used. */
internal const val FACTORY_RESET_GUIDE = "https://github.com/walkthru-earth/opensensor-space-firmware/blob/main/docs/shared/security-hardening.md#factory-reset"

/**
 * What this phone knows of the two stores ([HostedPlace]) for one sensor. A sensor ID is never in both, as
 * docs/environments.md of walkthru-earth/opensensor-registry says, so a sensor that sent a file to one does not switch.
 * Before its first file a person can still choose the other one. Another phone does not know what this one saw, and the
 * board says only what it holds now.
 */
data class StoreChoice(
    /** The sensor that all of this is about. */
    val thing: String? = null,
    /** The phone has looked up what it kept of this sensor. Before that the app asks no store for a place. */
    val loaded: Boolean = false,
    /** What the person chose, until the screen of this sensor goes. */
    val picked: HostedPlace? = null,
    /** The one store where a try to get a place is not done yet. */
    val tried: HostedPlace? = null,
    /** The store that took a file of this sensor, so it belongs there. */
    val used: HostedPlace? = null,
) {
    /** The store that the form and the button use. The public network, unless something says otherwise. */
    fun chosen(stored: UploadTarget?): HostedPlace = used ?: picked ?: HostedPlace.of(stored?.takeIf { it.hasTarget }) ?: tried ?: HostedPlace.PRODUCTION
}

/**
 * Keeps the [StoreChoice] of the connected sensor, also while its link is gone. What a store knows of a sensor is
 * written to [receipts], the encrypted store of the phone. One that fails locks nothing by itself.
 */
internal class StoreKeeper(
    scope: CoroutineScope,
    private val receipts: PlaceReceipts?,
    snapshot: Flow<DeviceConfigSnapshot>,
    upload: Flow<DeviceUploadState>,
) {
    private val _state = MutableStateFlow(StoreChoice())
    val state: StateFlow<StoreChoice> = _state.asStateFlow()

    /** Page 11 as it was [before] the target with [gen] came, and at the [last] read. */
    private class Watched(val gen: Long?, val before: PlaceTry.Sent, var last: PlaceTry.Sent)

    private var watched: Watched? = null

    init {
        scope.launch {
            snapshot.map { it.info?.thing }.filterNotNull().distinctUntilChanged().collectLatest { thing ->
                watched = null
                _state.value = StoreChoice(thing)
                val used = receipts?.used(thing)
                val tried = receipts?.tried(thing)
                _state.update { it.copy(loaded = true, tried = tried, used = used) }
            }
        }
        scope.launch {
            combine(_state.map { s -> s.thing.takeIf { s.loaded } }.distinctUntilChanged(), upload) { thing, seen -> seen.takeIf { thing != null && it.thing == thing } }
                .collect { if (it != null) watch(it) }
        }
    }

    /** This sensor as the state of a card that shows [thing], which is null while there is no link. */
    fun of(thing: String?): StoreChoice = _state.value.takeIf { thing == null || it.thing == thing } ?: StoreChoice()

    fun pick(place: HostedPlace) = _state.update { it.copy(picked = place) }

    /** The store took a file of [thing]. The first one stays, as the sensor never belongs to two. */
    private suspend fun use(thing: String, place: HostedPlace) {
        val s = _state.value
        if (s.thing != thing || s.used != null) return
        _state.value = s.copy(used = place)
        receipts?.use(thing, place)
    }

    /**
     * Page 11 counts since the start of the board and a commit does not reset it. So a success from before the target
     * changed says nothing about the new one. One that was there at the first look counts, as nobody knows better.
     */
    suspend fun watch(upload: DeviceUploadState) {
        val stored = upload.stored ?: return
        val status = upload.status ?: return
        val now = PlaceTry.Sent(status.lastOk, status.test?.takeIf { it.result == UploadTestResult.OK }?.at)
        val seen = watched?.takeIf { it.gen == stored.gen } ?: Watched(stored.gen, watched?.last ?: NOTHING, now).also { watched = it }
        seen.last = now
        val place = HostedPlace.of(stored) ?: return
        if (now.isAfter(seen.before)) upload.thing?.let { use(it, place) }
    }

    private companion object {
        val NOTHING = PlaceTry.Sent(null, null)
    }
}

/** Whether a file or a test went up since [then]. */
internal fun PlaceTry.Sent.isAfter(then: PlaceTry.Sent): Boolean = later(lastOk, then.lastOk) || later(testAt, then.testAt)

private fun later(now: Long?, then: Long?): Boolean = now != null && (then == null || now > then)
