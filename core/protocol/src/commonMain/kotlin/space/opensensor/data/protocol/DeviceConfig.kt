package space.opensensor.data.protocol

import kotlinx.serialization.SerialName
import kotlinx.serialization.Serializable
import space.opensensor.model.H3Cell
import space.opensensor.model.SiteField
import space.opensensor.model.SiteRules
import space.opensensor.model.ThingSite

/**
 * The `CONFIG` JSON (protocol v2, "Device configuration"). Every field is nullable and every
 * object optional: a newer or older firmware must never break parsing, and an absent key is
 * "unknown", never a default.
 *
 * ```json
 * {"ble":{"pair":"random","pin_set":1,"pin_default":0,"bonds":1,"display":1},
 *  "wifi":{"on":1,"ssid":"home","psk_set":1,"state":"connected","ip":"192.168.1.42","rssi":-58,"mac":"e0..6b40"},
 *  "lan":{"on":1,"port":47390,"host":"os-6b40","clients":0},
 *  "sensor":{"vendor":"Acme","model":"X1","serial":"X1-0042","batch_candidate":0}}
 * ```
 */
@Serializable
data class DeviceConfig(
    val ble: BleConfig? = null,
    val wifi: WifiConfig? = null,
    val lan: LanConfig? = null,
    val sensor: SensorConfig? = null,
    val location: LocationConfig? = null,
    val thing: ThingConfig? = null,
    /** GET_CONFIG page 5 (`title`, `provider`, `url`) or page 6 (`description`). */
    val owner: OwnerConfig? = null,
) {
    companion object {
        fun parse(text: String): DeviceConfig = WireJson.decodeFromString(serializer(), text)
    }
}

/** GET_CONFIG page 1. Coordinates are the H3 cell centre, never the phone fix. */
@Serializable
data class LocationConfig(
    val cell: String? = null,
    val resolution: Int? = null,
    @SerialName("cell_resolution") val cellResolution: Int? = null,
    val lat: Double? = null,
    val lon: Double? = null,
    val country: String? = null,
    /**
     * `location.gnss_cell` as the board sent it. A board with a GNSS receiver sends it from Waveshare
     * `v2.18` (firmware #147), its fix from the last 15 s as a res 8 cell, or empty without a fresh fix.
     * Absent means no receiver. Read [gnssCell] unless that difference matters.
     */
    @SerialName("gnss_cell") val gnssCellText: String? = null,
) {
    /**
     * The board's own GNSS cell, offered as the Thing's `location.cell`, or null when there is no
     * offer. Only a canonical res 8 H3 cell hex counts. Absent, empty or anything else is no offer.
     */
    val gnssCell: String? get() = gnssCellText?.takeIf { H3Cell.isCellHex(it, H3Cell.RESOLUTION) }
}

/** GET_CONFIG page 1 `thing` object, and on page 5 the `deployment_id` alone. */
@Serializable
data class ThingConfig(
    val mobility: String? = null,
    /**
     * `thing.setup`, 1 while the board needs setup and 0 once it does not. It matches advert bit 6.
     * CoreS3 `v6.24` and Waveshare `v2.18` send it (firmware #147). Older firmware leaves it out.
     */
    val setup: Int? = null,
    /** `thing.deployment_id` from page 5. Empty while unset. */
    @SerialName("deployment_id") val deploymentId: String? = null,
    /** `thing.setup_ack`, the done bits in `firmware.setup` order. Read it through [SetupAck.done]. */
    @SerialName("setup_ack") val setupAck: Int? = null,
    /** `thing.setup_v`, the [SetupAck.version] of the step list [setupAck] refers to. */
    @SerialName("setup_v") val setupV: Int? = null,
) {
    val thingMobility: ThingMobility? get() = ThingMobility.fromWire(mobility)

    /** [setup] as the board's answer, or null when the page has no `setup`. */
    val needsSetup: Boolean? get() = setup?.let { it != 0 }
}

/**
 * The `owner` object of GET_CONFIG page 5 (`title`, `provider`, `url`) and page 6 (`description`),
 * firmware #148. Empty means unset. A page without this object comes from firmware without site keys.
 */
