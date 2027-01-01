package space.opensensor.device

import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadRules
import space.opensensor.data.protocol.sha256Hex
import kotlin.io.encoding.Base64

/**
 * Whether the app offers a place at the store of Walkthru.Earth by itself, docs/devices-and-discovery.md. While it is
 * off the app asks the desk nothing and shows nothing new. Turning it on belongs in one pull request with the true
 * sentence of the privacy policy, which `PolicyHostsTest` checks, and the owner decides it.
 */
const val OFFERS_HOSTED_PLACE: Boolean = false

/**
 * The two places of Walkthru.Earth, as the table in docs/desk.md of walkthru-earth/opensensor-registry lists them.
 * A release knows [PRODUCTION] only, and a debug build asks [DEVELOPMENT] only. Nothing here comes from a server.
 */
enum class HostedPlace(
    /** Where a person says yes and where the key comes from. */
    val desk: String,
    private val endpoint: String,
    private val prefix: String,
    private val hostUrl: String,
    private val sourceUrl: (thing: String) -> String,
) {
    PRODUCTION(
        desk = "https://place.opensensor.space",
        endpoint = UploadPreset.HOST_ENDPOINT,
        prefix = UploadPreset.HOST_PREFIX,
        hostUrl = "https://source.coop/walkthru-earth/opensensor-space",
        sourceUrl = { "https://registry.opensensor.space/#$it" },
    ),
    DEVELOPMENT(
        desk = "https://place-dev.opensensor.space",
        endpoint = "https://upload-dev.opensensor.space",
        prefix = "opensensor-space-dev/dev",
        hostUrl = "https://source.coop/walkthru-earth/opensensor-space-dev",
        sourceUrl = { "https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/environments.md" },
    ),
    ;

    /** What the board gets for [thing], a UUID in small letters, without the key. */
    fun draft(thing: String): UploadDraft = UploadDraft(
        UploadKind.S3,
        S3Flavor.GENERIC,
        endpoint = endpoint,
        publicEndpoint = UploadRules.SOURCE_COOP_URL,
        region = "us-west-2",
        bucket = "walkthru-earth",
        style = S3Style.PATH,
        prefix = prefix,
        hostName = "Source Cooperative",
        hostUrl = hostUrl,
        sourceUrl = sourceUrl(thing),
    )

    /**
     * The page where a person says yes, for the browser of the phone and never for a web view. It names neither the
     * sensor nor the receipt, only a SHA-256 over both and the [endOf] characters the app shows too. It still
     * goes into no log and no message.
     */
    fun page(thing: String, receipt: PlaceReceipt, language: PlaceLanguage): String {
        val proof = ParquetVerify.sha256Hex("$thing.${receipt.text}".encodeToByteArray())
        return "$desk${language.path}#proof=$proof&end=${endOf(thing)}&lang=${language.tag}"
    }

    companion object {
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

/** The key of one sensor, which the desk gives once. In memory until the board has it, and never printed. */
class PlaceKey internal constructor(internal val text: String) {
    override fun toString(): String = "PlaceKey(<redacted>)"
}
