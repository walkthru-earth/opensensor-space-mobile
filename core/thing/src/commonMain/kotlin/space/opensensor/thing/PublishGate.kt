package space.opensensor.thing

import kotlinx.serialization.SerializationException
import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonElement
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.model.BoardTemplate
import space.opensensor.model.ThingId
import space.opensensor.publicfeed.H3Grid
import space.opensensor.publicfeed.platformH3Grid
import space.opensensor.stac.CanonicalJson
import space.opensensor.stac.FileItemResult
import space.opensensor.stac.FileItems
import space.opensensor.stac.ItemForm

/**
 * Whether the owner opted a Thing in to publishing, from that Thing's settings with confirmation.
 * Off for every Thing by default ([NONE]). The board's own upload to the owner's storage (firmware
 * `up.on`) follows the same rule from the Device settings Cloud upload card. Its write keys pass
 * through the phone only on their way to the board, over bonded Bluetooth, and are never kept.
 */
fun interface UploadConsent {
    fun optedIn(thing: String): Boolean

    companion object {
        /** No Thing is opted in. */
        val NONE = UploadConsent { false }
    }
}

/** Leave to carry one opted in Thing's files to the public catalog. Only [PublishGate.ticket] issues one. */
class PublishTicket internal constructor(
    val kind: KindId,
    val thing: String,
    val policy: PublishPolicy.OptInCcBy,
)

/** Who wrote the File Item of a [Publication]. */
enum class ItemWriter {
    /** The board wrote it as a sidecar beside its file. The phone carries it unchanged. */
    BOARD,

    /** The phone wrote it, for a file it recorded as its own Thing. */
    PHONE,
}

/**
 * One file cleared to upload, with [itemJson], the exact File Item text to store at [sidecarPath]
 * beside it. Only [PublishGate] makes one, so an upload that takes a [Publication] can carry no other
 * Item. For a [ItemWriter.BOARD] file [itemJson] is the board's own sidecar, never an Item the phone built.
 */
class Publication internal constructor(
    val thing: String,
    val fileName: String,
    val sidecarPath: String,
    val itemJson: String,
    val writer: ItemWriter,
)

/** What [PublishGate] says about one file. Only [Cleared] carries a [Publication]. */
sealed interface PublishCheck {
    data class Cleared(val publication: Publication) : PublishCheck

    /** The owner turned upload off for the Thing after the ticket was issued. */
    data object OptedOut : PublishCheck

    /** The file's footer names another Thing than the ticket. */
    data object OtherThing : PublishCheck

    /** The file gets no File Item for [reason], so the public catalog must not list it. */
    data class NoItem(val reason: FileItemResult.NoItem) : PublishCheck

    /** The board wrote no sidecar beside the file. */
    data object NoSidecar : PublishCheck

    /** The board's sidecar is not a JSON object. */
    data object SidecarUnreadable : PublishCheck

    /**
     * The board's sidecar lists [url] in `stac_extensions`, a stac-opensensor schema or profile other
     * than the v0.1.0 ones ([FileItems.OPENSENSOR_SCHEMA], [FileItems.OPENSENSOR_PROFILE]). The phone
     * checks only v0.1.0 Items, so it does not carry one of another version.
     */
    data class UnknownProfileVersion(val url: String) : PublishCheck

    /**
     * The board's sidecar has [count] `parent` links, more than one. A File Item has exactly one, and
     * stac-opensensor `itemFormOf` finds no form for any other count.
     */
    data class ManyParentLinks(val count: Int) : PublishCheck

    /**
     * The one `parent` link of the board's sidecar, [href], names neither [ItemForm]. Null when the
     * sidecar has no `parent` link or its `href` is not a string. The phone checks only the two forms.
     */
    data class UnknownItemParent(val href: String?) : PublishCheck

    /**
     * The board's sidecar mixes the two forms. Its `parent` names [form], but its data asset breaks that
     * form's rule: an [ItemForm.I2_CATALOG_PARENT] Item without the asset `title` or `description`, or an
     * [ItemForm.I1_COLLECTION_PARENT] Item with either. stac-opensensor `profile.json` refuses both.
     */
    data class MixedItemForm(val form: ItemForm) : PublishCheck

    /**
     * The board's sidecar is not the File Item its file, footer and template give. [at] is the first
     * path where they differ, such as `$.properties.grid:code`.
     */
    data class SidecarDiffers(val at: String) : PublishCheck

    /** The board path was given a ticket whose kind does not pull files from a board. */
    data object NotABoard : PublishCheck

