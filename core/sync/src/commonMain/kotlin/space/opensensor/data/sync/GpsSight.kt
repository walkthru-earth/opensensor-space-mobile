package space.opensensor.data.sync

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.async
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.update
import kotlinx.coroutines.launch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.ThingMobility

/**
 * What the GPS line of a Thing says. A receiver that gives no answer at all reads as [SEARCHING] and
 * then [NONE], because page 1 does not tell it from one that has no position.
 */
enum class GpsState {
    /** The last read had a position no older than 15 s. */
    FOUND,

    /** No position now, for less than [GpsSight.LONG_WAIT_MS]. */
    SEARCHING,

    /** No position for [GpsSight.LONG_WAIT_MS] or more. */
    NONE,
}

/**
 * What the phone knows about the GPS receiver of a Thing, from the page 1 reads of this app run. It
 * never holds a cell or coordinates. [foundEpochMs] is the last read that had a position. [moving]
 * says that the rows of this Thing need the receiver.
 */
data class GpsSight(
    val state: GpsState,
    val foundEpochMs: Long?,
    val moving: Boolean,
    /** When the wait for a position began. Null while there is one. */
    private val waitingSinceEpochMs: Long?,
) {
    /**
     * Whether the position is still known to be there at [nowEpochMs]. A long sync stops the reads, and the receiver can
     * lose its position meanwhile.
     */
    fun hasPosition(nowEpochMs: Long): Boolean = state == GpsState.FOUND && foundEpochMs != null && nowEpochMs - foundEpochMs <= FRESH_MS

    companion object {
        /** A cold receiver under open sky has its first position well before this. */
        const val LONG_WAIT_MS = 15 * 60_000L

        /** How old the last read of a position may be to still say that there is one, three reads of [GpsFollower]. */
        const val FRESH_MS = 3 * 60_000L

        /**
         * The sight after a location [page] read at [nowEpochMs], from the one [before] it. Null when the
         * board has no receiver, which is when it sends no `location.gnss_cell`. The wait for a position
         * begins at the last one this phone saw, else at the start of the board ([bootEpochMs]), else at
         * the first read. A restart begins it again.
         */
        fun next(before: GpsSight?, page: DeviceConfig, nowEpochMs: Long, bootEpochMs: Long?): GpsSight? {
            val location = page.location ?: return null
            if (location.gnssCellText == null) return null
            val moving = page.thing?.thingMobility == ThingMobility.MOVING
            if (location.gnssCell != null) return GpsSight(GpsState.FOUND, nowEpochMs, moving, waitingSinceEpochMs = null)
            val began = before?.waitingSinceEpochMs ?: before?.foundEpochMs
            val since = when {
                began == null -> bootEpochMs ?: nowEpochMs
                bootEpochMs == null -> began
                else -> maxOf(began, bootEpochMs)
            }
            val state = if (nowEpochMs - since >= LONG_WAIT_MS) GpsState.NONE else GpsState.SEARCHING
            return GpsSight(state, before?.foundEpochMs, moving, since)
        }
    }
}

/** The [GpsSight] of each Thing by its UUID, in memory only. Both phones record every page 1 read here. */
class GpsSights {
    private val _all = MutableStateFlow<Map<String, GpsSight>>(emptyMap())
    val all: StateFlow<Map<String, GpsSight>> = _all.asStateFlow()

    /**
     * Takes a location [page] of [thing] that was read at [nowEpochMs]. [upSeconds] is the uptime in the
     * STATUS that arrived at [statusAtEpochMs], so the time of the start is known without the board's clock.
     */
    fun record(thing: String, page: DeviceConfig, nowEpochMs: Long, upSeconds: Long? = null, statusAtEpochMs: Long? = null) {
        if (thing.isBlank()) return
        val boot = if (upSeconds == null || statusAtEpochMs == null) null else statusAtEpochMs - upSeconds * 1_000
        _all.update { held ->
            val next = GpsSight.next(held[thing], page, nowEpochMs, boot)
            if (next == null) held - thing else held + (thing to next)
        }
    }

    companion object {
        /** The app's one set, shared by Android and iOS. */
        val shared = GpsSights()
    }
}

/**
 * Reads page 1 again while a GPS line is on the screen, as the board pushes none of it. [ready] is
 * whether the link is open. [awaitFree] returns once nothing else uses it. [read] gives the page, null
 * when it could not read now, and records it. A board without a receiver is read once for each link.
 */
class GpsFollower(
    private val scope: CoroutineScope,
    ready: Flow<Boolean>,
    private val awaitFree: suspend () -> Unit,
    private val read: suspend () -> DeviceConfig?,
) {
    private val shown = MutableStateFlow(false)

    init {
        scope.launch {
            combine(shown, ready) { shown, ready -> shown && ready }.distinctUntilChanged().collectLatest { if (it) follow() }
        }
    }

    /** The line came on the screen or left it. */
    fun show(shown: Boolean) {
        this.shown.value = shown
    }

    private suspend fun follow() {
        var retry = RETRY_FIRST_MS
        while (true) {
            awaitFree()
            // On the controller's scope, so a line that leaves the screen cuts off no reply of the board.
            val page = scope.async { readQuietly() }.await()
            if (page == null) {
                delay(retry)
                retry = (retry * 2).coerceAtMost(FOUND_MS)
                continue
            }
            val location = page.location
            if (location?.gnssCellText == null) return
            retry = RETRY_FIRST_MS
            delay(if (location.gnssCell != null) FOUND_MS else SEARCHING_MS)
        }
    }

    private suspend fun readQuietly(): DeviceConfig? = try {
        read()
    } catch (_: Exception) {
        // A read that timed out by itself ends here too. Only a cancel of this job goes on.
        currentCoroutineContext().ensureActive()
        null
    }

    companion object {
        const val FOUND_MS = 60_000L
        const val SEARCHING_MS = 30_000L
        const val RETRY_FIRST_MS = 5_000L
    }
}