@Serializable
data class OwnerConfig(
    val title: String? = null,
    val provider: String? = null,
    val url: String? = null,
    val description: String? = null,
)

/** `thing.mobility`, whether a Thing stays in one H3 cell or moves. The firmware default is [FIXED]. */
enum class ThingMobility(val wire: String) {
    FIXED("fixed"),
    MOVING("moving"),
    ;

    companion object {
        fun fromWire(value: String?): ThingMobility? = entries.firstOrNull { it.wire == value }
    }
}

/** Board-provisioned identity of the replaceable sensor module. Not a calibration certificate. */
@Serializable
data class SensorConfig(
    val vendor: String? = null,
    val model: String? = null,
    val serial: String? = null,
    @SerialName("batch_candidate") val batchCandidate: Int? = null,
)

/** `ble.pair` values. */
enum class PairMode(val wire: String, val label: String) {
    RANDOM("random", "Random passkey (shown on the screen)"),
    FIXED("fixed", "Fixed PIN"),
    NONE("none", "No passkey (Just Works, lab only)");

    companion object {
        fun fromWire(value: String?): PairMode? = entries.firstOrNull { it.wire == value }
    }
}

@Serializable
data class BleConfig(
    /** `random` | `fixed` | `none`. */
    val pair: String? = null,
    /** 1 when a fixed PIN is stored. The firmware never echoes the PIN itself. */
    @SerialName("pin_set") val pinSet: Int? = null,
    /** 1 while the legacy universal PIN is still set, the phone's cue to ask for a new one. */
    @SerialName("pin_default") val pinDefault: Int? = null,
    /** Bonded phones currently stored (max 3). */
    val bonds: Int? = null,
    /** What the device detected at first boot (1 = display present). */
    val display: Int? = null,
) {
    val pairMode: PairMode? get() = PairMode.fromWire(pair)
    val isPinDefault: Boolean get() = pinDefault == 1
    val hasPin: Boolean get() = pinSet == 1
}

/** `wifi.state` values. */
enum class WifiState(val wire: String) {
    OFF("off"), CONNECTING("connecting"), CONNECTED("connected"), FAILED("failed");

    companion object {
        fun fromWire(value: String?): WifiState? = entries.firstOrNull { it.wire == value }
    }
}

@Serializable
data class WifiConfig(
    val on: Int? = null,
    val ssid: String? = null,
    /** Secrets are write-only: the PSK is never echoed, only whether one is stored. */
    @SerialName("psk_set") val pskSet: Int? = null,
    /** `off` | `connecting` | `connected` | `failed`. */
    val state: String? = null,
    val ip: String? = null,
    val rssi: Int? = null,
    val mac: String? = null,
) {
    val isOn: Boolean get() = on == 1
    val hasPsk: Boolean get() = pskSet == 1
    val wifiState: WifiState? get() = WifiState.fromWire(state)
}

@Serializable
data class LanConfig(
    val on: Int? = null,
    val port: Int? = null,
    /** mDNS host label such as `os-6b40`. */
    val host: String? = null,
    /** Authenticated TCP clients right now (0 to 3). */
    val clients: Int? = null,
) {
    val isOn: Boolean get() = on == 1
}

/** Which local check a [ConfigPatch] value failed. Apps map it to their own copy. */
enum class ConfigProblem { PIN_FORMAT, SSID_EMPTY, SSID_TOO_LONG, PSK_TOO_SHORT, PSK_TOO_LONG, STICKER_FORMAT, LINE_BREAK, SITE_VALUE, FIELD_VALUE }

/**
 * GET_CONFIG pages 5 and 6 as one [ThingSite]. Page 5 gives `owner.title`, `owner.provider`,
 * `owner.url` and `thing.deployment_id`, page 6 `owner.description`. A key a page left out stays null.
 */
fun siteOf(page5: DeviceConfig, page6: DeviceConfig): ThingSite = ThingSite(
    title = page5.owner?.title,
    provider = page5.owner?.provider,
    url = page5.owner?.url,
    description = page6.owner?.description,
    deploymentId = page5.thing?.deploymentId,
)

