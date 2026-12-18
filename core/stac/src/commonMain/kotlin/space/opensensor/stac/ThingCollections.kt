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
) {
    companion object {
        /**
         * The Collection fields of a parsed [footer], or null when the footer has no Thing id, mobility,
         * `template.href` or SHA-256 hex template hash. The href is the footer's own
         * [OpenSensorFooter.templateHref], so the Collection links the template the files name.
         */
        fun of(footer: OpenSensorFooter): CollectionFooter? = CollectionFooter(
            thingId = footer.thingId ?: return null,
            mobility = footer.mobility ?: return null,
            templateHref = footer.templateHref ?: return null,
            templateSha256 = footer.templateSha256?.takeIf { FileChecksum.isSha256Hex(it.lowercase()) } ?: return null,
        )
    }
}

/**
 * The upload ledger of a Thing, what its Collection extent covers. [start] is the earliest
 * `start_datetime` of its uploaded Items and [bbox] the union of their boxes, west, south, east, north.
 */
data class CollectionLedger(val start: String, val bbox: List<Double>) {
    init {
        require(bbox.size == 4) { "a bbox has four numbers" }
    }

    companion object {
        /**
         * The ledger of the uploaded [items], as stac-opensensor `scripts/check-profile.mjs` computes it.
         * The earliest start is the least RFC 3339 text, which orders as time because every start is
         * UTC with a `Z`. Null when there is no Item, or an Item has no start or no bbox. A start that is
         * JSON null, a number or anything but a string counts as no start.
         */
        fun of(items: List<JsonObject>): CollectionLedger? {
            if (items.isEmpty()) return null
            val starts = items.map { ((it["properties"] as? JsonObject)?.get("start_datetime") as? JsonPrimitive)?.takeIf { p -> p.isString }?.content ?: return null }
            val boxes = items.map { item -> (item["bbox"] as? JsonArray)?.map { (it as? JsonPrimitive)?.doubleOrNull ?: return null } ?: return null }
            if (boxes.any { it.size != 4 }) return null
            return CollectionLedger(
                start = starts.min(),
                bbox = listOf(boxes.minOf { it[0] }, boxes.minOf { it[1] }, boxes.maxOf { it[2] }, boxes.maxOf { it[3] }),
            )
        }
    }
}

/**
 * The Thing Collection, `thing=<uuid>/collection.json`, in the canonical form of the stac-opensensor
 * v0.1.0 profile (main commit e9981360c2229a98d5659ef0038a3b6114953f73), as `buildCollection`
 * in its `scripts/canonical.mjs` writes it. The writer of a Thing's files writes its Collection, so the
 * board writes a board Thing's Collection and the phone checks it, and the phone writes one only for a
 * Thing it records itself. A Collection built here must equal the writer's as JSON values
 * ([CanonicalJson.difference]). Pure. It never uploads, writes or logs, and names H3 derived boxes
 * only, never a device position.
 *
 * The one part newer than v0.1.0 is where the files are, [ThingOwner.storage]. `partition:glob` and
 * `storage:schemes` follow the upload target as the board writes them (firmware decision 0006, at
 * stac-opensensor dbcc4a41), and a Collection with a storage scheme lists [CollectionStorage.EXTENSION]
 * right after the Partition extension, where the board lists it.
 */
object ThingCollections {
    const val STAC_VERSION = FileItems.STAC_VERSION
    const val LICENSE = "CC-BY-4.0"
    const val CONTACTS_EXTENSION = "https://stac-extensions.github.io/contacts/v0.1.1/schema.json"
    const val PARTITION_EXTENSION = "https://schemas.portolan-sdi.org/incubating/partition/v1.0.0/schema.json"

    /** The column key that names a scale, the scales by id, and the name of the column a client shows first. */
    const val SCALE = "opensensor:scale"
    const val SCALES = "opensensor:scales"
    const val PRIMARY = "opensensor:primary"

