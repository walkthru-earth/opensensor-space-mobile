package space.opensensor.data.history

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.longOrNull
import space.opensensor.model.DataFileName

/**
 * One sensor of a file, from the footer `sensors`. [prefix] starts the name of each column it wrote, and
 * is empty for the main sensor. A sensor that reports no [model] of its own has the one the firmware
 * expects. [serial] is there only when the owner typed it.
 */
data class FooterSensor(val model: String, val prefix: String, val firmware: String? = null, val serial: String? = null)

/**
 * The clock of a file, from the footer `clock`, the moment [anchorUtcUs] at which the clock was last set
 * and the time since boot [anchorMonoUs] of that same moment. It gives the time since boot of every row
 * from its event time. That is exact for rows after the last clock correction, and off by the small
 * corrections after it for an earlier row (firmware decision 0008).
 */
data class FileClock(val anchorUtcUs: Long, val anchorMonoUs: Long) {
    /** Microseconds since boot of the row at [utcNs], below 0 when a later correction moved the clock past the boot. */
    fun sinceBootUs(utcNs: Long): Long = utcNs.floorDiv(NS_PER_US) - anchorUtcUs + anchorMonoUs

    companion object {
        private const val NS_PER_US = 1_000L

        /** The largest value either member may have, the microseconds of the last time the app can hold. */
        private const val MAX_US = Long.MAX_VALUE / NS_PER_US

        /** The clock of the two footer members, null when either is negative or too large to subtract safely. */
        fun of(anchorUtcUs: Long, anchorMonoUs: Long): FileClock? =
            if (anchorUtcUs in 0..MAX_US && anchorMonoUs in 0..MAX_US) FileClock(anchorUtcUs, anchorMonoUs) else null
    }
}

/**
 * Whose rows a file holds and what they are for, the footer `thing.id` and `file.purpose`. Read from a footer
 * of any layout, also one [OpenSensorFooter] does not trust, since these two only keep a file out of
 * History. A file of an older layout that is a benchmark copy or belongs to another thing stays out too.
 * Each is null when the footer has none of the right kind.
 */
data class FooterOrigin(val thingId: String?, val purpose: String?) {
    companion object {
        private val NONE = FooterOrigin(null, null)

        /** The origin a file with Parquet [keyValues] names. Never throws. */
        fun of(keyValues: Map<String, String>): FooterOrigin {
            val root = try {
                keyValues[OpenSensorFooter.KEY]?.let(Json::parseToJsonElement) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            } ?: return NONE
            fun text(obj: String, field: String): String? =
                ((root[obj] as? JsonObject)?.get(field) as? JsonPrimitive)?.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() }
            return FooterOrigin(text("thing", "id"), text("file", "purpose"))
        }
    }
}

/** The footer version of a file against the one the app reads. A file of another one is kept and never read into History. */
enum class FooterFormat { CURRENT, OLDER, NEWER }

/**
 * The fields the app reads from a file's `opensensor` footer, the one Parquet key-value entry of the
 * stac-opensensor v0.2 footer contract (compact UTF-8 JSON, in the style of GeoParquet `geo`). The
 * standard GeoParquet `geo` key may sit beside it and is not read here. No other footer key is read.
 * A file older than firmware decision 0008 has no `clock`, `sensors` or `health`, so it has no footer here.
 * A footer is trusted only when its `version` is 0.2 with any patch and it has every member
 * `footer.json` requires ([REQUIRED]). Members it does not require, and fields not named here, are
 * ignored. So a parsed footer always has [version], [dictionarySha256], [templateSha256], [thingId], [mobility]
 * and [purpose]. The app never writes this key. A derived day file carries [AppDay] instead,
 * and [AppDay.asFooter] is the one footer without a thing.
 */
