package space.opensensor.stac

import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.addJsonArray
import kotlinx.serialization.json.addJsonObject
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.doubleOrNull
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.protocol.CollectionState
import space.opensensor.model.FileChecksum

/**
 * What a Thing Collection reads from the newest footer of its Thing. [templateHref] and
 * [templateSha256] are the footer `template.href` and `template.sha256`, the board template the files
 * were written against, and [templateSha256] is SHA-256 hex. The constructor is private, so [of] is
 * the only way in and every field comes from one footer. [ConsistentCopyVisibility] keeps `copy` private too.
 */
@ConsistentCopyVisibility
data class CollectionFooter private constructor(
    val thingId: String,
    val mobility: OpenSensorFooter.Mobility,
    val templateHref: String,
    val templateSha256: String,
    /** The footer version, which picks the schema and profile the Collection lists. */
    val version: String,
    /** Where a fixed Thing stands, null without an answer. */
    val placement: OpenSensorFooter.Placement?,
) {
    companion object {
        /**
         * The Collection fields of a parsed [footer], or null where firmware `check_all` refuses them
         * (`BadThing`, `BadTemplateLink`). That is no mobility, no version, a Thing id that is not a lowercase UUID, a
         * `template.href` that is not absolute (a scheme, a colon, more, all printable ASCII), or a
         * template hash that is not lowercase SHA-256 hex. The href is the footer's own
         * [OpenSensorFooter.templateHref], so the Collection links the template the files name.
         */
        fun of(footer: OpenSensorFooter): CollectionFooter? = CollectionFooter(
            thingId = footer.thingId?.takeIf(THING_UUID::matches) ?: return null,
            mobility = footer.mobility ?: return null,
            templateHref = footer.templateHref?.takeIf(ABSOLUTE_HREF::matches) ?: return null,
            templateSha256 = footer.templateSha256?.takeIf(FileChecksum::isSha256Hex) ?: return null,
            version = footer.version ?: return null,
            placement = footer.placement,
        )

        /** Firmware `uuid`, 8-4-4-4-12 lowercase hex. */
        private val THING_UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        /** Firmware `absolute_href`, the profile catalogLink scheme pattern over printable ASCII. */
        private val ABSOLUTE_HREF = Regex("^[A-Za-z][A-Za-z0-9+.-]*:[!-~]+$")
    }
}

/**
 * The upload ledger of a Thing, what its Collection extent covers. [start] is the earliest
 * `start_datetime` of its uploaded Items, [end] the latest `end_datetime`, the Collection `updated`,
 * and [bbox] the union of their boxes, west, south, east, north. [start] and [end] are RFC 3339 UTC
 * with `Z`, as the Items give them, and [end] is not before [start]. Every ledger keeps the limits of
 * firmware `extent_of`, a finite box within -180..180 and -90..90 with west not after east and south not
 * after north (`BadFile`), a start from 1970 on and an end before 2100 (`TimeRange`).
 */
data class CollectionLedger(val start: String, val end: String, val bbox: List<Double>) {
    init {
        require(bbox.size == 4) { "a bbox has four numbers" }
        val from = requireNotNull(Rfc3339.micros(start)) { "start is not RFC 3339 UTC" }
        val to = requireNotNull(Rfc3339.micros(end)) { "end is not RFC 3339 UTC" }
        require(to >= from) { "the ledger ends before it starts" }
        require(boxFits(bbox)) { "the bbox is not finite, in range and ordered" }
        require(timeFits(from, to)) { "the ledger is not within 1970 to 2099" }
    }

