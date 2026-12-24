package space.opensensor.data.history

import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LiveReading
import space.opensensor.data.protocol.LiveSample
import space.opensensor.model.BoardTemplate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.Capability
import space.opensensor.model.Role
import space.opensensor.model.SensorFamily
import space.opensensor.model.StepId
import space.opensensor.model.Thing
import space.opensensor.model.ThingDatastream

/**
 * What the connected device can do, derived from `INFO` as a set of [Capability] ids. Screens ask
 * these questions instead of comparing schema strings or key names. Every answer comes from the
 * bundled template of `info.dict`, or from the template the board served (#191) after its SHA-256
 * matched, so a new board is a template, not a code change. Pure and shared by Android and iOS.
 *
 * - [thing] is the served or bundled template joined with its derived app profile. It reads LIVE ([reading]). Null without `INFO`, without a dictionary, or for a board
 *   whose template is neither served nor bundled. LIVE values still pass the template's
 *   `opensensor:plausible_range` and `opensensor:valid_when` checks.
 * - [Capability.LIVE] is a resolved [thing].
 * - [Capability.CONFIG] is protocol v2 or later: pairing, Wi-Fi, LAN and bonds can be edited.
 * - [Capability.SENSOR_IDENTITY] is a template that lists the `sensor` settings section, a board that
 *   stores the fitted sensor module's sticker (`sensor` config). The serial goes to the file footer.
 * - Every other capability is a family's ([SensorFamily.capabilitiesOf]), from
 *   [Metrics.families].
 */
data class DeviceCapabilities(
    val thing: Thing?,
    val capabilities: Set<Capability>,
) {
    operator fun contains(capability: Capability): Boolean = capability in capabilities

    val configurable: Boolean get() = Capability.CONFIG in capabilities
    val sensorIdentity: Boolean get() = Capability.SENSOR_IDENTITY in capabilities

    /** [sample] read through [thing], or null without both. */
    fun reading(sample: LiveSample?): LiveReading? = LiveReading.of(sample, thing)

    /** The temperature LIVE shows, null when it shows none. */
    val temperature: ThingDatastream? get() = thing?.live?.temperature?.let { thing.datastream(it.name) }

    /** The humidity LIVE shows, null when it shows none. */
    val humidity: ThingDatastream? get() = thing?.live?.humidity?.let { thing.datastream(it.name) }

    /** True when the LIVE temperature is the air around the board, a physical measurement, not the board's own. */
    val ambientTemperature: Boolean get() = temperature?.datastream?.role == Role.PHYSICAL_MEASUREMENT

    companion object {
        /** The `firmware.settings` section of the fitted sensor module's sticker. */
        private val SENSOR_SECTION = StepId("sensor")

        /** Nothing known yet (no `INFO`): no live interpretation, no configuration. */
        val NONE = DeviceCapabilities(thing = null, capabilities = emptySet())

        /**
         * Resolves `info.dict` and `info.desc` against [served] templates first, then the bundled ones.
         */
        fun from(
            info: DeviceInfo?,
            served: List<BoardTemplate> = ServedTemplates.shared.all.value,
        ): DeviceCapabilities {
            if (info == null) return NONE
            val thing = info.dict?.let { BundledCatalog.thing(info.thing.orEmpty(), it, desc = info.desc, served = served) }
            return DeviceCapabilities(thing, capabilitiesOf(thing, proto = info.proto ?: 1))
        }

        /** The capabilities of [thing] on a board speaking sync protocol [proto], with the [families]' own. */
        fun capabilitiesOf(thing: Thing?, proto: Int, families: List<SensorFamily> = Metrics.families): Set<Capability> = buildSet {
            if (proto >= 2) add(Capability.CONFIG)
            if (thing == null) return@buildSet
            if (thing.template.setup.settings.any { it.id == SENSOR_SECTION }) add(Capability.SENSOR_IDENTITY)
            add(Capability.LIVE)
            families.forEach { family -> addAll(familyCall({ "capabilitiesOf of ${family::class.simpleName}" }, emptySet()) { family.capabilitiesOf(thing) }) }
        }
    }
}
