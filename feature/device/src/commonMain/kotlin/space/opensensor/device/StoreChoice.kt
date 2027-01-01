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
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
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
    /** Reads `gen` of page 8 of this sensor now. Null when it cannot be read or another sensor is connected. */
    private val freshGen: suspend (thing: String) -> Long?,
) {
    private val _state = MutableStateFlow(StoreChoice())
    val state: StateFlow<StoreChoice> = _state.asStateFlow()

    /**
     * What this screen saw of page 11 at the target with [gen]. A file or test later than [base] went there, but for a file
     * that was on its way when the target came. The board ends that one first and shows its time only then. So a file
     * counts once the upload task of before was seen to end ([settled]), or once one later file is through ([passed]).
     */
    private class Watched(val gen: Long?, var base: PlaceTry.Sent, var settled: Boolean, val arrived: Boolean) {
        var passed = false

        /** Upload is on and page 11 still says `off`, so a first file may be on its way with nothing to show it. */
        var starting = false

        /** The target before was [starting], so `off` says nothing yet. */
        var doubtful = false

        /** Another phone set up another target, so nothing more counts for this one. */
        var gone = false
    }

    private var watched: Watched? = null

    /** One look at a time, as the flow and a save both bring one. */
    private val looks = Mutex()

    /** The vault did not take the store that took a file, so the next look writes it again. */
    private var unkept = false

    /** What an earlier screen or start of the app kept ([PlaceReceipts.mark]). */
    private var marked: PlaceMark? = null

    init {
        scope.launch {
            snapshot.map { it.info?.thing }.filterNotNull().distinctUntilChanged().collectLatest { thing ->
                watched = null
                marked = null
                unkept = false
                _state.value = StoreChoice(thing)
                marked = receipts?.marked(thing)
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
        if (s.thing != thing) return
        _state.value = s.copy(used = place)
        unkept = receipts?.use(thing, place) == false
    }

    /**
     * Looks at what was just read. Only what surely went to a store ties the sensor to it, since the way out is a factory
     * reset. So in doubt nothing counts, and a file can go unseen.
     *
     * `last_ok` counts since the start of the board and no commit resets it. What was there at the first look, or before
     * the target changed, says nothing about the store. A commit for a store turns upload off, so `off` after it shows that
     * nothing of the target before is on its way any more. A test has a time of its own, and no commit comes before it ends.
     *
     * `taken` comes back after a restart of the board, unlike `last_ok`. Above 0 the store has files of this sensor. It is
     * the number of the target before until the task of the new one took its first step, and page 11 says `off` until then.
     *
     * Page 11 does not say which target it is about, and another phone can set up the other store while a card is open here.
     * So before a sensor is tied to a store, page 8 is read once more, after page 11. `gen` only ever rises, so the one of [upload]
     * proves that it held all the time. [commits] is how many commits of this phone itself are confirmed since it read the target of [upload].
     */
    suspend fun watch(upload: DeviceUploadState, commits: Int = 0) = looks.withLock {
        if (!_state.value.loaded) return@withLock
        val thing = upload.thing ?: return@withLock
        val stored = upload.stored ?: return@withLock
        val status = upload.status ?: return@withLock
        val place = HostedPlace.of(stored)
        val now = sentOf(status)
        val off = status.state == UploadState.OFF
        val at = watched?.takeIf { it.gen == stored.gen } ?: arrive(thing, stored.gen, place, now)
        if (!off) {
            at.starting = false
            at.doubtful = false
        } else if (stored.on == true) {
            at.starting = true
        }
        val used = _state.value.used
        if (used != null) {
            if (unkept) use(thing, used)
            return@withLock
        }
        if (place == null || at.gone) return@withLock
        val file = (at.settled || at.passed) && later(now.lastOk, at.base.lastOk)
        val had = at.settled && stored.on == true && !off && (status.taken ?: 0) > 0
        if (file || had || later(now.testAt, at.base.testAt)) {
            // One that cannot be read proves nothing. The next look asks again, as at the next file, another read of the card or a save.
            val then = at.gen ?: return@withLock
            val gen = freshGen(thing) ?: return@withLock
            if (gen in then..then + commits) use(thing, place) else at.gone = true
            return@withLock
        }
        if (!at.settled && off && !at.doubtful) {
            at.settled = true
            at.base = now
            // Only for a target that came while the phone looked. Else nobody knows what the times belong to.
            if (at.arrived && at.gen != null) receipts?.mark(thing, PlaceMark(place, at.gen, now))
        } else if (later(now.lastOk, at.base.lastOk)) {
            at.passed = true
            at.base = now
        }
    }

    /** The first look at a target. What the phone kept holds only at the first look of a screen, and for the very same target. */
    private suspend fun arrive(thing: String, gen: Long?, place: HostedPlace?, now: PlaceTry.Sent): Watched {
        val before = watched
        val kept = marked?.takeIf { before == null && it.place == place && it.gen == gen }
        val at = Watched(gen, kept?.seen ?: now, settled = kept != null, arrived = before != null)
        at.doubtful = before?.starting == true
        watched = at
        marked = null
        if (kept == null) receipts?.unmark(thing)
        return at
    }

    private fun sentOf(status: UploadStatus) = PlaceTry.Sent(status.lastOk, status.test?.takeIf { it.result == UploadTestResult.OK }?.at)
}

/** Whether a file or a test went up since [then]. */
internal fun PlaceTry.Sent.isAfter(then: PlaceTry.Sent): Boolean = later(lastOk, then.lastOk) || later(testAt, then.testAt)

private fun later(now: Long?, then: Long?): Boolean = now != null && (then == null || now > then)
