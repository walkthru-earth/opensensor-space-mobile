package space.opensensor.stac

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.buildJsonObject
import kotlinx.serialization.json.put
import kotlinx.serialization.json.putJsonArray
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.model.DisplayGroup
import space.opensensor.model.ThingSite
import space.opensensor.stac.ProfileRules.isI18n
import space.opensensor.stac.ProfileRules.isId
import space.opensensor.stac.ProfileRules.isNumber
import space.opensensor.stac.ProfileRules.isScale
import space.opensensor.stac.ProfileRules.isText

/**
 * One STAC provider of a Thing Collection, with the four fields STAC 1.1.0 defines and the [email] the
 * profile lets a host give instead of a [url] (stac-opensensor dbcc4a41 `profile.json`). A null
 * [roles], [url], [description] or [email] is left out, so a provider is copied as the owner gave it.
 * It throws [IllegalArgumentException] for a value STAC refuses, an empty [name], a role outside
 * [ROLES] or a [url] that is not an IRI.
 */
data class StacProvider(
    val name: String,
    val roles: List<String>? = null,
    val url: String? = null,
    val description: String? = null,
    val email: String? = null,
) {
    init {
        require(name.isNotEmpty()) { "a provider has an empty name" }
        require(roles.orEmpty().all { it in ROLES }) { "a provider has a role STAC does not define" }
        require(url == null || isUrl(url)) { "a provider url is not an IRI" }
    }

    fun json(): JsonObject = buildJsonObject {
        put("name", name)
        description?.let { put("description", it) }
        // As firmware `write_provider`, an empty list is left out like no list.
        roles?.takeIf { it.isNotEmpty() }?.let { putJsonArray("roles") { it.forEach { role -> add(JsonPrimitive(role)) } } }
        url?.let { put("url", it) }
        email?.let { put("email", it) }
    }

    companion object {
        /** The keys a provider may have. [ThingOwner.parse] refuses any other, so none is dropped. */
        val KEYS = setOf("name", "description", "roles", "url", "email")

        /** The provider roles STAC 1.1.0 defines. */
        val ROLES = setOf("producer", "licensor", "processor", "host")

        /** True when [url] is an IRI, the format STAC gives a provider url. */
        fun isUrl(url: String): Boolean = ProfileRules.isIri(url)
    }
}

/**
 * The display hints the owner adds to or replaces in one template column, key by key, as the profile
 * lets an owner do. [hints] holds only keys in [KEYS], each of the type the profile gives it. A group is
 * one the pinned profile lists ([DisplayGroup.isKnown]), so the phone never writes a group it cannot read.
 */
data class ColumnLabel(val hints: JsonObject) {
    constructor(title: String? = null, scale: String? = null) : this(
        buildJsonObject {
            title?.let { put("title", it) }
            scale?.let { put(ThingCollections.SCALE, it) }
        },
    )

    init {
        hints.forEach { (key, value) ->
            val ok = when (key) {
                "title", "description" -> value.isText()
                GROUP -> value.isText() && DisplayGroup((value as JsonPrimitive).content).isKnown
                ThingCollections.SCALE -> value.isId()
                DECIMALS -> value.isNumber() && decimalsOf((value as JsonPrimitive).content) != null
                TITLE_I18N, DESCRIPTION_I18N -> value.isI18n()
                else -> throw IllegalArgumentException("a column adds $key, which is not a display hint")
            }
            require(ok) { "the display hint $key has a value of another type" }
        }
    }

    fun json(): JsonObject = hints