    companion object {
        /**
         * The ledger of the uploaded [items], as stac-opensensor `scripts/check-profile.mjs` and
         * `portolan.mjs` `latestEnd` compute it. Starts and ends compare as instants, never as
         * text, so `13:00:00Z` comes before `13:00:00.5Z`. Null when there is no Item, or an Item has no
         * start, no end, an end before its start or no bbox. A start or end that is JSON null, a number,
         * or a string that is not RFC 3339 UTC counts as none. Each Item is held to the firmware
         * `extent_of` limits before the union, so one Item cannot hide another's bad box or time, and the
         * ledger is null where the board would refuse the Collection.
         */
        fun of(items: List<JsonObject>): CollectionLedger? {
            if (items.isEmpty()) return null
            val spans = items.map { item ->
                val properties = item["properties"] as? JsonObject ?: return null
                val start = properties.instant("start_datetime") ?: return null
                val end = properties.instant("end_datetime") ?: return null
                if (end.second < start.second || !timeFits(start.second, end.second)) return null
                start to end
            }
            val boxes = items.map { item -> (item["bbox"] as? JsonArray)?.map { (it as? JsonPrimitive)?.takeIf { p -> !p.isString }?.doubleOrNull ?: return null } ?: return null }
            if (!boxes.all(::boxFits)) return null
            return CollectionLedger(
                start = spans.map { it.first }.minBy { it.second }.first,
                end = spans.map { it.second }.maxBy { it.second }.first,
                bbox = listOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] }),
            )
        }

        /**
         * The ledger of the uploaded [files], as firmware `extent_of` keeps it, the earliest start, the
         * latest end and the union of the boxes. Null when there is no file, or a file has no name, a box
         * that is not finite, out of range or inverted, an end before its start, a start before 1970 or
         * an end from 2100 on (`BadFile`, `TimeRange`).
         */
        fun ofFiles(files: List<UploadedFile>): CollectionLedger? {
            if (files.isEmpty()) return null
            if (files.any { f -> f.name.isEmpty() || !boxFits(f.bbox) || f.endUs < f.startUs || !timeFits(f.startUs, f.endUs) }) return null
            return CollectionLedger(
                start = FileItems.rfc3339(files.minOf { it.startUs } * NS_PER_US),
                end = FileItems.rfc3339(files.maxOf { it.endUs } * NS_PER_US),
                bbox = listOf(files.minOf { it.bbox[0] }, files.minOf { it.bbox[1] }, files.maxOf { it.bbox[2] }, files.maxOf { it.bbox[3] }),
            )
        }

        private const val NS_PER_US = 1_000L

        /** Firmware `kMaxTimeUs`, 2100-01-01T00:00:00Z. */
        private const val MAX_TIME_US = 4_102_444_800_000_000L

        /** Firmware `extent_of` `BadFile` box rule, four finite numbers in range, west <= east, south <= north. */
        private fun boxFits(bbox: List<Double>): Boolean {
            if (bbox.size != 4 || bbox.any { !it.isFinite() }) return false
            val (west, south, east, north) = bbox
            return west >= -180 && east <= 180 && west <= east && south >= -90 && north <= 90 && south <= north
        }

        /** Firmware `extent_of` `TimeRange`, a start from 1970 on and an end before 2100. */
        private fun timeFits(startUs: Long, endUs: Long): Boolean = startUs >= 0 && endUs < MAX_TIME_US

        private fun JsonObject.instant(key: String): Pair<String, Long>? {
            val text = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content ?: return null
            return text to (Rfc3339.micros(text) ?: return null)
        }
    }
}

/**
 * One uploaded file as a Thing Collection needs it, firmware `stac::FileSummary`. [name] is
 * the file name without `.parquet`. [windowUs] is the start of its rotation window, [startUs] and
 * [endUs] its Item `start_datetime` and `end_datetime`, all int64 microseconds since the epoch, and
 * [bbox] its Item box, west, south, east, north.
 */
data class UploadedFile(val name: String, val windowUs: Long, val startUs: Long, val endUs: Long, val bbox: List<Double>) {
    init {
        require(bbox.size == 4) { "a bbox has four numbers" }
    }

    companion object {
        /**
         * The index of the newest of [files], whose footer names the template the Collection links, as
         * canonical.mjs `latestFile` and `compareFiles` pick it. The later window start is newer, then the
         * later end, then the greater name in UTF-8 byte order, as the board compares names. An equal later
         * file never replaces an earlier one. Null when there is no file.
         */
        fun latest(files: List<UploadedFile>): Int? {
            if (files.isEmpty()) return null
            var best = 0
            for (i in 1 until files.size) if (compare(files[i], files[best]) > 0) best = i
            return best
        }

        private fun compare(a: UploadedFile, b: UploadedFile): Int =
            a.windowUs.compareTo(b.windowUs).takeIf { it != 0 }
                ?: a.endUs.compareTo(b.endUs).takeIf { it != 0 }
                ?: compareBytes(a.name.encodeToByteArray(), b.name.encodeToByteArray())

        private fun compareBytes(a: ByteArray, b: ByteArray): Int {
            for (i in 0 until minOf(a.size, b.size)) {
                val d = (a[i].toInt() and 0xFF) - (b[i].toInt() and 0xFF)
                if (d != 0) return d
            }
            return a.size - b.size
        }
    }
}

