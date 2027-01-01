package space.opensensor.data.protocol

import kotlinx.serialization.json.JsonNull
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.booleanOrNull
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.longOrNull

/*
 * The upload target and its status, read from `GET_CONFIG` pages 8 to 12 (firmware
 * `ble-sync-protocol.md`, "Upload target", decision 0006). Pages show the committed target, never a
 * draft. Every field is nullable. Null means the board did not say, or said something the contract
 * does not allow (an unknown word, a number out of range, a text over its limit). Nothing here is a
 * default and no value is trimmed or clamped. Secrets never come back, only their `*_set` flags.
 */

/** `up.kind`. */
enum class UploadKind(val wire: String) {
    S3("s3"),
    SOURCE_COOP("sourcecoop"),
    AZURE_SAS("azure_sas"),
    ;

    companion object {
        fun of(wire: String?): UploadKind? = entries.firstOrNull { it.wire == wire }
    }
}

/** `up.s3.flavor`. */
enum class S3Flavor(val wire: String) {
    GENERIC("generic"),
    AWS("aws"),
    GCS("gcs"),
    ;

    companion object {
        fun of(wire: String?): S3Flavor? = entries.firstOrNull { it.wire == wire }
    }
}

/** `up.s3.style`. */
enum class S3Style(val wire: String) {
    PATH("path"),
    VIRTUAL("virtual"),
    ;

    companion object {
        fun of(wire: String?): S3Style? = entries.firstOrNull { it.wire == wire }
    }
}

/** `up.create_only`, whether data PUTs carry a create only header. */
enum class CreateOnly(val wire: String) {
    AUTO("auto"),
    HEADER("header"),
    OFF("off"),
    ;

    companion object {
        fun of(wire: String?): CreateOnly? = entries.firstOrNull { it.wire == wire }
    }
}

/** Page 11 `state`. */
enum class UploadState(val wire: String) {
    OFF("off"),
    NO_TARGET("no_target"),
    WAIT_NETWORK("wait_network"),
    WAIT_CLOCK("wait_clock"),
    WAIT_STORAGE("wait_storage"),
    BACKOFF("backoff"),
    STOPPED("stopped"),
    UPLOADING("uploading"),
    IDLE("idle"),
    ;

    companion object {
        fun of(wire: String?): UploadState? = entries.firstOrNull { it.wire == wire }
    }
}

/** Page 11 `collection`, whether the board can publish the Thing Collection. */
enum class CollectionState(val wire: String) {
    OK("ok"),
    NO_TARGET("no_target"),
    NO_PROVIDER("no_provider"),
    NO_HOST_URL("no_host_url"),
    NO_SOURCE_URL("no_source_url"),
    ;

    companion object {
        fun of(wire: String?): CollectionState? = entries.firstOrNull { it.wire == wire }
    }
}

/** Page 11 `err` and `test.err`, the error class. [stops] says whether the uploader waits for the owner. */
enum class UploadError(val wire: String, val stops: Boolean) {
    CONFIG("config", true),
    AUTH("auth", true),
    EXPIRED("expired", true),
    NOT_FOUND("not_found", true),
    REGION("region", true),
    REJECTED("rejected", true),
    HTTP_REFUSED("http_refused", true),
    SKEW("skew", false),
    CONFLICT("conflict", false),
    THROTTLED("throttled", false),
    SERVER("server", false),
    STS("sts", false),
    DNS("dns", false),
    CONNECT("connect", false),
    TLS("tls", false),
    TIMEOUT("timeout", false),
    IO("io", false),

    /** Only in `test.err`, the test found no network. */
    OFFLINE("offline", false),

    /** Only in `test.err`, the test found no trusted UTC. */
    CLOCK("clock", false),
    ;

    companion object {
        fun of(wire: String?): UploadError? = entries.firstOrNull { it.wire == wire }
    }
}

/** Page 11 `test.state`. */
enum class UploadTestState(val wire: String) {
    IDLE("idle"),
    RUNNING("running"),
    DONE("done"),
    ;

    companion object {
        fun of(wire: String?): UploadTestState? = entries.firstOrNull { it.wire == wire }
    }
}

/** Page 11 `test.result`. */
enum class UploadTestResult(val wire: String) {
    OK("ok"),
    FAILED("failed"),
    ;