    /**
     * The phone path was given a board Thing, by its kind or its footer, or any Thing that is not this
     * phone's own install. The phone never writes the Item of a board file.
     */
    data object NotThePhone : PublishCheck
}

/**
 * The one caller of [FileItems]. It issues a [PublishTicket] only for a Thing whose kind is a
 * [DataSource.Recording] source with [PublishPolicy.OptInCcBy] and whose owner opted it in
 * ([consent]). A [DataSource.PrivateRead] or [DataSource.RemoteFeed] kind, a [PublishPolicy.Never]
 * kind, an unknown kind and a Thing not opted in get none.
 *
 * The writer of a file writes its File Item (OD-2026-11-04-D), so a ticket's files take one of two
 * paths. [boardFile] is for a [DataSource.PullSync] Thing. The board wrote the Item, and the phone is
 * its transport and validator, so the phone rebuilds the Item only to check the board's sidecar and
 * clears the sidecar as the board wrote it. [phoneFile] is for a [DataSource.PhoneLog] Thing, this
 * phone's own install [phone], the one case where the Item the phone builds is the one published. It
 * refuses every board file. The gate never uploads, writes or logs.
 */
class PublishGate(
    private val kinds: ThingKinds,
    private val consent: UploadConsent = UploadConsent.NONE,
    private val phone: ThingId.PhoneInstall? = null,
) {
    /** A ticket for [thing] of [kind], or null when its data may not be published. */
    fun ticket(kind: KindId, thing: String): PublishTicket? {
        val source = kinds[kind]?.source as? DataSource.Recording ?: return null
        val policy = source.publish as? PublishPolicy.OptInCcBy ?: return null
        if (!consent.optedIn(thing)) return null
        return PublishTicket(kind, thing, policy)
    }

    /**
     * Checks the board's [sidecar], the text of the File Item the board wrote beside its file
     * [fileName], against the Item its verified bytes [reader], [footer] and [template] give, every
     * cell at the policy's `publishedRes`, in the [ItemForm] the sidecar's own `parent` link names.
     * Equal under [CanonicalJson] clears [sidecar] as it came, byte for byte. The Item the phone built
     * here is thrown away.
     *
     * The form changes only the `parent` link and the data asset title and description, never whether
     * a file gets an Item, so a [PublishCheck.NoItem] reason comes first whatever the sidecar holds.
     * Then a missing or unreadable sidecar, then the form rules of stac-opensensor dbcc4a41 in this
     * order: a stac-opensensor URL of another version ([PublishCheck.UnknownProfileVersion]), more than
     * one `parent` link ([PublishCheck.ManyParentLinks]), a `parent` of neither form or none
     * ([PublishCheck.UnknownItemParent]) and a data asset title or description that breaks the form
     * ([PublishCheck.MixedItemForm]). Any other difference from the Item of that form gives
     * [PublishCheck.SidecarDiffers].
     */
    fun boardFile(
        ticket: PublishTicket,
        fileName: String,
        reader: ByteReader,
        footer: OpenSensorFooter?,
        template: BoardTemplate,
        sidecar: String?,
        h3: H3Grid = platformH3Grid(),
    ): PublishCheck {
        if (sourceOf(ticket) !is DataSource.PullSync) return PublishCheck.NotABoard
        precheck(ticket, footer)?.let { return it }
        val board = sidecar?.let(::jsonObjectOf)
        val parents = board?.let(::parentLinks).orEmpty()
        val parent = parents.singleOrNull()?.let(::hrefOf)
        val form = if (parents.size == 1) ItemForm.ofParent(parent) else null
        // Any form gives the same NoItem reasons, so an unknown sidecar still gets the file's own reason.
        val built = when (val result = FileItems.build(fileName, reader, footer, template, ticket.policy.publishedRes, form ?: ItemForm.I1_COLLECTION_PARENT, h3)) {
            is FileItemResult.Item -> result
            is FileItemResult.NoItem -> return PublishCheck.NoItem(result)
        }
        if (sidecar == null) return PublishCheck.NoSidecar
        if (board == null) return PublishCheck.SidecarUnreadable
        otherProfileVersion(board)?.let { return PublishCheck.UnknownProfileVersion(it) }
        if (parents.size > 1) return PublishCheck.ManyParentLinks(parents.size)
        if (form == null) return PublishCheck.UnknownItemParent(parent)
        if (mixesForms(board, form)) return PublishCheck.MixedItemForm(form)
        CanonicalJson.difference(Json.parseToJsonElement(built.json), board)?.let { return PublishCheck.SidecarDiffers(it) }
        return PublishCheck.Cleared(Publication(ticket.thing, fileName, built.sidecarPath, sidecar, ItemWriter.BOARD))
    }

    /**
     * The File Item of [fileName], a file this phone recorded as its own Thing, built from its verified
     * bytes [reader], [footer] and [template] with every cell at the policy's `publishedRes`, in the
     * [ItemForm.I2_CATALOG_PARENT] form. Only a
     * [DataSource.PhoneLog] ticket for [phone] whose footer names [phone] is cleared. A board kind, a
     * board footer and a gate without [phone] give [PublishCheck.NotThePhone].
     */
    fun phoneFile(
        ticket: PublishTicket,
        fileName: String,
        reader: ByteReader,
        footer: OpenSensorFooter?,
        template: BoardTemplate,
        h3: H3Grid = platformH3Grid(),
    ): PublishCheck {
        val own = phone?.uuid
        if (sourceOf(ticket) !is DataSource.PhoneLog || own == null || ticket.thing != own) return PublishCheck.NotThePhone
        if (footer != null && footer.thingId != own) return PublishCheck.NotThePhone
        precheck(ticket, footer)?.let { return it }
        return when (val result = FileItems.build(fileName, reader, footer, template, ticket.policy.publishedRes, ItemForm.I2_CATALOG_PARENT, h3)) {
            is FileItemResult.Item -> PublishCheck.Cleared(Publication(ticket.thing, fileName, result.sidecarPath, result.json, ItemWriter.PHONE))
            is FileItemResult.NoItem -> PublishCheck.NoItem(result)
        }
    }

    private fun sourceOf(ticket: PublishTicket): DataSource? = kinds[ticket.kind]?.source

    /** [text] as a JSON object, or null when it is not one. */
    private fun jsonObjectOf(text: String): JsonObject? = try {
        Json.parseToJsonElement(text) as? JsonObject
    } catch (_: SerializationException) {
        null
    }

    /** Every `parent` link of [item], in order. Empty when it has no `links` array. */
    private fun parentLinks(item: JsonObject): List<JsonObject> {
        val links = item["links"] as? JsonArray ?: return emptyList()
        return links.filterIsInstance<JsonObject>().filter { stringOf(it["rel"]) == "parent" }
    }

    /** The `href` of [link], or null when it is not a string. */
    private fun hrefOf(link: JsonObject): String? = stringOf(link["href"])

    private fun stringOf(element: JsonElement?): String? = (element as? JsonPrimitive)?.takeIf { it.isString }?.content

    /**
     * True when the data asset of [item] breaks the rule of [form], as stac-opensensor `profile.json`
     * holds it: an I2 Item needs both `title` and `description`, an I1 Item has neither. Only the keys
     * count here, their values are left to the comparison.
     */
    private fun mixesForms(item: JsonObject, form: ItemForm): Boolean {
        val data = ((item["assets"] as? JsonObject)?.get("data") as? JsonObject) ?: return false
        return when (form) {
            ItemForm.I2_CATALOG_PARENT -> "title" !in data || "description" !in data
            ItemForm.I1_COLLECTION_PARENT -> "title" in data || "description" in data
        }
    }

    /**
     * The first stac-opensensor `schema.json` or `profile.json` URL in the `stac_extensions` of [item]
     * that is not the v0.1.0 one, or null. Any other stac-opensensor URL, such as a stray
     * `template.json`, is no version of the profile, so the comparison refuses it as a difference.
     */
    private fun otherProfileVersion(item: JsonObject): String? {
        val extensions = item["stac_extensions"] as? JsonArray ?: return null
        return extensions.asSequence()
            .mapNotNull(::stringOf)
            .firstOrNull { PROFILE_URL.matches(it) && it != FileItems.OPENSENSOR_SCHEMA && it != FileItems.OPENSENSOR_PROFILE }
    }

    /** The refusal every path shares, consent withdrawn after the ticket or a footer of another Thing. */
    private fun precheck(ticket: PublishTicket, footer: OpenSensorFooter?): PublishCheck? = when {
        !consent.optedIn(ticket.thing) -> PublishCheck.OptedOut
        footer == null -> PublishCheck.NoItem(FileItemResult.NoThingId)
        footer.thingId != ticket.thing -> PublishCheck.OtherThing
        else -> null
    }
}

/** A stac-opensensor schema or profile URL of any version, `<base>v<version>/schema.json` or `profile.json`. */
private val PROFILE_URL = Regex("^" + Regex.escape(FileItems.OPENSENSOR_BASE) + "v[^/]+/(schema|profile)\\.json$")
