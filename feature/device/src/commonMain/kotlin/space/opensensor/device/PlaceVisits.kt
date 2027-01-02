package space.opensensor.device

import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.collectLatest
import kotlinx.coroutines.flow.distinctUntilChanged

/**
 * When the page of the desk was opened with one receipt, in Unix seconds. It follows "When the app offers the page again" in docs/desk.md of
 * walkthru-earth/opensensor-registry. Each new key ends the one before, so the page comes back only after a day.
 */
data class PlaceVisits(
    /** The start of the last visit. */
    val at: Long? = null,
    /** The visits since the last first file. It decides about one sentence only ([often]). */
    val count: Int = 0,
    /** The key of the last visit is on the board, so the yes of that visit is used. */
    val got: Boolean = false,
) {
    /** From the third visit on that brought no first file the card names somebody who can help. */
    val often: Boolean get() = count >= OFTEN

    /** What the page may do now. [ended] says that the key on the board has ended. */
    fun now(nowS: Long, ended: Boolean = false): PageTime = when {
        // A visit later than now means that the clock was set back.
        at == null || at > nowS || nowS - at >= DAY_S -> PageTime.DUE
        nowS - at < HOUR_S && !(ended && got) -> PageTime.OPEN
        else -> PageTime.WAITS
    }

    /** The person opens the page. In the hour of a visit it is the same one. */
    fun opened(nowS: Long): PlaceVisits = if (now(nowS) == PageTime.OPEN) copy(got = false) else PlaceVisits(nowS, count + 1)

    companion object {
        const val HOUR_S = 3_600L
        const val DAY_S = 86_400L
        private const val OFTEN = 3
    }
}

/**
 * Runs [look] when the hour of the last visit ends and when its day does, for a card that stays open. The start of that visit comes from this
 * flow, so one that begins meanwhile counts too. It reads the clock each minute, as a pause stands still while the phone sleeps.
 */
internal suspend fun Flow<Long?>.atEachTurn(nowS: () -> Long, look: suspend () -> Unit) = distinctUntilChanged().collectLatest { visitAt ->
    if (visitAt == null) return@collectLatest
    for (turn in listOf(visitAt + PlaceVisits.HOUR_S, visitAt + PlaceVisits.DAY_S)) {
        if (nowS() >= turn) continue
        while (nowS() < turn) delay((turn - nowS()).coerceAtMost(LOOK_S) * 1_000)
        look()
    }
}

private const val LOOK_S = 60L

/** What the desk of [place] said about itself at [atS]. A card keeps it while it is open, as a lost link says nothing about the desk. */
internal class DeskSaid(private val place: HostedPlace, val state: DeskState, private val atS: Long) {
    /** Not any more when the visit after the one at [visitAt] came due since, also while no link was there. */
    fun holds(place: HostedPlace, visitAt: Long?, nowS: Long): Boolean = this.place == place && (visitAt == null || visitAt + PlaceVisits.DAY_S !in atS + 1..nowS)
}

enum class PageTime {
    /** A new visit may begin. */
    DUE,

    /** The hour of a visit runs, and the same link may open again. */
    OPEN,

    /** The next visit begins a day after the last one. */
    WAITS,
}