/**
 * The Thing Collection, `thing=<uuid>/collection.json`, in the canonical form of the
 * stac-opensensor commit the test fixtures come from, as `buildCollection` in its `scripts/canonical.mjs` writes it
 * and as the board writes it (firmware `firmware/common/stac/src/os_stac_collection.cpp`, #145). The
 * stac-opensensor schema and profile are those of the version the footer of the newest file states. The writer of a Thing's files writes its Collection, so
 * the board writes a board Thing's Collection and the phone checks it, and the phone writes one only for
 * a Thing it records itself. A Collection built here must equal the writer's as JSON values
 * ([CanonicalJson.difference]). Pure. It never uploads, writes or logs, and names H3 derived boxes
 * only, never a device position.
 */
object ThingCollections {
    const val STAC_VERSION = FileItems.STAC_VERSION
    const val LICENSE = "CC-BY-4.0"
    const val CONTACTS_EXTENSION = "https://stac-extensions.github.io/contacts/v0.1.1/schema.json"
    const val PARTITION_EXTENSION = "https://schemas.portolan-sdi.org/incubating/partition/v1.0.0/schema.json"
    const val PORTOLAN_EXTENSION = "https://schemas.portolan-sdi.org/portolan/v0.3.0/schema.json"

    /** The column key that names a scale, the scales by id, and the name of the column a client shows first. */
    const val SCALE = "opensensor:scale"
    const val SCALES = "opensensor:scales"
    const val PRIMARY = "opensensor:primary"

    /**
     * Every extension a Collection whose newest file has footer [version] can list, in the profile's order. Without a storage scheme it leaves
     * out [CollectionStorage.EXTENSION], and without contacts [CONTACTS_EXTENSION].
     */
    fun extensions(version: String): List<String> = listOf(
        "https://stac-extensions.github.io/table/v1.3.0/schema.json",
        "https://stac-extensions.github.io/cf/v1.0.0/schema.json",
        "https://stac-extensions.github.io/classification/v2.0.0/schema.json",
        "https://stac-extensions.github.io/file/v2.1.0/schema.json",
        PARTITION_EXTENSION,
        CollectionStorage.EXTENSION,
        CONTACTS_EXTENSION,
        PORTOLAN_EXTENSION,
        FileItems.schemaUrl(version),
        FileItems.profileUrl(version),
    )

    /** The Hive keys of `thing=<uuid>/year=YYYY/month=MM/day=DD/`, in path order. */
    val PARTITION_KEYS = listOf("year", "month", "day")

    /** The `thumbnail` asset every Collection names. The catalog host draws the picture. */
    val THUMBNAIL: JsonObject = buildJsonObject {
        put("href", "./thumbnail.png")
        put("type", "image/png")
        putJsonArray("roles") { add(JsonPrimitive("thumbnail")) }
        put("title", "Map preview")
        put("description", "The H3 cells of the Thing, drawn by the catalog host.")
    }

    private const val LICENSE_HREF = "https://creativecommons.org/licenses/by/4.0/"
    private const val CATALOG_HREF = "../catalog.json"
    private const val JSON_TYPE = "application/json"
    private const val TEXT_TYPE = "text/plain"
    private const val MARKDOWN_TYPE = "text/markdown"
    private const val HTML_TYPE = "text/html"
    private const val DESCRIBED_BY = "describedby"

    /** canonical.mjs `buildCollection`, a source page of a mirror is `^https://[^/?#]+`. */
    private val SOURCE_URL = Regex("^https://[^/?#]+")

    /** profile.json, a host `url` is `^https?://[^\s]+$`. */
    private val HOST_URL = Regex("""^https?://[^\s]+$""")

    /** profile.json, a host `email` is `^[^@\s]+@[^@\s]+\.[^@\s]+$`. */
    private val HOST_EMAIL = Regex("""^[^@\s]+@[^@\s]+\.[^@\s]+$""")

    /** Firmware `kMaxPrefixBytes`, the longest Collection location the board writes. */
    private const val MAX_PREFIX_BYTES = 384

