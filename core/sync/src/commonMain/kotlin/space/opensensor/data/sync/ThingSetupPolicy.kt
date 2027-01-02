package space.opensensor.data.sync

import space.opensensor.data.protocol.Advertisement
import space.opensensor.data.protocol.DeviceConfig

/**
 * The one rule both phones use to decide that a Thing still needs setup (#272).
 *
 * Only the board says it. Steps of its template without a bit in `thing.setup_ack` never ask, as a sensor
 * set up with another phone, an older app or an older template has none and still records.
 *
 * - Advert flags bit 6 `setup` set means setup is needed.
 * - Otherwise CONFIG page 1 decides. `thing.setup` 1 means setup is needed, and so does a fixed Thing
 *   without a cell, which is what the board itself goes by. Older firmware reports only the latter.
 * - Without bit 6 and without page 1 (not read yet) nothing is claimed.
 *
 * A caller passes advert flags only from an advert newer than its last page 1 read. Right after a
 * save, a cached advert can still carry bit 6 while a fresh page 1 already says setup is done.
 */
object ThingSetupPolicy {
    /**
     * Whether the Thing needs setup, from its advert [advertFlags] byte and its page 1 [config]. Either
     * may be null when the phone has not seen it.
     */
    fun needsSetup(advertFlags: Int?, config: DeviceConfig?): Boolean {
        if (advertFlags != null && advertFlags and Advertisement.FLAG_SETUP != 0) return true
        if (config == null) return false
        return config.thing?.needsSetup == true || SetupPlan.missesCell(config)
    }
}
