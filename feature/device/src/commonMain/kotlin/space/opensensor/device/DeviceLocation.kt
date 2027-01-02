package space.opensensor.device

import androidx.compose.runtime.Composable
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.LocationConfig
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.model.H3Cell
import space.opensensor.permissions.RuntimeAccess
import space.opensensor.publicfeed.H3Index

/** No phone coordinates enter UI state. The candidate is already a cell. */
data class DeviceLocationDraft(
    val cell: String = "",
    val resolution: Int = RESOLUTION,
    val country: String = "",
    val needsFix: Boolean = false,
    /**
     * [country] was found offline for [cell], not typed by the owner or read from the board. A new
     * cell looks its country up again, and Clear removes it with the cell.
     */
    val countryFound: Boolean = false,
) {
    /**
     * The draft at [value], which must be [RESOLUTION]. A finer cell is coarsened to it. A coarser cell
     * cannot be made finer, so the draft keeps it and needs a fresh fix before Save.
     */
    fun atResolution(value: Int): DeviceLocationDraft {
        require(value == RESOLUTION) { "the location resolution is fixed at $RESOLUTION" }
        val index = cell.takeIf { it.isNotEmpty() }?.let(H3Index::fromHex)
        return when {
            index == null -> copy(resolution = value)
            value <= H3Index.resolution(index) -> copy(cell = H3Index.toHex(H3Index.parent(index, value)), resolution = value, needsFix = false)
            else -> copy(resolution = value, needsFix = true)
        }
    }

    /** A fix taken at another resolution is dropped, so it never restores a finer location. */
    fun withFix(value: String, requestedResolution: Int): DeviceLocationDraft =
        if (requestedResolution != resolution) this else copy(cell = value, needsFix = false)

    companion object {
        /** The H3 resolution of every Thing, fixed or moving. The app sends no other. */
        const val RESOLUTION = H3Cell.RESOLUTION

        /** The board's page 1 brought to [RESOLUTION]. A value that is no H3 cell reads as unset. */
        fun from(config: LocationConfig) = DeviceLocationDraft(
            cell = config.cell?.takeIf { H3Cell.isCellHex(it) }.orEmpty(),
            country = config.country.orEmpty(),
        ).atResolution(RESOLUTION)
    }
}

enum class DeviceLocationResult {
    SAVED,
    FAILED,
    NOT_CONFIRMED,

    /** The app could not read where the sensor uploads, so it did not send the change to Moving. */
    UPLOAD_UNREAD,
}

