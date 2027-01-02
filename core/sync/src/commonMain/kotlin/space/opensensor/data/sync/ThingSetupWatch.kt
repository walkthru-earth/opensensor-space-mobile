package space.opensensor.data.sync

import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.update
import space.opensensor.data.protocol.DeviceConfig

/**
 * One sensor in the foreground Bluetooth scan. [advertFlags] is the advert flags byte, null when the
 * advert carried no service data. [seenMs] is when the phone last heard it, null when the platform
 * does not say.
 */
data class SetupSighting(val id: String, val advertFlags: Int?, val seenMs: Long?)

/**
 * Which sensors ask for setup, the same on both phones (#272). [ThingSetupPolicy] decides for each
 * sensor from its advert flags and the last CONFIG page 1 the phone read from it. It only marks their
 * rows on My devices, and nothing opens or connects because of it.
 *
 * - Platforms only feed it. The scan gives [SetupSighting]s, a connected sensor's page 1 read gives
 *   [pageRead], and the app leaving the foreground calls [endSession]. Nothing here reads or writes
 *   a sensor, so no page 1 read happens because of it.
 * - An advert counts only when it was heard after the last page 1 read of that sensor, so a cached
 *   advert with bit 6 cannot undo the page that says setup is done. A newer one is the board's latest
 *   word both ways, so a setup that another phone finished since clears the need too.
 * - A sighting heard before the last [endSession], or with no heard time after one, claims nothing,
 *   so a scan result kept from the last session marks no sensor that has left.
 *
 * All it holds lasts one foreground session and stays in memory. Ids match case insensitively.
 */
class ThingSetupWatch {
    private data class Session(val pages: Map<String, Page> = emptyMap(), val sinceMs: Long? = null)

    private val session = MutableStateFlow(Session())

    /** A connected sensor [id] returned page 1 [config] at [readMs], from Device settings or the wizard. */
    fun pageRead(id: String, config: DeviceConfig, readMs: Long) {
        session.update { it.copy(pages = it.pages + (id.lowercase() to Page(id, config, readMs))) }
    }

    /**
     * The app left the foreground at [atMs]. The next session starts with nothing read, so a sensor whose
     * advert has no setup flag asks again only after a fresh page 1 read. It counts only sightings heard
     * after [atMs].
     */
    fun endSession(atMs: Long) {
        session.value = Session(sinceMs = atMs)
    }

    /** The ids of the sensors among [sightings], and of those with a page 1 read, that need setup now. */
    fun needs(sightings: Flow<List<SetupSighting>>): Flow<List<String>> =
        combine(sightings, session) { seen, s -> decide(seen, s.pages.values.toList(), s.sinceMs) }

    /** Page 1 of [id] as read at [readMs], the input of [decide]. */
    data class Page(val id: String, val config: DeviceConfig, val readMs: Long)

    companion object {
        /**
         * The pure rule behind [needs]. Sighted sensors come first in their order, then sensors known
         * only from a page read. With a [sinceMs], a sighting heard at or before it, or with no heard
         * time, is skipped.
         */
        fun decide(sightings: List<SetupSighting>, pages: List<Page>, sinceMs: Long? = null): List<String> {
            val byId = pages.associateBy { it.id.lowercase() }
            val out = LinkedHashMap<String, String>()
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
                if (ThingSetupPolicy.needsSetup(flags, config)) out[key] = s.id
            }
            for ((key, page) in byId) {
                if (key in out || sightings.any { it.id.equals(key, ignoreCase = true) }) continue
                if (ThingSetupPolicy.needsSetup(null, page.config)) out[key] = page.id
            }
            return out.values.toList()
        }
    }
}