    /** Firmware `storage_fits`, a custom S3 platform is an endpoint with no path. */
    private val ENDPOINT = Regex("^https?://[^/]+$")

    /** A sample interval JavaScript prints as it is written, with no exponent and no trailing zero. */
    private val PLAIN_NUMBER = Regex("""-?(0|[1-9][0-9]*)(\.[0-9]*[1-9])?""")

    /**
     * Why the board publishes no Collection for [owner], as page 11 `collection` names it, or null when
     * it publishes one. [CollectionState.NO_PROVIDER] when no provider is the producer,
     * [CollectionState.NO_HOST_URL] when there is no host, more than one, or a host with neither an
     * http or https `url` nor an `email`, and [CollectionState.NO_SOURCE_URL] for a mirror without an
     * https `source_url`. The first two are the profile's provider rules, which the board checks before
     * it writes (firmware `check_providers`). The last is the one owner config `buildCollection` refuses.
     *
     * The board decides "mirror" with one rule in its page 11 gate, its `up.commit` check and its
     * Collection writer (firmware `os_js_text.h` `js::same_provider_name`, #287), the rule [isMirror]
     * and the `via` link use here. [build] is null whenever this gives a reason.
     */
    fun refusal(owner: ThingOwner): CollectionState? {
        val providers = owner.providers
        if (providers.none { it.has(ThingOwner.PRODUCER) }) return CollectionState.NO_PROVIDER
        val hosts = providers.filter { it.has(ThingOwner.HOST) }
        val host = hosts.singleOrNull() ?: return CollectionState.NO_HOST_URL
        if (host.url?.let(HOST_URL::matches) != true && host.email?.let(HOST_EMAIL::matches) != true) return CollectionState.NO_HOST_URL
        if (isMirror(providers) && owner.sourceUrl?.let { SOURCE_URL.containsMatchIn(it) } != true) return CollectionState.NO_SOURCE_URL
        return null
    }

    /**
     * Whether a Collection of [providers] is a Portolan mirror, one host and no producer of the host's
     * name, as canonical.mjs `isMirror` says. Names compare after a JavaScript `trim()` with ASCII letters
     * case folded, as the board compares them (firmware `js::same_provider_name`). The trim set is the
     * explicit ECMAScript one of [isJsSpace], never Kotlin `String.trim()`, which also drops U+001C to
     * U+001F and keeps U+FEFF. Letters past ASCII must match
     * exactly, where JavaScript `toLowerCase()` would also fold them, so such a pair is a mirror here and
     * on the board and not in the script.
     */
    fun isMirror(providers: List<StacProvider>): Boolean {
        val host = providers.filter { it.has(ThingOwner.HOST) }.singleOrNull() ?: return false
        return providers.none { it.has(ThingOwner.PRODUCER) && sameName(it.name, host.name) }
    }