    companion object {
        fun of(wire: String?): UploadTestResult? = entries.firstOrNull { it.wire == wire }
    }
}

/** Page 11 `test.create_only`, what the second create probe proved. */
enum class CreateOnlyOutcome(val wire: String) {
    HONOURED("honoured"),
    IGNORED("ignored"),
    OFF("off"),
    REJECTED("rejected"),
    UNTESTED("untested"),
    ;

    companion object {
        fun of(wire: String?): CreateOnlyOutcome? = entries.firstOrNull { it.wire == wire }
    }
}

/** Page 11 `test.overwrite`, what the overwrite probe proved. */
enum class OverwriteOutcome(val wire: String) {
    OK("ok"),
    DENIED("denied"),
    UNTESTED("untested"),
    ;

    companion object {
        fun of(wire: String?): OverwriteOutcome? = entries.firstOrNull { it.wire == wire }
    }
}

/** Page 8 `s3`. */
data class S3Target(
    val flavor: S3Flavor? = null,
    val region: String? = null,
    val bucket: String? = null,
    val style: S3Style? = null,
    val httpLan: Boolean? = null,
    val keyIdSet: Boolean? = null,
    val secretSet: Boolean? = null,
)

/** Page 8 `sc`, a source.coop product. */
data class SourceCoopTarget(
    val account: String? = null,
    val product: String? = null,
    val serviceAccount: String? = null,
    val keySet: Boolean? = null,
)

/**
 * Page 8 `az`, an Azure Blob container. [sasExpiry] is the SAS `se` in Unix seconds. Null with
 * [sasExpiryReported] true means the SAS has no `se` because its stored access policy holds the
 * expiry. Null with [sasExpiryReported] false means the board did not say.
 */
data class AzureTarget(
    val account: String? = null,
    val container: String? = null,
    val sasSet: Boolean? = null,
    val sasExpiry: Long? = null,
    val sasExpiryReported: Boolean = false,
)

/**
 * The committed upload target, pages 8, 9, 10 and 12 merged. [kind] null with [kindText] null is no
 * committed target. [kindText] keeps a kind word this app does not know, so the screen can say the
 * board holds a target it cannot edit instead of showing none. [publicEndpoint] is null when page 9 has no
 * such member, so the firmware does not know `up.public_endpoint` and must not be sent it.
 */