    /**
     * Every v0.1.0 extension a Collection can list, in the profile's order. Without contacts it leaves out
     * [CONTACTS_EXTENSION]. A storage scheme adds [CollectionStorage.EXTENSION] after the Partition extension.
     */
    val EXTENSIONS = listOf(
        "https://stac-extensions.github.io/table/v1.3.0/schema.json",
        "https://stac-extensions.github.io/cf/v1.0.0/schema.json",
        "https://stac-extensions.github.io/classification/v2.0.0/schema.json",
        "https://stac-extensions.github.io/file/v2.1.0/schema.json",
        PARTITION_EXTENSION,
        CONTACTS_EXTENSION,
        "https://walkthru-earth.github.io/stac-opensensor/v0.1.0/schema.json",
        "https://walkthru-earth.github.io/stac-opensensor/v0.1.0/profile.json",
    )

    /** The Hive keys of `thing=<uuid>/year=YYYY/month=MM/day=DD/`, in path order. */
    val PARTITION_KEYS = listOf("year", "month", "day")

    private const val LICENSE_HREF = "https://creativecommons.org/licenses/by/4.0/"
    private const val CATALOG_HREF = "../catalog.json"
    private const val JSON_TYPE = "application/json"
    private const val TEXT_TYPE = "text/plain"
    private const val DESCRIBED_BY = "describedby"

    /**
     * The Collection of the Thing the [footer] names, from its board [template] as the template file's
     * JSON, the owner config [owner] and the upload [ledger]. Columns are the template's, in its order,
     * each with the owner's [ColumnLabel] merged over it key by key. `opensensor:primary` is the owner's,
     * else the template's, else left out. `opensensor:scales` holds the template's scales overlaid by
     * the owner's, only the ids a column names, and is left out when no column names one.
     * Providers are copied as the owner gives them. Throws [IllegalArgumentException] when [template] lacks a part the Collection copies.
     */
    fun build(template: JsonObject, footer: CollectionFooter, owner: ThingOwner, ledger: CollectionLedger): JsonObject {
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
        return buildJsonObject {
            put("type", "Collection")
            put("stac_version", STAC_VERSION)
            putJsonArray("stac_extensions") {
                EXTENSIONS.filter { owner.contacts != null || it != CONTACTS_EXTENSION }.forEach {
                    add(JsonPrimitive(it))
                    if (it == PARTITION_EXTENSION && owner.storage.upload != null) add(JsonPrimitive(CollectionStorage.EXTENSION))
                }
            }
            put("id", footer.thingId)
            owner.title?.let { put("title", it) }
            owner.description?.let { put("description", it) }
            put("license", LICENSE)
            put("keywords", template.part("keywords"))
            put("instruments", template.part("instruments"))
            put("providers", JsonArray(owner.providers.map { it.json() }))
            owner.contacts?.let { put("contacts", it) }
            putJsonObject("extent") {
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
            put("opensensor:sample_interval_s", template.part("opensensor:sample_interval_s"))
            put("opensensor:mobility", footer.mobility.wire)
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
            val storage = owner.storage
            put("partition:glob", "${storage.globScheme}://${storage.location}/thing=${footer.thingId}/year=*/month=*/day=*/*.parquet")
            storage.upload?.let { upload -> putJsonObject("storage:schemes") { put("upload", upload) } }
            if (used.isNotEmpty()) put(SCALES, JsonObject(known.filterKeys { it in used }))
            putJsonObject("item_assets") { put("data", JsonObject(data + ("table:columns" to JsonArray(columns)))) }
            putJsonArray("links") {
                link("root", CATALOG_HREF, JSON_TYPE)
                link("parent", CATALOG_HREF, JSON_TYPE)
                add(dictionary)
                link(DESCRIBED_BY, footer.templateHref, JSON_TYPE, "Board template") { put("file:checksum", FileChecksum.multihash(footer.templateSha256)) }
                link("license", LICENSE_HREF, "text/html", "CC BY 4.0")
            }
        }
    }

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