data class DeviceLocationState(
    val supported: Boolean? = null,
    val working: Boolean = false,
    val draft: DeviceLocationDraft = DeviceLocationDraft(),
    val result: DeviceLocationResult? = null,
    /** The board confirmed a valid `location.cell`, read back or acknowledged after Save. */
    val saved: Boolean = false,
    /** `thing.mobility` as page 1 reports it. Null hides the choice, because older firmware rejects the key. */
    val mobility: ThingMobility? = null,
    /** Page 1 reports `location.gnss_cell`, so the board has a GNSS receiver. */
    val gnssReceiver: Boolean = false,
    /** The receiver's fresh resolution 8 cell, offered in the picker. Null without a fresh fix. */
    val gnssCell: String? = null,
    /** The cell the board stores now, at [DeviceLocationDraft.RESOLUTION], or empty. */
    val storedCell: String = "",
    /** The last page 1 read or saved, with its `thing` setup record. Null before one was read. */
    val page: DeviceConfig? = null,
) {
    /** Setup may finish. The board stores a cell, or the Thing moves and takes no configured cell. */
    val located: Boolean get() = saved || mobility == ThingMobility.MOVING

    /** Page 1 says that the Thing is set to Fixed and has a cell, which a place from the desk needs ([HostedPlace]). */
    val fixedInPlace: Boolean get() = mobility == ThingMobility.FIXED && storedCell.isNotEmpty()

    /**
     * What the choice of Fixed and Moving shows, null where nobody is asked. At Simple, so without [detailed], a board with
     * no receiver is asked only while it is set to Moving, to take that back. A person who carries such a board still needs
     * Moving, as its readings would else carry the area of the home. Setup has [carriedOffered] for that. Firmware that
     * does not report `thing.mobility` rejects the key.
     */
    fun mobilityOffered(detailed: Boolean): ThingMobility? = mobility?.takeIf { detailed || gnssReceiver || it == ThingMobility.MOVING }

    /** Setup offers Moving as one line where [mobilityOffered] does not ask, which is also the way on without an area. */
    fun carriedOffered(detailed: Boolean): Boolean = mobility != null && mobilityOffered(detailed) == null

    /** A moving Thing without a receiver writes rows with no location (#263). */
    val movingWithoutGnss: Boolean get() = mobility == ThingMobility.MOVING && !gnssReceiver

    /** The draft replaces a stored cell, so new rows take the new cell and the current file splits. */
    val cellChanges: Boolean get() = storedCell.isNotEmpty() && draft.cell != storedCell

    /**
     * The draft cell or country is not what the board stores, so only Save sends it. Setup's Next waits
     * for it. A moving Thing takes no configured cell and shows no draft.
     */
    val unsaved: Boolean get() {
        if (supported != true || mobility == ThingMobility.MOVING) return false
        val stored = DeviceLocationDraft.from(page?.location ?: LocationConfig())
        return draft.cell != stored.cell || draft.country != stored.country
    }

    /** This state with everything a read or saved [page] says, keeping the [draft] and [result]. */
    fun withPage(page: DeviceConfig): DeviceLocationState {
        val loc = page.location ?: LocationConfig()
        return copy(
            supported = true,
            saved = loc.hasCell(),
            mobility = page.thing?.thingMobility,
            gnssReceiver = loc.gnssCellText != null,
            gnssCell = loc.gnssCell,
            storedCell = DeviceLocationDraft.from(loc).cell,
            page = page,
        )
    }

    /** This state with what a quiet read of [page] says of the GPS receiver alone. A form with no page yet stays as it is. */
    fun withReceiver(page: DeviceConfig): DeviceLocationState {
        val loc = page.location
        return if (supported != true || loc == null) this else copy(gnssReceiver = loc.gnssCellText != null, gnssCell = loc.gnssCell)
    }

    companion object {
        /** The state a fresh page 1 read gives, with the draft at the stored cell. */
        fun of(page: DeviceConfig): DeviceLocationState =
            DeviceLocationState(draft = DeviceLocationDraft.from(page.location ?: LocationConfig())).withPage(page)
    }
}

/**
 * A valid H3 cell whose resolution is the one the board reports for it and no finer than the maximum.
 * Country is optional and does not count.
 */
fun LocationConfig.hasCell(): Boolean {
    val hex = cell?.takeIf { Regex("[0-9a-f]{15}").matches(it) } ?: return false
    val index = H3Index.fromHex(hex)
    if (!H3Index.isCell(index)) return false
    val res = H3Index.resolution(index)
    return (cellResolution == null || cellResolution == res) && res <= (resolution ?: 15)
}

/**
 * The picker's one shot phone fix, run by [DeviceConfigController.locate]. [cell] is already coarse. It
 * moves the map, and the controller drafts it when no cell is drafted. [serial] counts the fixes that
 * found a cell, so each one moves the map once. Nothing here is sent, stored or logged.
 */
data class PhoneFixState(
    val locating: Boolean = false,
    /** The last fix failed, timed out or was declined. */
    val failed: Boolean = false,
    val cell: String? = null,
    val serial: Int = 0,
)

/** Tap-only, cancellable foreground location. The implementation returns only a coarsened cell. */
class DeviceLocationRequest(val access: RuntimeAccess, val cell: suspend (resolution: Int) -> String?)

@Composable
internal expect fun rememberDeviceLocationRequest(): DeviceLocationRequest