    companion object {
        const val DECIMALS = "opensensor:decimals"
        const val GROUP = "opensensor:group"
        const val TITLE_I18N = "opensensor:title_i18n"
        const val DESCRIPTION_I18N = "opensensor:description_i18n"

        private val JSON_NUMBER = Regex("""-?(\d+)(?:\.(\d+))?(?:[eE]([+-]?\d+))?""")

        /**
         * The decimals a JSON number gives, when it is an integer from 0 to 9 however it is spelled, as
         * `1`, `1.0`, `1e0` or `0.5e1`. It reads the digits, not a Double, so `1.0000000000000001` is
         * not rounded to 1. [number] is a JSON number. Anything else is null.
         */
        private fun decimalsOf(number: String): Int? {
            val (whole, fraction, exponent) = JSON_NUMBER.matchEntire(number)?.destructured ?: return null
            val digits = whole + fraction
            if (digits.all { it == '0' }) return 0
            if (number.startsWith('-')) return null
            val shift = if (exponent.isEmpty()) 0L else exponent.toLongOrNull() ?: return null
            val point = whole.length + shift
            if (point < 0 || point > digits.length) return null
            if (digits.drop(point.toInt()).any { it != '0' }) return null
            return digits.take(point.toInt()).trimStart('0').ifEmpty { "0" }.takeIf { it.length == 1 }?.toInt()
        }
    }
}

/**
 * The pinned profile's rules for what an owner writes, from stac-opensensor `schema.json`. The phone
 * checks them before it copies a value into a Collection, so it never publishes one the profile refuses.
 */
private object ProfileRules {
    /** The profile's `id`, which a scale id must be. */
    private val ID = Regex("""[a-z0-9][a-z0-9._-]*""")

    /** The profile's language code, the key of an i18n map. */
    private val LANGUAGE = Regex("""[a-z]{2,3}(-[A-Za-z0-9]+)*""")

    /** The profile's ISO 8601 duration, the period of a scale. */
    private val PERIOD = Regex("""^P(?!$)([0-9]+Y)?([0-9]+M)?([0-9]+W)?([0-9]+D)?(T(?=[0-9])([0-9]+H)?([0-9]+M)?([0-9]+S)?)?$""")

    /** An absolute URI, a scheme then RFC 3986 characters, where each `%` starts two hex digits. */
    private val URI = Regex("""[A-Za-z][A-Za-z0-9+.-]*:(?:[A-Za-z0-9\-._~!$&'()*+,;=:/?#\[\]@]|%[0-9A-Fa-f]{2})+""")

    /** A number as JSON spells it, so `NaN`, `0x10` or `01` is not one. */
    private val JSON_NUMBER = Regex("""-?(?:0|[1-9][0-9]*)(?:\.[0-9]+)?(?:[eE][+-]?[0-9]+)?""")

    private val COLOR_HINT = Regex("""[0-9A-F]{6}""")
    private val SCALE_KEYS = setOf("source", "unit", "period", "guideline", "steps")
    private val STEP_KEYS = setOf("upper", "label", "color_hint")

    /** A nonempty string. The profile gives every text hint `minLength` 1, so an empty one would replace the template's. */
    fun JsonElement.isText() = this is JsonPrimitive && isString && content.isNotEmpty()

    fun JsonElement.isId() = isText() && ID.matches((this as JsonPrimitive).content)

    /** A map from language code to text, with at least one entry. */
    fun JsonElement.isI18n() = this is JsonObject && isNotEmpty() && all { (language, text) -> LANGUAGE.matches(language) && text.isText() }

    /** A scale as the profile defines it, with a source, a period and at least one step. */
    fun JsonElement.isScale(): Boolean {
        if (this !is JsonObject || !SCALE_KEYS.containsAll(keys)) return false
        val steps = this["steps"] as? JsonArray ?: return false
        return this["source"].let { it != null && it.isText() && URI.matches((it as JsonPrimitive).content) } &&
            this["period"].let { it != null && it.isText() && PERIOD.matches((it as JsonPrimitive).content) } &&
            this["unit"].let { it == null || (it is JsonPrimitive && it.isString) } &&
            this["guideline"].let { it == null || it.isNumber() } &&
            steps.isNotEmpty() && steps.all { it.isStep() }
    }