/** [message] is technical (for logs and tests) and never contains the rejected value. */
class ConfigValidationException(val problem: ConfigProblem, message: String) : IllegalArgumentException(message)

/**
 * Builds the `SET_CONFIG` body: `key=value` lines, UTF-8, `\n`-separated. Partial by contract —
 * only keys present change — and validated here with the same limits the firmware applies, so
 * an obviously bad value never reaches the device.
 */
class ConfigPatch private constructor(private val lines: List<Pair<String, String>>) {

    val isEmpty: Boolean get() = lines.isEmpty()
    val keys: List<String> get() = lines.map { it.first }

    /** Whether the patch touches `ble.*` settings that only apply at the next boot. */
    val changesBle: Boolean get() = lines.any { it.first == KEY_BLE_PAIR || it.first == KEY_BLE_PIN }

    /**
     * Whether the patch carries a secret (`wifi.psk`, `ble.pin` or an upload key, access key id,
     * secret, `sck_` key or SAS, see [ConfigFields.SECRET_KEYS]). Such a patch goes only over the
     * Bluetooth link, which is encrypted, never the plaintext LAN socket (#155). Pair mode `none`
     * is encrypted without MITM protection and is lab only per the firmware docs.
     */
    val carriesSecret: Boolean get() = lines.any { it.first in SECRET_KEYS }

    /** Whether this patch holds upload (`up.`) keys, and so nothing else. */
    val isUpload: Boolean get() = lines.isNotEmpty() && lines.all { it.first.startsWith(ConfigFields.UPLOAD_PREFIX) }

    /** Whether this patch holds owner site keys, and so nothing else. */
    val isSite: Boolean get() = lines.isNotEmpty() && lines.all { it.first in ConfigFields.SITE_KEYS }

    /** The wire text. Each line ends in `\n`; the firmware skips empty lines. */
    fun encode(): String = buildString {
        for ((k, v) in lines) append(k).append('=').append(v).append('\n')
    }

    /** Keys only, for logs: values may be secrets. */
    fun describe(): String = keys.joinToString(",")

    override fun toString(): String = "ConfigPatch(${describe()})"

    class Builder {
        private val lines = ArrayList<Pair<String, String>>()

        fun blePair(mode: PairMode): Builder = add(KEY_BLE_PAIR, mode.wire)

        /** Exactly six ASCII digits, `000000`–`999999`. */
        fun blePin(pin: String): Builder {
            if (pin.length != 6 || !pin.all { it in '0'..'9' }) {
                throw ConfigValidationException(ConfigProblem.PIN_FORMAT, "PIN must be exactly 6 digits")
            }
            return add(KEY_BLE_PIN, pin)
        }

        /**
         * The Thing's location as a res 8 H3 [cell], or empty to clear it. No coordinates cross this
         * API. `location.resolution` is always [H3Cell.RESOLUTION], the only value the app sends.
         */
        fun location(cell: String, country: String): Builder {
            require(cell.isEmpty() || H3Cell.isCellHex(cell, H3Cell.RESOLUTION)) { "location cell must be a res 8 H3 cell" }
            require(country.isEmpty() || Regex("[A-Z]{2}").matches(country)) { "country must be an uppercase ISO alpha2 code" }
            add(ConfigFields.LOCATION_CELL, cell)
            add(ConfigFields.LOCATION_RESOLUTION, H3Cell.RESOLUTION.toString())
            return add(ConfigFields.LOCATION_COUNTRY, country)
        }

        /** `thing.mobility`, whether the Thing stays in one cell or moves. */
        fun thingMobility(mobility: ThingMobility): Builder = add(ConfigFields.THING_MOBILITY, mobility.wire)

        fun clearBonds(): Builder = add(ConfigFields.BLE_CLEAR_BONDS, "1")

        fun wifiOn(on: Boolean): Builder = add(ConfigFields.WIFI_ON, if (on) "1" else "0")