data class UploadTarget(
    val on: Boolean? = null,
    val kind: UploadKind? = null,
    val kindText: String? = null,
    val complete: Boolean? = null,
    val draft: Boolean? = null,
    val gen: Long? = null,
    val createOnly: CreateOnly? = null,
    val caSet: Boolean? = null,
    val caSha256: String? = null,
    val s3: S3Target? = null,
    val sourceCoop: SourceCoopTarget? = null,
    val azure: AzureTarget? = null,
    val endpoint: String? = null,
    val publicEndpoint: String? = null,
    val prefix: String? = null,
    val sourceUrl: String? = null,
    val hostName: String? = null,
    val hostUrl: String? = null,
) {
    /** Whether the board holds a committed target of any kind. */
    val hasTarget: Boolean get() = kind != null || kindText != null

    /** The flavour of an `s3` target, null for the other kinds. */
    val flavor: S3Flavor? get() = if (kind == UploadKind.S3) s3?.flavor else null

    companion object {
        /**
         * Page 8 merged with pages 9, 10 and 12. A page that is null or holds no `up` object adds
         * nothing. Page 8 decides the kind object, a kind object for another kind is ignored.
         */
        fun parse(page8: String, page9: String? = null, page10: String? = null, page12: String? = null): UploadTarget {
            val up = upOf(page8)
            val kindText = up.text("kind")
            val kind = UploadKind.of(kindText)
            val p9 = page9?.let(::upOf)
            val p10 = page10?.let(::upOf)
            val p12 = page12?.let(::upOf)
            val s3 = (up["s3"] as? JsonObject)?.takeIf { kind == UploadKind.S3 }
            val sc = (up["sc"] as? JsonObject)?.takeIf { kind == UploadKind.SOURCE_COOP }
            val az = (up["az"] as? JsonObject)?.takeIf { kind == UploadKind.AZURE_SAS }
            return UploadTarget(
                on = up.flag("on"),
                kind = kind,
                kindText = kindText?.takeIf { kind == null },
                complete = up.flag("complete"),
                draft = up.flag("draft"),
                gen = up.unsigned("gen", UInt.MAX_VALUE.toLong()),
                createOnly = CreateOnly.of(up.text("create_only")),
                caSet = up.flag("ca_set"),
                caSha256 = up.text("ca_sha256")?.takeIf { it.isEmpty() || CA_SHA.matches(it) },
                s3 = s3?.let {
                    val flavor = S3Flavor.of(it.text("flavor"))
                    S3Target(
                        flavor = flavor,
                        region = it.text("region")?.takeIf { v -> v.isEmpty() || UploadRules.region(v) == null },
                        bucket = it.text("bucket")?.takeIf { v -> v.isEmpty() || UploadRules.bucket(v, flavor ?: S3Flavor.GENERIC) == null },
                        style = S3Style.of(it.text("style")),
                        httpLan = it.flag("http_lan"),
                        keyIdSet = it.flag("key_id_set"),
                        secretSet = it.flag("secret_set"),
                    )
                },
                sourceCoop = sc?.let {
                    SourceCoopTarget(
                        account = it.text("account")?.takeIf { v -> v.isEmpty() || UploadRules.scAccount(v) == null },
                        product = it.text("product")?.takeIf { v -> v.isEmpty() || UploadRules.scProduct(v) == null },
                        serviceAccount = it.text("service_account")?.takeIf { v -> v.isEmpty() || UploadRules.scServiceAccount(v) == null },
                        keySet = it.flag("key_set"),
                    )
                },
                azure = az?.let {
                    AzureTarget(
                        account = it.text("account")?.takeIf { v -> v.isEmpty() || UploadRules.azAccount(v) == null },
                        container = it.text("container")?.takeIf { v -> v.isEmpty() || UploadRules.azContainer(v) == null },
                        sasSet = it.flag("sas_set"),
                        sasExpiry = it.unsigned("se", Long.MAX_VALUE),
                        sasExpiryReported = it["se"] is JsonNull || it.unsigned("se", Long.MAX_VALUE) != null,
                    )
                },
                endpoint = p9?.text("endpoint")?.takeIf { it.isEmpty() || UploadRules.endpoint(it) == null },
                publicEndpoint = p9?.text("public_endpoint")?.takeIf { UploadRules.publicEndpoint(it) == null },
                prefix = p10?.text("prefix")?.takeIf { it.isEmpty() || UploadRules.prefix(it) == null },
                sourceUrl = p10?.text("source_url")?.takeIf { it.isEmpty() || UploadRules.httpsLink(it) == null },
                hostName = p12?.text("host_name")?.takeIf { it.isEmpty() || UploadRules.hostName(it) == null },
                hostUrl = p12?.text("host_url")?.takeIf { it.isEmpty() || UploadRules.httpsLink(it) == null },
            )
        }

        /** Whether [page8] holds an `up` object, the sign that the board offers upload. */
        fun offered(page8: String): Boolean = runCatching { WireJson.parseToJsonElement(page8) }.getOrNull()
            .let { (it as? JsonObject)?.get("up") is JsonObject }

        private val CA_SHA = Regex("[0-9a-f]{16}")
    }
}

/** Page 11 `test`, the last test target result since boot. */
data class UploadTest(
    val state: UploadTestState? = null,
    val result: UploadTestResult? = null,
    val createOnly: CreateOnlyOutcome? = null,
    val overwrite: OverwriteOutcome? = null,
    val err: UploadError? = null,
    val code: String? = null,
    val http: Int? = null,
    val at: Long? = null,
)

/**
 * Page 11, the uploader status. Counters are since boot, except [queued] and [taken], which the board
 * counts on its card. [taken] is the number of files whose name the store already holds (firmware decision
 * 0007). The board compares nothing, so the bytes there can be the same or others. After a change of the target it
 * offers its whole card again, and each file the store has counts here. They stay on the card and never count in
 * [done]. Null means the board has not counted yet. [refused] is the number of files the store never accepts for their
 * content (firmware issue 340). The board steps over them and keeps them. Null also on firmware without that count,
 * which stops at such a file instead. [waitUntil] is the time in Unix seconds when the board goes on with files that the store
 * takes only later ("Files that come too early" in the firmware contract). Nothing is wrong then. Null when no file waits for
 * a time, and on firmware up to v0.2.0, which never sends it.
 */