    /**
     * The Collection of the Thing the [footer] names, from its board [template] as the template file's
     * JSON, the owner config [owner] and the upload [ledger], or null when [refusal] gives a reason.
     *
     * A blank owner title or description, empty or only the spaces JavaScript `trim()` drops, gives the
     * template title and the sentence of canonical.mjs `descriptionOf`. Providers keep the owner's order
     * with the one host moved last. Columns are the template's, in its order, each with the owner's
     * [ColumnLabel] merged over it key by key. `opensensor:primary` is the owner's, else the template's,
     * else left out. `opensensor:scales` holds the template's scales overlaid by the owner's, only the
     * ids a column names, and is left out when no column names one. A mirror links its source with `via`,
     * and one `child` link names the year Catalog of each UTC year from the ledger start through its end.
     * Throws [IllegalArgumentException] when [template] lacks a part the Collection copies.
     *
     * Also null where the board's `check_all` refuses inputs that page 11 does not report, so the
     * phone never shows a Collection the board would not write. A title or description that is
     * not blank yet holds a control character, a storage the board cannot describe (`storage_fits`), a
     * display hint for a column the template lacks, a scale a column names that neither the owner nor the
     * template gives, or a primary that is no template column. Firmware `os_stac_collection.cpp`.
     */
    fun build(template: JsonObject, footer: CollectionFooter, owner: ThingOwner, ledger: CollectionLedger): JsonObject? {
        if (refusal(owner) != null) return null
        if (!fits(template, owner)) return null
        val data = requireNotNull((template["item_assets"] as? JsonObject)?.get("data") as? JsonObject) { "template has no item_assets.data" }
        val columns = requireNotNull(data["table:columns"] as? JsonArray) { "template has no table:columns" }.map { column ->
            val c = requireNotNull(column as? JsonObject) { "a template column is not an object" }
            val label = (c["name"] as? JsonPrimitive)?.content?.let { owner.columns[it] }
            label?.let { JsonObject(c + it.json()) } ?: c
        }
        // The owner's primary wins over the template's. Only the scales a column names are published,
        // the template's overlaid by the owner's, and the key is left out when no column names one.
        val primary = (owner.primary ?: template.text(PRIMARY))?.takeIf { it.isNotEmpty() }
        val used = columns.mapNotNull { (it[SCALE] as? JsonPrimitive)?.content }.toSet()
        val known = (template[SCALES] as? JsonObject).orEmpty() + owner.scales.orEmpty()
        val dictionary = requireNotNull(
            (template["links"] as? JsonArray)?.firstOrNull { link ->
                link is JsonObject && link.text("rel") == DESCRIBED_BY && link.text("type") == TEXT_TYPE
            },
        ) { "template has no describedby text/plain link" }
        val templateTitle = requireNotNull(template.text("title")?.takeIf { it.isNotEmpty() }) { "template has no title" }
        val interval = template.part("opensensor:sample_interval_s")
        val providers = owner.providers.filterNot { it.has(ThingOwner.HOST) } + owner.providers.filter { it.has(ThingOwner.HOST) }
        val storage = owner.storage
        return buildJsonObject {
            put("type", "Collection")
            put("stac_version", STAC_VERSION)
            putJsonArray("stac_extensions") {
                extensions(footer.version).filter {
                    (it != CollectionStorage.EXTENSION || storage.upload != null) && (it != CONTACTS_EXTENSION || owner.contacts != null)
                }.forEach { add(JsonPrimitive(it)) }
            }
            put("id", footer.thingId)
            put("title", owner.title?.takeUnless(::isJsBlank) ?: templateTitle)
            put("description", owner.description?.takeUnless(::isJsBlank) ?: description(footer.mobility, templateTitle, interval))
            put("license", LICENSE)
            put("keywords", template.part("keywords"))
            put("instruments", template.part("instruments"))
            put("providers", JsonArray(providers.map { it.json() }))
            owner.contacts?.let { put("contacts", it) }
            put("updated", ledger.end)
            putJsonObject("extent") {
                // Kotlin doubles, whose text (1.0E-5, 1.0) need not be the text firmware `real_value`
                // writes. Equal as JSON values under CanonicalJson, which is all the phone compares today,
                // but it matters if the phone ever writes these bytes itself.
                putJsonObject("spatial") { putJsonArray("bbox") { addJsonArray { ledger.bbox.forEach { add(JsonPrimitive(it)) } } } }
                putJsonObject("temporal") {
                    putJsonArray("interval") {
                        addJsonArray {
                            add(JsonPrimitive(ledger.start))
                            add(JsonNull)
                        }
                    }
                }
            }
            put("opensensor:sample_interval_s", interval)
            put("opensensor:mobility", footer.mobility.wire)
            if (footer.mobility == OpenSensorFooter.Mobility.FIXED) footer.placement?.let { put(FileItems.PLACEMENT, it.wire) }
            primary?.let { put(PRIMARY, it) }
            put("partition:scheme", "hive")
            put("partition:strategy", "temporal")
            putJsonArray("partition:keys") {
                PARTITION_KEYS.forEach { key ->
                    addJsonObject {
                        put("name", key)
                        put("type", "int32")
                        put("description", "UTC $key of the file window, zero padded on disk")
                    }
                }
            }
            put("partition:glob", "${storage.globScheme}://${storage.location}/thing=${footer.thingId}/year=*/month=*/day=*/*.parquet")
            storage.upload?.let { upload -> putJsonObject("storage:schemes") { put("upload", upload) } }
            if (used.isNotEmpty()) put(SCALES, JsonObject(known.filterKeys { it in used }))
            putJsonObject("assets") { put("thumbnail", THUMBNAIL) }
            putJsonObject("item_assets") { put("data", JsonObject(data + ("table:columns" to JsonArray(columns)))) }
            putJsonArray("links") {
                link("root", CATALOG_HREF, JSON_TYPE)
                link("parent", CATALOG_HREF, JSON_TYPE)
                link(DESCRIBED_BY, "./README.md", MARKDOWN_TYPE, "README")
                link("agents", "./AGENTS.md", MARKDOWN_TYPE, "Guide for AI agents")
                add(dictionary)
                link(DESCRIBED_BY, footer.templateHref, JSON_TYPE, "Board template") { put("file:checksum", FileChecksum.multihash(footer.templateSha256)) }
                if (isMirror(providers)) link("via", checkNotNull(owner.sourceUrl), HTML_TYPE, "Thing source")
                link("license", LICENSE_HREF, HTML_TYPE, "CC BY 4.0")
                for (year in ledger.start.year()..ledger.end.year()) {
                    link("child", "./year=$year/catalog.json", JSON_TYPE, "Files of $year")
                }
            }
        }
    }