        /**
         * 1 to [SSID_MAX_BYTES] bytes UTF-8, no control character (below 0x20, or 0x7F). The wire
         * format is line based and the firmware refuses the same characters.
         */
        fun wifiSsid(ssid: String): Builder {
            val bytes = ssid.encodeToByteArray().size
            if (bytes == 0) throw ConfigValidationException(ConfigProblem.SSID_EMPTY, "SSID is empty")
            if (bytes > SSID_MAX_BYTES) throw ConfigValidationException(ConfigProblem.SSID_TOO_LONG, "SSID is $bytes bytes, max $SSID_MAX_BYTES")
            requireNoControl(ssid, "SSID")
            return add(ConfigFields.WIFI_SSID, ssid)
        }

        /**
         * Empty for an open network, else [PSK_MIN_BYTES] to [PSK_MAX_BYTES] bytes UTF-8 with no
         * control character, the WPA2 rule the firmware applies.
         */
        fun wifiPsk(psk: String): Builder {
            val bytes = psk.encodeToByteArray().size
            if (bytes in 1 until PSK_MIN_BYTES) throw ConfigValidationException(ConfigProblem.PSK_TOO_SHORT, "passphrase is $bytes bytes, min $PSK_MIN_BYTES")
            if (bytes > PSK_MAX_BYTES) throw ConfigValidationException(ConfigProblem.PSK_TOO_LONG, "passphrase is $bytes bytes, max $PSK_MAX_BYTES")
            requireNoControl(psk, "passphrase")
            return add(KEY_WIFI_PSK, psk)
        }

        fun lanOn(on: Boolean): Builder = add(ConfigFields.LAN_ON, if (on) "1" else "0")

        fun rotateToken(): Builder = add(ConfigFields.LAN_ROTATE_TOKEN, "1")

        /**
         * The replaceable sensor module's identity. A family checks its own sticker format first and
         * calls this with the checked values.
         */
        fun sensorIdentity(vendor: String, model: String, serial: String, batchCandidate: Boolean): Builder {
            requireSingleLine(vendor, "sensor vendor")
            requireSingleLine(model, "sensor model")
            requireSingleLine(serial, "sensor serial")
            add(ConfigFields.SENSOR_VENDOR, vendor)
            add(ConfigFields.SENSOR_MODEL, model)
            add(ConfigFields.SENSOR_SERIAL, serial)
            return add(ConfigFields.SENSOR_BATCH_CANDIDATE, if (batchCandidate) "1" else "0")
        }

        /**
         * One owner site value, checked with [SiteRules]. Empty clears it on the board. The site keys
         * go in a patch of their own, see [build].
         */
        fun site(field: SiteField, value: String): Builder {
            val problem = SiteRules.check(field, value)
            val key = ConfigFields.siteKey(field)
            if (problem != null) throw ConfigValidationException(ConfigProblem.SITE_VALUE, "$key refused: $problem")
            return add(key, value)
        }

        /**
         * The setup record, [SetupAck.version] of the step list and its done bits, sent together so
         * the bits never refer to another list.
         */
        fun setupAck(version: Int, ack: Int): Builder {
            require(version >= 1) { "setup_v is never 0" }
            require(ack >= 0) { "setup_ack is a positive mask" }
            add(ConfigFields.THING_SETUP_V, version.toString())
            return add(ConfigFields.THING_SETUP_ACK, ack.toString())
        }

        /**
         * One board key a template declared, already through [ConfigFields.merge]. A secret key, a key
         * under [ConfigFields.RESERVED_PREFIXES] or a field [ConfigFields.merge] drops is refused, so
         * the app keys keep their typed methods. [value] is checked against the field's [FieldType]
         * and refused with [ConfigProblem.FIELD_VALUE] when it does not fit, without echoing it.
         */
        fun field(field: ConfigField, value: String): Builder {
            require(!field.secret && field.key !in SECRET_KEYS) { "a secret key is never declared" }
            require(!ConfigFields.isReserved(field.key)) { "${field.key} is set by its own method" }
            val floor = ConfigFields.merge(listOf(field)).singleOrNull()
            require(floor == field) { "${field.key} is not a board key the app accepts" }
            if (!fits(field.type, value)) {
                throw ConfigValidationException(ConfigProblem.FIELD_VALUE, "${field.key} refused a value")
            }
            return add(field.key, value)
        }