data class UploadStatus(
    val state: UploadState? = null,
    val collection: CollectionState? = null,
    val err: UploadError? = null,
    val code: String? = null,
    val http: Int? = null,
    val retrySeconds: Int? = null,
    val queued: Long? = null,
    val done: Long? = null,
    val kib: Long? = null,
    val lastOk: Long? = null,
    val lastErr: Long? = null,
    val test: UploadTest? = null,
    val taken: Long? = null,
    val refused: Long? = null,
    val waitUntil: Long? = null,
) {
    companion object {
        /** The longest `retry_s` the contract allows. */
        const val RETRY_MAX_S = 3600

        /** The longest provider error `code`, in bytes. */
        const val CODE_MAX_BYTES = 40

        private val CODE = Regex("[A-Za-z0-9.]*")
        private const val U32 = 0xFFFF_FFFFL

        fun parse(page11: String): UploadStatus {
            val up = upOf(page11)
            val test = up["test"] as? JsonObject
            val state = UploadState.of(up.text("state"))
            val queued = up.unsigned("queued", U32)
            // Only where the contract has it, so it never stands in front of a problem. With no file left nothing waits.
            val mayWait = (state == UploadState.IDLE || state == UploadState.UPLOADING) && up.text("err") == null && queued != 0L
            return UploadStatus(
                state = state,
                collection = CollectionState.of(up.text("collection")),
                err = UploadError.of(up.text("err")),
                code = up.code(),
                http = up.unsigned("http", 999)?.toInt(),
                retrySeconds = up.unsigned("retry_s", RETRY_MAX_S.toLong())?.toInt(),
                queued = queued,
                done = up.unsigned("done", U32),
                kib = up.unsigned("kib", U32),
                lastOk = up.unsigned("last_ok", Long.MAX_VALUE),
                lastErr = up.unsigned("last_err", Long.MAX_VALUE),
                taken = up.unsigned("taken", U32),
                refused = up.unsigned("refused", U32),
                waitUntil = up.unsigned("wait_until", U32)?.takeIf { it > 0 && mayWait },
                test = test?.let {
                    UploadTest(
                        state = UploadTestState.of(it.text("state")),
                        result = UploadTestResult.of(it.text("result")),
                        createOnly = CreateOnlyOutcome.of(it.text("create_only")),
                        overwrite = OverwriteOutcome.of(it.text("overwrite")),
                        err = UploadError.of(it.text("err")),
                        code = it.code(),
                        http = it.unsigned("http", 999)?.toInt(),
                        at = it.unsigned("at", Long.MAX_VALUE),
                    )
                },
            )
        }

        private fun JsonObject.code(): String? =
            text("code")?.takeIf { it.encodeToByteArray().size <= CODE_MAX_BYTES && CODE.matches(it) }
    }
}

/** The `up` object of one page, or an empty object when the JSON is not an object or holds none. */
private fun upOf(json: String): JsonObject {
    val root = runCatching { WireJson.parseToJsonElement(json) }.getOrNull() as? JsonObject
    return root?.get("up") as? JsonObject ?: JsonObject(emptyMap())
}

private fun JsonObject.primitive(key: String): JsonPrimitive? = (this[key] as? JsonPrimitive)?.takeIf { it !is JsonNull }

/** A JSON string, never a number or a boolean read as text. */
private fun JsonObject.text(key: String): String? = primitive(key)?.takeIf { it.isString }?.contentOrNull

/** `0` or `1`, or `false` or `true`. Anything else is unknown. */
private fun JsonObject.flag(key: String): Boolean? {
    val p = primitive(key)?.takeIf { !it.isString } ?: return null
    p.booleanOrNull?.let { return it }
    return when (p.longOrNull) {
        0L -> false
        1L -> true
        else -> null
    }
}

/** A whole number from 0 to [max]. Anything else is unknown. */
private fun JsonObject.unsigned(key: String, max: Long): Long? =
    primitive(key)?.takeIf { !it.isString }?.longOrNull?.takeIf { it in 0..max }