data class OpenSensorFooter(
    /**
     * `version`, 0.2 with any patch. Always set on a parsed footer. The File Item of the file and the
     * Collection whose newest file it is list the stac-opensensor schema and profile of this version.
     */
    val version: String? = null,
    /** `acquisition.sample_interval_ms`, null when not positive, so the template default applies. */
    val sampleIntervalMs: Long? = null,
    /** `dictionary.sha256`, the firmware dictionary digest. Always set on a parsed footer. */
    val dictionarySha256: String? = null,
    /** `template.sha256`, the SHA-256 of the exact board template bytes. Always set on a parsed footer. */
    val templateSha256: String? = null,
    /**
     * `template.href`, where the exact template bytes can be fetched. [REQUIRED] makes it present and
     * not JSON null on a parsed footer, and it is null here only when it is not a non empty string, a
     * number or an empty string for example. Only a hint, `TemplateHrefs` fetches it and keeps the bytes
     * only when they hash to [templateSha256], so a value of the wrong kind never drops the rest of the
     * footer.
     */
    val templateHref: String? = null,
    /** `thing.id`, the thing that wrote the file. Always set on a parsed footer. */
    val thingId: String? = null,
    /** `thing.mobility`. Always set on a parsed footer. */
    val mobility: Mobility? = null,
    /**
     * `thing.placement`, where a fixed Thing stands. Null when the owner has not answered, for a moving
     * Thing, for version 0.2.0, which has no such member, and for a value that is no [Placement]. None of
     * these drops the rest of the footer.
     */
    val placement: Placement? = null,
    /** `file.purpose`, `telemetry` for thing data. Always set on a parsed footer. */
    val purpose: String? = null,
    /**
     * `file.rotation_interval_s`, the length of the slot the file is named after, always
     * [DataFileName.SLOT_S]. Null when of another kind or another value, which never drops the rest of
     * the footer.
     */
    val rotationIntervalS: Long? = null,
    /** `firmware.boot_id`, 32 lowercase hex. Null when of another form, which never drops the rest of the footer. */
    val bootId: String? = null,
    /**
     * `file.counter`, the number of the file within its boot, from 0. Null when present but not a whole
     * number of 0 or more, which never drops the rest of the footer.
     */
    val fileCounter: Long? = null,
    /** `clock`, the time since boot of every row. Null when its members are of the wrong kind, which never drops the rest of the footer. */
    val clock: FileClock? = null,
    /** `sensors`, the main one first. An entry of the wrong kind is left out. */
    val sensors: List<FooterSensor> = emptyList(),
) {
    companion object {
        /** The only footer key of the contract. */
        const val KEY = "opensensor"

        /**
         * The footer versions the app reads. While the contract is 0.x a minor bump breaks readers, so
         * the major and the minor must be 0.2 and only the patch may differ (stac-opensensor PROFILE.md,
         * Versioning).
         */
        private val SUPPORTED_VERSION = Regex("^0\\.2\\.[0-9]+$")
        private const val SUPPORTED_MINOR = 2
        private val ANY_VERSION = Regex("^([0-9]+)\\.([0-9]+)\\.[0-9]+$")
        private const val VERSION = "version"
        private const val DICTIONARY = "dictionary"
        private const val TEMPLATE = "template"
        private const val ACQUISITION = "acquisition"
        private const val THING = "thing"
        private const val MOBILITY = "mobility"
        private const val PLACEMENT = "placement"

        /** The one version of 0.2 without `thing.placement`. */
        private const val WITHOUT_PLACEMENT = "0.2.0"
        private const val FILE = "file"
        private const val ID = "id"
        private const val PURPOSE = "purpose"
        private const val SHA256 = "sha256"
        private const val HREF = "href"
        private const val SAMPLE_INTERVAL_MS = "sample_interval_ms"
        private const val ROTATION_INTERVAL_S = "rotation_interval_s"
        private const val COUNTER = "counter"
        private const val FIRMWARE = "firmware"
        private const val BOOT_ID = "boot_id"
        private const val CLOCK = "clock"
        private const val ANCHOR_UTC_US = "anchor_utc_us"
        private const val ANCHOR_MONO_US = "anchor_mono_us"
        private const val SENSORS = "sensors"
        private const val MODEL = "model"
        private const val PREFIX = "prefix"
        private const val VERSION_OF_SENSOR = "firmware"
        private const val SERIAL = "serial"

        /**
         * Every member stac-opensensor v0.2 `footer.json` requires below the top level, object by
         * object. `sensors` is a list and is checked on its own. Each object must be a JSON object, and a footer without one of these members, or with
         * JSON null in its place, is not trusted. The top level `version` is checked on its own.
         *
         * This check enforces presence and non null only, never the types `footer.json` gives. A member
         * the app reads is checked for its kind where [parse] reads it. One that holds only a hint, like
         * `template.href` or `file.rotation_interval_s`, is left out when of the wrong kind and the
         * footer still parses. Members the app does not read are not checked further.
         */
        val REQUIRED: Map<String, List<String>> = mapOf(
            THING to listOf(ID, "device_id", "board", MOBILITY),
            FIRMWARE to listOf(VERSION, "schema", BOOT_ID),
            DICTIONARY to listOf(SHA256),
            TEMPLATE to listOf(HREF, SHA256),
            ACQUISITION to listOf(SAMPLE_INTERVAL_MS, "time_semantics"),
            CLOCK to listOf(ANCHOR_UTC_US, ANCHOR_MONO_US),
            "health" to listOf("heap_min_free_bytes", "psram_free_bytes", "rows_dropped", "sample_deadlines_missed", "storage_errors", "queue_high_water"),
            FILE to listOf(ROTATION_INTERVAL_S, COUNTER, "row_groups", "row_group_rows_max", "compression", PURPOSE),
        )

        private val SHA256_HEX = Regex("^[0-9a-f]{64}$")
        private val BOOT_HEX = Regex("^[0-9a-f]{32}$")
        private val SENSOR_PREFIX = Regex("^(?:[a-z][a-z0-9]*_)?$")

        /**
         * Which version the footer of a file with Parquet [keyValues] states, whatever else it holds. Null
         * without a [KEY] or a version of three numbers, which is no footer of any format. Never throws.
         */
        fun formatOf(keyValues: Map<String, String>): FooterFormat? {
            val root = try {
                keyValues[KEY]?.let(Json::parseToJsonElement) as? JsonObject
            } catch (_: IllegalArgumentException) {
                null
            }
            val version = (root?.get(VERSION) as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            if (SUPPORTED_VERSION.matches(version)) return FooterFormat.CURRENT
            val (major, minor) = ANY_VERSION.matchEntire(version)?.destructured ?: return null
            // A number too large for an Int is newer than any this app knows.
            val older = (major.toIntOrNull() ?: 1) == 0 && (minor.toIntOrNull() ?: SUPPORTED_MINOR) < SUPPORTED_MINOR
            return if (older) FooterFormat.OLDER else FooterFormat.NEWER
        }

        /** Whether the footer states a version the app does not read ([FooterFormat]). */
        fun isOtherFormat(keyValues: Map<String, String>): Boolean = formatOf(keyValues).let { it != null && it != FooterFormat.CURRENT }

        /**
         * The footer of a file with Parquet [keyValues], or null when it has none History can trust. A
         * missing [KEY], JSON that is not an object, a version other than 0.2 with any patch, a missing
         * [REQUIRED] member, `sensors` that is not a list, a malformed digest, an empty `thing.id` or `file.purpose`, a mobility other
         * than `fixed` or `moving` or a sample interval that is not an integer all mean no footer, the
         * same as a file written without one.
         */
        fun of(keyValues: Map<String, String>): OpenSensorFooter? = keyValues[KEY]?.let(::parse)

        /** Parses the JSON [value] of a [KEY] entry, null under the rules of [of]. */
        fun parse(value: String): OpenSensorFooter? = try {
            val root = Json.parseToJsonElement(value) as? JsonObject ?: throw Malformed()
            val version = (root[VERSION] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: throw Malformed()
            if (!SUPPORTED_VERSION.matches(version)) throw Malformed()
            for ((obj, fields) in REQUIRED) {
                val parent = root[obj] as? JsonObject ?: throw Malformed()
                for (field in fields) if (parent[field] == null || parent[field] is JsonNull) throw Malformed()
            }
            val sensors = root[SENSORS] as? JsonArray ?: throw Malformed()
            val mobility = Mobility.of(text(root.member(THING, MOBILITY) ?: throw Malformed())) ?: throw Malformed()
            OpenSensorFooter(
                version = version,
                sampleIntervalMs = root.member(ACQUISITION, SAMPLE_INTERVAL_MS)?.let { ms ->
                    if (ms.isString) throw Malformed()
                    ms.longOrNull ?: throw Malformed()
                }?.takeIf { it > 0 },
                dictionarySha256 = root.member(DICTIONARY, SHA256)?.let(::sha256),
                templateSha256 = root.member(TEMPLATE, SHA256)?.let(::sha256),
                templateHref = (root[TEMPLATE] as? JsonObject)?.get(HREF)
                    ?.let { it as? JsonPrimitive }
                    ?.takeIf { it.isString }
                    ?.content
                    ?.takeIf { it.isNotEmpty() },
                thingId = text(root.member(THING, ID) ?: throw Malformed()),
                mobility = mobility,
                placement = ((root[THING] as? JsonObject)?.get(PLACEMENT) as? JsonPrimitive)
                    ?.takeIf { it.isString && mobility == Mobility.FIXED && version != WITHOUT_PLACEMENT }
                    ?.let { Placement.of(it.content) },
                purpose = text(root.member(FILE, PURPOSE) ?: throw Malformed()),
                // A window of the wrong kind or value is treated like one outside the set. The rest of
                // the footer survives, so History keeps its digests and the File Item reports the window.
                rotationIntervalS = (root[FILE] as? JsonObject)?.get(ROTATION_INTERVAL_S)
                    ?.let { it as? JsonPrimitive }
                    ?.takeIf { !it.isString }
                    ?.longOrNull
                    ?.takeIf { it == DataFileName.SLOT_S },
                bootId = ((root[FIRMWARE] as? JsonObject)?.get(BOOT_ID) as? JsonPrimitive)
                    ?.takeIf { it.isString && BOOT_HEX.matches(it.content) }
                    ?.content,
                fileCounter = ((root[FILE] as? JsonObject)?.get(COUNTER) as? JsonPrimitive)
                    ?.takeIf { !it.isString }
                    ?.longOrNull
                    ?.takeIf { it >= 0 },
                clock = (root[CLOCK] as? JsonObject)?.let(::clock),
                sensors = sensors.mapNotNull { (it as? JsonObject)?.let(::sensor) },
            )
        } catch (_: Malformed) {
            null
        } catch (_: IllegalArgumentException) {
            // Not JSON at all. kotlinx serialization throws a subclass of it.
            null
        }

        private fun clock(value: JsonObject): FileClock? {
            fun micros(field: String): Long? = (value[field] as? JsonPrimitive)?.takeIf { !it.isString }?.longOrNull
            return FileClock.of(micros(ANCHOR_UTC_US) ?: return null, micros(ANCHOR_MONO_US) ?: return null)
        }

        private fun sensor(value: JsonObject): FooterSensor? {
            fun string(field: String): String? = (value[field] as? JsonPrimitive)?.takeIf { it.isString }?.content
            val model = string(MODEL)?.takeIf { it.isNotEmpty() } ?: return null
            val prefix = string(PREFIX)?.takeIf(SENSOR_PREFIX::matches) ?: return null
            return FooterSensor(model, prefix, string(VERSION_OF_SENSOR), string(SERIAL))
        }

        /** Member [field] of object [obj], null when either is left out. Throws [Malformed] when one is not the right kind. */
        private fun JsonObject.member(obj: String, field: String): JsonPrimitive? {
            val parent = this[obj] ?: return null
            if (parent !is JsonObject) throw Malformed()
            val value = parent[field] ?: return null
            return value as? JsonPrimitive ?: throw Malformed()
        }

        private fun text(value: JsonPrimitive): String =
            value.takeIf { it.isString }?.content?.takeIf { it.isNotEmpty() } ?: throw Malformed()

        private fun sha256(value: JsonPrimitive): String =
            value.takeIf { it.isString }?.content?.takeIf { SHA256_HEX.matches(it) } ?: throw Malformed()
    }

    /** `thing.mobility`, whether a Thing stays in one H3 cell or moves. */
    enum class Mobility(val wire: String) {
        FIXED("fixed"),
        MOVING("moving"),
        ;

        companion object {
            fun of(value: String): Mobility? = entries.firstOrNull { it.wire == value }
        }
    }

    /** `thing.placement`, whether a fixed Thing stands indoors or outdoors. */
    enum class Placement(val wire: String) {
        INDOOR("indoor"),
        OUTDOOR("outdoor"),
        ;

        companion object {
            fun of(value: String): Placement? = entries.firstOrNull { it.wire == value }
        }
    }

    /** A footer value of the wrong kind, which makes the whole footer untrusted. */
    private class Malformed : Exception()
}
