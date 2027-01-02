package space.opensensor.device

import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadRules
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.sha256Hex
import kotlin.io.encoding.Base64

/**
 * Whether the app offers a place at the store of Walkthru.Earth by itself, docs/devices-and-discovery.md. With false the
 * app asks the desk nothing and shows nothing of it. `PolicyHostsTest` ties it to the sentences of the privacy policy,
 * so both change in one pull request, and the owner decides it.
 */
const val OFFERS_HOSTED_PLACE: Boolean = true

/**
 * Whether the app offers public trips of a moving sensor, at the store for tests alone ([TripsController]). With false it
 * asks the desk nothing about trips and shows nothing of it. `PolicyHostsTest` ties it to the sentences of the privacy policy,
 * so the owner decides this one too.
 */
const val OFFERS_TRIPS: Boolean = true

private const val REGISTRY_DOCS = "https://github.com/walkthru-earth/opensensor-registry/blob/main/docs"

/**
 * The two stores of Walkthru.Earth at source.coop, each with its product, folder, upload host and page for a place.
 * All of it follows from this one choice, and nobody types a part of it. The values are those of the table
 * "The places" in docs/desk.md of walkthru-earth/opensensor-registry, and a test compares them with a copy of it (`PlacesPinTest`). Nothing here comes from a server.
 */
enum class HostedPlace(
    val product: String,
    private val folder: String,
    /** The host that takes the uploads. */
    val gateway: String,
    deskHost: String,
    private val sourceUrl: (thing: String) -> String,
    /** How to ask for a place and a key there. */
    internal val guide: String,
) {
    /** The public network, for everyone. */
    PRODUCTION(
        product = "opensensor-space",
        folder = "dev",
        gateway = "upload.opensensor.space",
        deskHost = "place.opensensor.space",
        sourceUrl = { "https://registry.opensensor.space/#$it" },
        guide = "$REGISTRY_DOCS/hosting.md",
    ),

    /** The store for tests. Its files are public too and can go at any time. */
    DEVELOPMENT(
        product = "opensensor-space-dev",
        folder = "dev",
        gateway = "upload-dev.opensensor.space",
        deskHost = "place-dev.opensensor.space",
        sourceUrl = { "$REGISTRY_DOCS/environments.md" },
        guide = "$REGISTRY_DOCS/environments.md#a-test-board",
    ),
    ;

    /** Where a person says yes and where the key comes from. */
    val desk: String = "https://$deskHost"

    /** Only this desk has a page for trips. Nobody can open one for the public network yet. */
    val takesTrips: Boolean get() = this == DEVELOPMENT

    /** The page of the store. */
    val storeUrl: String get() = "https://source.coop/$ACCOUNT/$product"

    /** The public list of sensors in the browser, at [thing] once that is there. Only the public network has one. */
    internal fun inList(thing: String): String = sourceUrl(thing)

    /** What the board gets for [thing], a UUID in small letters, without the key. */
    fun draft(thing: String): UploadDraft = UploadDraft(
        UploadKind.S3,
        S3Flavor.GENERIC,
        endpoint = "https://$gateway",
        publicEndpoint = UploadRules.SOURCE_COOP_URL,
        region = "us-west-2",
        bucket = ACCOUNT,
        style = S3Style.PATH,
        prefix = "$product/$folder",
        hostName = "Source Cooperative",
        hostUrl = storeUrl,
        sourceUrl = sourceUrl(thing),
    )

    /**
     * The page where a person says yes, for the browser of the phone and never for a web view. It names neither the
     * sensor nor the receipt, only a SHA-256 over both and the [endOf] characters the app shows too. It still
     * goes into no log and no message. With [trips] it is the page with the notice for a sensor that moves.
     */
    fun page(thing: String, receipt: PlaceReceipt, language: PlaceLanguage, trips: Boolean = false): String {
        val proof = ParquetVerify.sha256Hex("$thing.${receipt.text}".encodeToByteArray())
        return "$desk${language.path}${if (trips) "moving/" else ""}#proof=$proof&end=${endOf(thing)}&lang=${language.tag}"
    }

    companion object {
        /** The account of Walkthru.Earth at source.coop, which has both products. */
        const val ACCOUNT = "walkthru-earth"

        /**
         * The store that [draft] sends to, also when its values were typed by hand. By its upload host, or by the product
         * under which people read the files. Null for every other storage.
         */
        fun of(draft: UploadDraft): HostedPlace? = when (draft.kind) {
            UploadKind.SOURCE_COOP -> entries.firstOrNull { draft.scAccount == ACCOUNT && draft.scProduct == it.product }
            UploadKind.S3 -> entries.firstOrNull { UploadPreset.hostOf(draft.endpoint) == it.gateway }
                ?: entries.firstOrNull { draft.bucket == ACCOUNT && UploadRules.readsAtSourceCoop(draft.publicEndpoint, draft.endpoint) && draft.prefix.trim('/').substringBefore('/') == it.product }
            UploadKind.AZURE_SAS -> null
        }

        /** The same for a target the board holds. */
        fun of(target: UploadTarget?): HostedPlace? = target?.let(UploadDraft::of)?.let(::of)

        /** The characters that the page and the app both show, so a person sees that it is the same sensor. */
        fun endOf(thing: String): String = thing.takeLast(4)
    }
}

/** The languages of the page. With the right [path] it loads once. */
enum class PlaceLanguage(val tag: String, internal val path: String) {
    ENGLISH("en", "/"),
    ARABIC("ar-EG", "/ar-EG/"),
}

/**
 * The secret of this phone for one sensor, 32 random bytes as 43 characters. The desk gives a key only to the one who
 * has it. It is in the encrypted store of the phone and in the request for the key, and nowhere else.
 */
class PlaceReceipt private constructor(internal val text: String) {
    override fun toString(): String = "PlaceReceipt(<redacted>)"
    override fun equals(other: Any?): Boolean = other is PlaceReceipt && other.text == text
    override fun hashCode(): Int = text.hashCode()

    companion object {
        const val BYTES = 32
        private val FORM = Regex("[A-Za-z0-9_-]{43}")

        /** [random] are [BYTES] bytes of the secure random source of the phone. */
        fun of(random: ByteArray): PlaceReceipt {
            require(random.size == BYTES) { "a receipt has $BYTES bytes" }
            return PlaceReceipt(Base64.UrlSafe.withPadding(Base64.PaddingOption.ABSENT).encode(random))
        }

        internal fun parse(text: String): PlaceReceipt? = text.takeIf(FORM::matches)?.let(::PlaceReceipt)
    }
}

/** Which place a key is for. It follows the page of the last yes, and the key of a fixed place ends a yes to trips. */
enum class KeyFor(internal val word: String) { FIXED("fixed"), TRIPS("trips") }

/**
 * The key of one sensor, which the desk gives once. In memory until the board has it, and never printed. [of] is null when the desk does not say
 * it, as one from before the field does, or with a word that the app does not know.
 */
class PlaceKey internal constructor(internal val text: String, val of: KeyFor? = null) {
    override fun toString(): String = "PlaceKey(<redacted>)"
}