    private fun JsonElement.isStep(): Boolean {
        if (this !is JsonObject || !STEP_KEYS.containsAll(keys)) return false
        val upper = this["upper"] ?: return false
        val label = this["label"] ?: return false
        return (upper == JsonNull || upper.isNumber()) &&
            (label.isText() || label.isI18n()) &&
            this["color_hint"].let { it == null || (it.isText() && COLOR_HINT.matches((it as JsonPrimitive).content)) }
    }

    fun JsonElement.isNumber() = this is JsonPrimitive && !isString && JSON_NUMBER.matches(content)

    /**
     * An IRI, a [URI] that may also hold the RFC 3987 characters beyond ASCII after its scheme. Each
     * of those reads as `~`, which a URI allows after the scheme and never in it.
     */
    fun isIri(text: String): Boolean {
        val ascii = StringBuilder(text.length)
        var i = 0
        while (i < text.length) {
            val c = text[i]
            when {
                c.code < 0x80 -> ascii.append(c)
                c in '\u00A0'..'\uD7FF' || c in '\uF900'..'\uFDCF' || c in '\uFDF0'..'\uFFEF' -> ascii.append('~')
                c.isHighSurrogate() && i + 1 < text.length && text[i + 1].isLowSurrogate() -> ascii.append('~').also { i++ }
                else -> return false
            }
            i++
        }
        return URI.matches(ascii)
    }
}

/**
 * The owner config of one Thing, the `owner` input of `buildCollection` in stac-opensensor
 * `scripts/canonical.mjs` and the shape of `fixtures/thing=<uuid>/owner.json` at commit
 * dbcc4a41050c13460b0f7c129f6e66f6e74c52be. Everything in a Thing Collection that is not fixed by the
 * profile, its template, its footer or its upload ledger comes from here.
 *
 * [title], [description] and the producer in [providers] come from the owner site the board keeps
 * (firmware #148), which the phone reads and edits as [ThingSite]. [storage], the host in [providers]
 * and [sourceUrl] come from the board's upload target (`up.` keys, firmware #144), which `owner.json`
 * gives as `target`, `providers` and `source_url`. [of] maps both, so the site and the target stay the
 * one record of what the owner typed. [columns], [primary], [scales] and [contacts] are the owner's
 * display hints, which no board key holds yet. A null or blank [title] or [description] gives the
 * template's ([ThingCollections.build]). [providers] are copied as given, with the host moved last.
 * [primary] wins over the template's. [scales] overlay the template's, and only the ids a column names
 * are listed. [contacts] adds the Contacts extension when it is not null, even empty. [sourceUrl] is
 * the `via` link of a mirror and is not published otherwise.
 */
