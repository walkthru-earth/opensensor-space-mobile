package space.opensensor.data.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.update
import space.opensensor.data.protocol.DeviceConfig

/**
 * One sensor in the foreground Bluetooth scan. [advertFlags] is the advert flags byte, null when the
 * advert carried no service data. [seenMs] is when the phone last heard it, null when the platform
 * does not say.
 */
data class SetupSighting(val id: String, val advertFlags: Int?, val seenMs: Long?)

/**
 * A sensor that needs setup now (#272). [opened] is true once the wizard opened for it in this
 * foreground session, by itself or from a tap, so it shows a resume entry instead of opening again.
 * [dismissed] is true when the wizard must never open for it by itself, see [DismissedSetups]. It keeps
 * its tag and a tap still opens the wizard.
 */
data class SetupNeed(val id: String, val opened: Boolean, val dismissed: Boolean = false)

/**
 * Which sensors ask for setup, the same on both phones (#272). [ThingSetupPolicy] decides for each
 * sensor from its advert flags and the last CONFIG page 1 the phone read from it.
 *
 * - Platforms only feed it. The scan gives [SetupSighting]s, a connected sensor's page 1 read gives
 *   [pageRead], and the app leaving the foreground calls [endSession]. Nothing here reads or writes
 *   a sensor, so no page 1 read happens because of it.
 * - An advert counts only when it was heard after the last page 1 read of that sensor, so a cached
 *   advert with bit 6 cannot undo the page that says setup is done. A newer one is the board's latest
 *   word both ways, so a setup that another phone finished since clears the need too.
 * - [opened] marks a sensor whose wizard ran this foreground session, by itself or from a tap, so it
 *   shows a resume entry instead of opening again. Ids match case insensitively.
 * - The wizard opens by itself at most once per foreground session across all sensors.
 *   [claimAutoOpen] spends that one open, so a room of boards that all ask cannot chain wizards. A wizard
 *   the owner opened spends it too ([shown]), so going back from Add sensor never opens Add sensor again.
 * - A sighting heard before the last [endSession], or with no heard time after one, claims nothing,
 *   so a scan result kept from the last session cannot open the wizard for a sensor that has left.
 * - A wizard that opened by itself and was closed ([offerClosed]) never opens by itself again for that
 *   sensor, until the sensor is [added]. Until the phone read that list every sensor counts as
 *   dismissed, so nothing opens too early after a start.
 *
 * Everything else it holds lasts one foreground session and stays in memory. Without [dismissed] no
 * sensor is ever dismissed.
 */
class ThingSetupWatch(private val dismissed: DismissedSetups? = null) {
    private data class Session(
        val pages: Map<String, Page> = emptyMap(),
        val opened: Set<String> = emptySet(),
        val sinceMs: Long? = null,
        val autoOpened: Boolean = false,
    )

    private val session = MutableStateFlow(Session())

    /** A connected sensor [id] returned page 1 [config] at [readMs], from Device settings or the wizard. */
    fun pageRead(id: String, config: DeviceConfig, readMs: Long) {
        session.update { it.copy(pages = it.pages + (id.lowercase() to Page(id, config, readMs))) }
    }

    /**
     * The wizard shows, or showed until now. No wizard opens by itself after it in this session. Said again
     * at its close, as the app may have left the foreground while it showed.
     */
    fun shown() {
        session.update { it.copy(autoOpened = true) }
    }

    /** The wizard opened for [id]. It will not open by itself for that sensor again this session. */
    fun opened(id: String) {
        session.update { it.copy(opened = it.opened + id.lowercase()) }
    }

    /**
     * Claims this session's one automatic open for [id] and marks it [opened]. False when the wizard
     * already opened by itself this session, for this sensor or another.
     */
    fun claimAutoOpen(id: String): Boolean {
        var won = false
        session.update { s ->
            won = !s.autoOpened
            if (won) s.copy(autoOpened = true, opened = s.opened + id.lowercase()) else s
        }
        return won
    }

    /** The wizard that opened by itself for [id] was closed without adding that sensor. */
    fun offerClosed(id: String) {
        dismissed?.set(id, true)
    }

    /** The wizard paired [id]. If the owner forgets it later, it asks for setup like a new sensor. */
    fun added(id: String) {
        dismissed?.set(id, false)
    }

    /**
     * The app left the foreground at [atMs]. The next session starts with nothing read and nothing
     * opened, only the dismissed sensors stay, so a sensor whose advert has no setup flag asks again only after a fresh page 1 read. It counts
     * only sightings heard after [atMs].
     */
    fun endSession(atMs: Long) {
        session.value = Session(sinceMs = atMs)
    }

    /** The sensors among [sightings], and those with a page 1 read, that need setup now. */
    fun needs(sightings: Flow<List<SetupSighting>>): Flow<List<SetupNeed>> =
        combine(sightings, session, dismissed?.ids ?: flowOf(emptySet())) { seen, s, gone ->
            decide(seen, s.pages.values.toList(), s.opened, s.sinceMs, gone)
        }

    /** Page 1 of [id] as read at [readMs], the input of [decide]. */
    data class Page(val id: String, val config: DeviceConfig, val readMs: Long)

    companion object {
        /**
         * The pure rule behind [needs]. Sighted sensors come first in their order, then sensors known
         * only from a page read. [opened] holds lowercase ids. With a [sinceMs], a sighting heard at
         * or before it, or with no heard time, is skipped. [dismissed] holds lowercase ids too, null
         * while they are not read yet, when every sensor counts as dismissed.
         */
        fun decide(
            sightings: List<SetupSighting>,
            pages: List<Page>,
            opened: Set<String>,
            sinceMs: Long? = null,
            dismissed: Set<String>? = emptySet(),
        ): List<SetupNeed> {
            fun need(id: String, key: String) = SetupNeed(id, key in opened, dismissed == null || key in dismissed)
            val byId = pages.associateBy { it.id.lowercase() }
            val out = LinkedHashMap<String, SetupNeed>()
            for (s in sightings) {
                if (sinceMs != null && (s.seenMs == null || s.seenMs <= sinceMs)) continue
                val key = s.id.lowercase()
                if (key in out) continue
                val page = byId[key]
                // The policy takes advert flags only from an advert newer than the last page 1 read.
                val fresh = page == null || (s.seenMs != null && s.seenMs > page.readMs)
                val flags = s.advertFlags.takeIf { fresh }
                // Firmware that reports `thing.setup` also keeps bit 6, older firmware leaves that bit 0 always.
                val config = page?.config?.takeIf { flags == null || it.thing?.needsSetup == null }
                if (ThingSetupPolicy.needsSetup(flags, config)) out[key] = need(s.id, key)
            }
            for ((key, page) in byId) {
                if (key in out || sightings.any { it.id.equals(key, ignoreCase = true) }) continue
                if (ThingSetupPolicy.needsSetup(null, page.config)) out[key] = need(page.id, key)
            }
            return out.values.toList()
        }
    }
}
