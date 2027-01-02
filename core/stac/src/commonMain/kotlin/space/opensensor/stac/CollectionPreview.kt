package space.opensensor.stac

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import kotlinx.serialization.json.putJsonObject
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.protocol.CollectionState

/**
 * What the board will publish as `thing=<uuid>/collection.json` for an owner config (#266), as far as
 * the phone knows it from the owner site and the committed upload target alone. The Cloud upload card
 * shows it, so the owner sees the Collection before the board uploads it. No network, no file read.
 *
 * The board fills the rest of its Collection from its template bytes, the newest file footer and its
 * upload ledger, which the card does not hold. [Ready.json] therefore holds only the members those
 * three do not decide, each exactly as [ThingCollections.build] writes it, and leaves out the others
 * ([LEFT_OUT]). The upload target holds only whether a key is set, never a key, so no secret can
 * reach a preview.
 */
sealed interface CollectionPreview {
    /** The board publishes no Collection, for the page 11 `collection` [reason] ([ThingCollections.refusal]). */
    data class Refused(val reason: CollectionState) : CollectionPreview

    /**
     * Page 11 would say `ok`, yet the board's Collection writer refuses the owner values
     * ([ThingCollections.build] is null). That is a title or description with a control character, or
     * a storage the board cannot describe.
     */
    data object NotWritten : CollectionPreview

    /**
     * The board publishes a Collection. [title] is the owner's, null when the board takes its template
     * title. [producer] is the provider with the producer role, [host] the one host, [mirrorOf] the
     * source page of a Portolan mirror, null when the Collection is no mirror. [location] is where the
     * files go, `<scheme>://<bucket or container>[/<prefix>]/`. [json] is the part of the Collection
     * described above, in the board's member order.
     */
    data class Ready(
        val title: String?,
        val producer: StacProvider?,
        val host: StacProvider,
        val mirrorOf: String?,
        val location: String,
        val license: String,
        val json: JsonObject,
    ) : CollectionPreview {
        /** [json] as indented text, for the owner to read or copy, encoded once on first use. */
        val text: String by lazy { PRETTY.encodeToString(JsonObject.serializer(), json) }
    }

    companion object {
        /**
         * The members of a Collection the owner config does not decide. The board takes them from its
         * template (`keywords`, `instruments`, the sample interval, the columns, the scales and the
         * primary column), from its upload ledger (`updated`, `extent`) or both, and the placement from
         * the footer of its newest file.
         */
        val LEFT_OUT: Set<String> = setOf(
            "keywords",
            "instruments",
            "updated",
            "extent",
            "opensensor:sample_interval_s",
            FileItems.PLACEMENT,
            ThingCollections.PRIMARY,
            ThingCollections.SCALES,
            "item_assets",
        )

        /**
         * The preview of the Collection the board writes for [owner]. [thingId] is the `INFO` Thing id
         * and [mobility] the page 1 `thing.mobility`, either null when the board did not report it, and
         * then `id`, `partition:glob` or `opensensor:mobility` is left out. A blank owner title or
         * description is left out too, since the board then takes its template's.
         *
         * The owner's column labels, primary and scales are dropped, as no board key holds them yet
         * ([ThingOwner]). The Collection is built by [ThingCollections.build] over stand ins for the
         * template, the footer and the ledger, and every member a stand in decides is removed, so none
         * reaches the result.
         */
        fun of(owner: ThingOwner, thingId: String?, mobility: OpenSensorFooter.Mobility?): CollectionPreview {
            ThingCollections.refusal(owner)?.let { return Refused(it) }
            val bare = owner.copy(columns = emptyMap(), primary = null, scales = null)
            val id = thingId?.takeIf { THING_UUID.matches(it) }
            val footer = checkNotNull(
                CollectionFooter.of(
                    OpenSensorFooter(
                        version = STAND_IN_VERSION,
                        templateSha256 = STAND_IN_SHA256,
                        templateHref = STAND_IN_HREF,
                        thingId = id ?: STAND_IN_THING,
                        mobility = mobility ?: OpenSensorFooter.Mobility.FIXED,
                    ),
                ),
            )
            val built = ThingCollections.build(STAND_IN_TEMPLATE, footer, bare, STAND_IN_LEDGER) ?: return NotWritten
            val json = JsonObject(
                built.filter { (key, _) ->
                    key !in LEFT_OUT &&
                        ((key != "id" && key != "partition:glob") || id != null) &&
                        (key != "opensensor:mobility" || mobility != null) &&
                        (key != "title" || owner.title?.let(ThingCollections::isJsBlank) == false) &&
                        (key != "description" || owner.description?.let(ThingCollections::isJsBlank) == false)
                }.mapValues { (key, value) -> if (key == "links") ownerLinks(value as JsonArray) else value },
            )
            val providers = bare.providers
            val host = providers.single { it.roles?.contains(ThingOwner.HOST) == true }
            val storage = bare.storage
            return Ready(
                title = owner.title?.takeUnless(ThingCollections::isJsBlank),
                producer = providers.firstOrNull { it.roles?.contains(ThingOwner.PRODUCER) == true },
                host = host,
                mirrorOf = owner.sourceUrl?.takeIf { ThingCollections.isMirror(providers) },
                location = "${storage.globScheme}://${storage.location}/",
                license = ThingCollections.LICENSE,
                json = json,
            )
        }

        /**
         * The links the owner config decides, root, parent, README, AGENTS, the `via` of a mirror and the
         * license. The dictionary and template links and the year `child` links come from the stand ins.
         */
        private fun ownerLinks(links: JsonArray): JsonArray = JsonArray(
            links.filter { link ->
                val o = link as JsonObject
                val rel = (o["rel"] as? JsonPrimitive)?.content
                val href = (o["href"] as? JsonPrimitive)?.content
                // By relation and href, so an owner link that happens to name a stand in href stays.
                rel != "child" && !(rel == "describedby" && (href == STAND_IN_HREF || href == STAND_IN_DICTIONARY))
            },
        )

        private val PRETTY = Json { prettyPrint = true }

        private val THING_UUID = Regex("^[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}$")

        /**
         * The version in the schema and profile URLs of a preview. The newest file decides it, which the
         * card does not hold, and the rest of a preview is the same in every 0.2 version.
         */
        private const val STAND_IN_VERSION = "0.2.0"
        private const val STAND_IN_THING = "00000000-0000-4000-8000-000000000000"
        private const val STAND_IN_SHA256 = "0000000000000000000000000000000000000000000000000000000000000000"
        private const val STAND_IN_HREF = "https://stand-in.invalid/template.json"
        private const val STAND_IN_DICTIONARY = "https://stand-in.invalid/dictionary.txt"
        private val STAND_IN_LEDGER = CollectionLedger("2000-01-01T00:00:00Z", "2000-01-01T00:00:00Z", listOf(0.0, 0.0, 0.0, 0.0))

        /** A template with every part [ThingCollections.build] copies and no column. */
        private val STAND_IN_TEMPLATE: JsonObject = buildJsonObject {
            put("title", "stand in")
            putJsonArray("keywords") {}
            putJsonArray("instruments") {}
            put("opensensor:sample_interval_s", 10)
            putJsonObject("item_assets") { putJsonObject("data") { putJsonArray("table:columns") {} } }
            putJsonArray("links") {
                add(
                    buildJsonObject {
                        put("rel", "describedby")
                        put("href", STAND_IN_DICTIONARY)
                        put("type", "text/plain")
                    },
                )
            }
        }
    }
}