    /** Firmware `check_all` past the page 11 checks, see [build]. */
    private fun fits(template: JsonObject, owner: ThingOwner): Boolean {
        fun control(text: String?) = text != null && !isJsBlank(text) && text.any { it < ' ' || it == '\u007f' }
        if (control(owner.title) || control(owner.description)) return false
        if (!storageFits(owner.storage)) return false
        val columns = (((template["item_assets"] as? JsonObject)?.get("data") as? JsonObject)?.get("table:columns") as? JsonArray)
            ?.mapNotNull { it as? JsonObject } ?: return true
        val names = columns.mapNotNull { it.text("name") }.toSet()
        if (owner.columns.keys.any { it !in names }) return false
        val known = (template[SCALES] as? JsonObject).orEmpty().keys + owner.scales.orEmpty().keys
        val named = columns.mapNotNull { column ->
            val hint = column.text("name")?.let { owner.columns[it] }?.hints?.get(SCALE) as? JsonPrimitive
            hint?.content ?: column.text(SCALE)
        }
        if (named.any { it !in known }) return false
        val primary = (owner.primary ?: template.text(PRIMARY))?.takeIf { it.isNotEmpty() }
        return primary == null || primary in names
    }

    /**
     * Firmware `storage_fits` and the prefix rules of `check_all`. The location is printable ASCII with
     * no slash at either end, the glob scheme is s3, gs or az, a gs glob has no `storage:schemes`, an
     * Azure scheme names the glob container and a valid account, and an S3 scheme names the glob bucket,
     * with a region on AWS and an endpoint of no path on a custom S3 host.
     */
    private fun storageFits(storage: CollectionStorage): Boolean {
        val location = storage.location
        if (location.isEmpty() || location.encodeToByteArray().size > MAX_PREFIX_BYTES) return false
        if (location.any { it <= ' ' || it >= '\u007f' } || location.startsWith('/') || location.endsWith('/')) return false
        val upload = storage.upload
        fun member(key: String) = (upload?.get(key) as? JsonPrimitive)?.takeIf { it.isString }?.content.orEmpty()
        val bucket = location.substringBefore('/')
        return when (storage.globScheme) {
            "gs" -> upload == null
            "az" -> {
                val account = member("account")
                member("platform").isNotEmpty() && member("type") == "ms-azure" && member("container") == bucket &&
                    account.length in 3..24 && account.all { it in 'a'..'z' || it in '0'..'9' }
            }
            "s3" -> member("platform").isNotEmpty() && member("bucket") == bucket && when (member("type")) {
                "aws-s3" -> member("region").isNotEmpty()
                "custom-s3" -> ENDPOINT.matches(member("platform"))
                else -> false
            }
            else -> false
        }
    }

    /** canonical.mjs `descriptionOf` when the owner gives no description. */
    private fun description(mobility: OpenSensorFooter.Mobility, templateTitle: String, interval: JsonElement): String {
        val seconds = requireNotNull((interval as? JsonPrimitive)?.takeIf { !it.isString }?.content?.takeIf(PLAIN_NUMBER::matches)) {
            "template sample interval is not a number JavaScript prints as written"
        }
        return "A ${mobility.wire} Thing, $templateTitle. Each Item is one Parquet file of $seconds second samples."
    }