        private fun fits(type: FieldType, value: String): Boolean {
            if (value.any { it < ' ' || it == '\u007F' }) return false
            return when (type) {
                is FieldType.Text -> value.encodeToByteArray().size in type.minBytes..type.maxBytes
                is FieldType.IntBetween -> value.toIntOrNull()?.takeIf { it.toString() == value } in type.min..type.max
                is FieldType.Choice -> value in type.values
                FieldType.Toggle -> value == "0" || value == "1"
                FieldType.Action -> value == "1"
                is FieldType.Digits, FieldType.H3Cell, FieldType.Country -> false
            }
        }

        /**
         * One upload line, already checked by [UploadRules] in [UploadRequests], which also orders the
         * lines into the firmware request shapes. Here only the key and its [FieldType] are checked.
         */
        internal fun upload(key: String, value: String): Builder {
            val field = requireNotNull(ConfigFields.of(key)) { "$key is not an upload key" }
            require(key.startsWith(ConfigFields.UPLOAD_PREFIX)) { "$key is not an upload key" }
            require(fits(field.type, value)) { "$key refused a value" }
            return add(key, value)
        }

        /** Every value of [changes], the fields [ThingSite.changesFrom] found. */
        fun site(changes: Map<SiteField, String>): Builder {
            for ((field, value) in changes) site(field, value)
            return this
        }

        /**
         * The patch. A patch that mixes upload (`up.`) keys with any other key is refused, the firmware
         * answers it `ERROR` 12 `up-mixed`. A patch that mixes owner site keys with any other key is
         * refused, because old firmware refuses the whole request on an unknown key and the firmware keeps the site in its
         * own record. A site write must never cost a location or a name write.
         */
        fun build(): ConfigPatch {
            val site = lines.count { it.first in ConfigFields.SITE_KEYS }
            check(site == 0 || site == lines.size) { "owner site keys go in their own SET_CONFIG" }
            val upload = lines.count { it.first.startsWith(ConfigFields.UPLOAD_PREFIX) }
            check(upload == 0 || upload == lines.size) { "upload keys go in their own SET_CONFIG" }
            return ConfigPatch(lines.toList())
        }

        private fun add(key: String, value: String): Builder {
            lines.removeAll { it.first == key }
            lines += key to value
            return this
        }

        private fun requireSingleLine(value: String, what: String) {
            if (value.any { it == '\n' || it == '\r' || it == '\u0000' }) {
                throw ConfigValidationException(ConfigProblem.LINE_BREAK, "$what must not contain line breaks")
            }
        }

        /** Wi-Fi values carry no control character, the firmware rule. Reported as [ConfigProblem.LINE_BREAK]. */
        private fun requireNoControl(value: String, what: String) {
            if (value.any { it < ' ' || it == '\u007F' }) {
                throw ConfigValidationException(ConfigProblem.LINE_BREAK, "$what must not contain control characters")
            }
        }
    }

    companion object {
        const val KEY_BLE_PAIR = ConfigFields.BLE_PAIR
        const val KEY_BLE_PIN = ConfigFields.BLE_PIN
        const val KEY_WIFI_PSK = ConfigFields.WIFI_PSK

        /**
         * The H3 cell hex of the phone's own fix, which the board keeps in RAM for 300 s after the
         * last request that sent it and writes with `location_source` 3 on a moving Thing. The firmware accepts it. No builder here sends it (#264).
         */
        const val KEY_LOCATION_PHONE_CELL = "location.phone_cell"

        /** Keys whose values are secrets, from the [ConfigFields] table. See [carriesSecret]. */
        val SECRET_KEYS: Set<String> get() = ConfigFields.SECRET_KEYS
        const val SSID_MAX_BYTES = 32
        const val PSK_MIN_BYTES = 8
        const val PSK_MAX_BYTES = 63

        fun build(block: Builder.() -> Unit): ConfigPatch = Builder().apply(block).build()
    }
}