data class ThingOwner(
    val title: String?,
    val description: String?,
    val providers: List<StacProvider>,
    val storage: CollectionStorage,
    val columns: Map<String, ColumnLabel> = emptyMap(),
    val primary: String? = null,
    val scales: JsonObject? = null,
    val contacts: JsonArray? = null,
    val sourceUrl: String? = null,
) {
    companion object {
        const val PRODUCER = "producer"
        const val LICENSOR = "licensor"
        const val HOST = "host"

        /**
         * The owner config the board builds its Collection from, for the owner [site] and the committed
         * upload [target] it reported (firmware `os_logger_upload_render.cpp` and `ble-sync-protocol.md`,
         * "Providers and mirrors"). Null when [CollectionStorage.of] names no storage for [target].
         *
         * `owner.provider` is the producer and licensor, with `owner.url` as its link, left out when it is
         * not an IRI. When `up.host_name` is empty the owner also hosts the bucket and gets the `host`
         * role, otherwise `up.host_name` with `up.host_url` is a second provider, the host. `up.source_url`
         * is the `via` link of a mirror. An empty site or target value is left out. A site with no
         * provider lists no producer, so [ThingCollections.refusal] gives
         * [space.opensensor.data.protocol.CollectionState.NO_PROVIDER], as page 11 does.
         * `thing.deployment_id` stays in the file footers, a Collection never names it.
         */
        fun of(site: ThingSite, target: UploadTarget): ThingOwner? {
            val storage = CollectionStorage.of(target) ?: return null
            val hostName = target.hostName.orNull()
            val url = site.url.orNull()?.takeIf(StacProvider::isUrl)
            val producer = site.provider.orNull()?.let {
                StacProvider(it, if (hostName == null) listOf(PRODUCER, LICENSOR, HOST) else listOf(PRODUCER, LICENSOR), url)
            }
            val host = hostName?.let { StacProvider(it, listOf(HOST), target.hostUrl.orNull()?.takeIf(StacProvider::isUrl)) }
            return ThingOwner(
                title = site.title.orNull(),
                description = site.description.orNull(),
                providers = listOfNotNull(producer, host),
                storage = storage,
                sourceUrl = target.sourceUrl.orNull(),
            )
        }

        /**
         * The owner config [json] in the shape of `owner.json`, published at [storage], what its `target`
         * gives through the board's upload target ([CollectionStorage.of]). Throws
         * [IllegalArgumentException] when it is not one, including a `providers`, `columns`, `primary`,
         * `scales`, `contacts`, `source_url` or `roles` of another JSON type, a provider STAC refuses, a
         * column key that is not a display hint, an empty `primary` or a scale the profile refuses. A
         * member that is missing or JSON null counts as not given.
         */
        fun parse(json: String, storage: CollectionStorage): ThingOwner {
            val root = Json.parseToJsonElement(json) as? JsonObject ?: throw IllegalArgumentException("owner config is not an object")
            val providers = root.member<JsonArray>("providers", "an array").orEmpty().map { p ->
                val o = p as? JsonObject ?: throw IllegalArgumentException("a provider is not an object")
                require(o.keys.all { it in StacProvider.KEYS }) { "a provider has a key STAC does not define" }
                StacProvider(
                    name = requireNotNull(o.string("name")) { "a provider has no name" },
                    roles = o.member<JsonArray>("roles", "an array")
                        ?.map { requireNotNull((it as? JsonPrimitive)?.takeIf { r -> r.isString }?.content) { "a role is not a string" } },
                    url = o.string("url"),
                    description = o.string("description"),
                    email = o.string("email"),
                )
            }
            val columns = root.member<JsonObject>("columns", "an object").orEmpty().mapValues { (name, c) ->
                val o = c as? JsonObject ?: throw IllegalArgumentException("column $name is not an object")
                ColumnLabel(JsonObject(o.filterValues { it != JsonNull }))
            }
            return ThingOwner(
                title = root.string("title"),
                description = root.string("description"),
                providers = providers,
                storage = storage,
                columns = columns,
                primary = root.string("primary")?.also { require(it.isNotEmpty()) { "primary is empty" } },
                scales = root.member<JsonObject>("scales", "an object")?.also { scales ->
                    scales.forEach { (id, scale) ->
                        require(JsonPrimitive(id).isId() && scale.isScale()) { "scale $id is not one the profile allows" }
                    }
                },
                contacts = root.member<JsonArray>("contacts", "an array"),
                sourceUrl = root.string("source_url"),
            )
        }

        private fun String?.orNull(): String? = this?.takeIf { it.isNotEmpty() }

        /** The member [key] as a [T], null when it is missing or JSON null. Throws when it is another type. */
        private inline fun <reified T : JsonElement> JsonObject.member(key: String, kind: String): T? = when (val v = this[key]) {
            null, JsonNull -> null
            is T -> v
            else -> throw IllegalArgumentException("$key is not $kind")
        }

        private fun JsonObject.string(key: String): String? = when (val v: JsonElement? = this[key]) {
            null, JsonNull -> null
            is JsonPrimitive -> v.takeIf { it.isString }?.content ?: throw IllegalArgumentException("$key is not a string")
            else -> throw IllegalArgumentException("$key is not a string")
        }
    }
}