    /** The UTC year of an RFC 3339 UTC text, its first four digits. */
    private fun String.year(): Int = substring(0, 4).toInt()

    private fun StacProvider.has(role: String) = roles?.contains(role) == true

    /** JavaScript `String.prototype.trim()` leaves nothing, so canonical.mjs `text?.trim()` is falsy. */
    internal fun isJsBlank(text: String): Boolean = text.all(::isJsSpace)

    /**
     * ECMAScript WhiteSpace and LineTerminator, what `trim()` drops. Unicode Zs plus TAB, VT, FF, ZWNBSP,
     * LF, CR, LS and PS, as firmware `js::is_space` lists them. U+180E has been Cf since Unicode 6.3, so it is
     * no space. Every one is in the BMP, so a UTF-16 unit is enough.
     */
    private fun isJsSpace(c: Char): Boolean = when (c) {
        '\u0009', '\u000A', '\u000B', '\u000C', '\u000D', '\u0020', '\u00A0', '\u1680',
        '\u2028', '\u2029', '\u202F', '\u205F', '\u3000', '\uFEFF',
        -> true
        else -> c in '\u2000'..'\u200A'
    }

    /** Names trimmed as JavaScript trims and ASCII letters case folded, firmware `js::same_provider_name`. */
    private fun sameName(a: String, b: String): Boolean {
        val x = a.trimJs()
        val y = b.trimJs()
        return x.length == y.length && x.indices.all { x[it].asciiLower() == y[it].asciiLower() }
    }

    private fun String.trimJs(): String = dropWhile(::isJsSpace).dropLastWhile(::isJsSpace)

    private fun Char.asciiLower(): Char = if (this in 'A'..'Z') this + ('a' - 'A') else this

    private fun JsonObject.part(key: String): JsonElement = requireNotNull(this[key]) { "template has no $key" }

    private fun JsonObject.text(key: String): String? = (this[key] as? JsonPrimitive)?.takeIf { it.isString }?.content

    private fun kotlinx.serialization.json.JsonArrayBuilder.link(
        rel: String,
        href: String,
        type: String,
        title: String? = null,
        more: kotlinx.serialization.json.JsonObjectBuilder.() -> Unit = {},
    ) = addJsonObject {
        put("rel", rel)
        put("href", href)
        put("type", type)
        title?.let { put("title", it) }
        more()
    }
}

/** RFC 3339 UTC datetimes with `Z`, as canonical.mjs `microsOf` reads them, to int64 microseconds. */
internal object Rfc3339 {
    private val FORM = Regex("""^([0-9]{4})-([0-9]{2})-([0-9]{2})T([0-9]{2}):([0-9]{2}):([0-9]{2})(?:\.([0-9]{1,6}))?Z$""")

    /** Microseconds since the epoch, or null when [text] is not of that form or names no real time. */
    fun micros(text: String): Long? {
        val g = FORM.matchEntire(text)?.groupValues ?: return null
        val (y, mo, d) = Triple(g[1].toInt(), g[2].toInt(), g[3].toInt())
        val (h, mi, s) = Triple(g[4].toInt(), g[5].toInt(), g[6].toInt())
        if (mo !in 1..12 || d < 1 || d > daysIn(y, mo) || h > 23 || mi > 59 || s > 59) return null
        val seconds = daysFromCivil(y, mo, d) * 86_400L + h * 3600L + mi * 60L + s
        return seconds * 1_000_000L + g[7].padEnd(6, '0').toLong()
    }

    private fun daysIn(y: Int, m: Int): Int = when (m) {
        2 -> if (y % 4 == 0 && (y % 100 != 0 || y % 400 == 0)) 29 else 28
        4, 6, 9, 11 -> 30
        else -> 31
    }

    /** Days since 1970-01-01 of a proleptic Gregorian date. */
    private fun daysFromCivil(year: Int, month: Int, day: Int): Long {
        val y = (if (month <= 2) year - 1 else year).toLong()
        val era = y.floorDiv(400L)
        val yoe = y - era * 400
        val mp = (month + 9) % 12
        val doy = (153 * mp + 2) / 5 + day - 1
        val doe = yoe * 365 + yoe / 4 - yoe / 100 + doy
        return era * 146_097 + doe - 719_468
    }
}
