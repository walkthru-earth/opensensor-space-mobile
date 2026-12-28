package space.opensensor.data.protocol

/** One `up.` value the owner edits, in the firmware commit check order. [wire] is its `SET_CONFIG` key. */
enum class UploadField(val wire: String) {
    KIND(ConfigFields.UP_KIND),
    FLAVOR(ConfigFields.UP_S3_FLAVOR),
    ENDPOINT(ConfigFields.UP_ENDPOINT),
    PUBLIC_ENDPOINT(ConfigFields.UP_PUBLIC_ENDPOINT),
    HTTP_LAN(ConfigFields.UP_S3_HTTP_LAN),
    REGION(ConfigFields.UP_S3_REGION),
    BUCKET(ConfigFields.UP_S3_BUCKET),
    STYLE(ConfigFields.UP_S3_STYLE),
    KEY_ID(ConfigFields.UP_S3_KEY_ID),
    SECRET(ConfigFields.UP_S3_SECRET),
    SC_ACCOUNT(ConfigFields.UP_SC_ACCOUNT),
    SC_PRODUCT(ConfigFields.UP_SC_PRODUCT),
    SC_SERVICE_ACCOUNT(ConfigFields.UP_SC_SERVICE_ACCOUNT),
    SC_KEY(ConfigFields.UP_SC_KEY),
    AZ_ACCOUNT(ConfigFields.UP_AZ_ACCOUNT),
    AZ_CONTAINER(ConfigFields.UP_AZ_CONTAINER),
    AZ_SAS(ConfigFields.UP_AZ_SAS),
    CA(ConfigFields.UP_CA),
    PREFIX(ConfigFields.UP_PREFIX),
    HOST_NAME(ConfigFields.UP_HOST_NAME),
    HOST_URL(ConfigFields.UP_HOST_URL),
    SOURCE_URL(ConfigFields.UP_SOURCE_URL),
    CREATE_ONLY(ConfigFields.UP_CREATE_ONLY),
    ;

    /** Whether the value is a secret, sent only over bonded Bluetooth and never read back. */
    val secret: Boolean get() = this == KEY_ID || this == SECRET || this == SC_KEY || this == AZ_SAS

    companion object {
        /** The field an `ERROR` 12 detail names, with `.add` keys folded into their base key. */
        fun ofDetail(detail: String): UploadField? = entries.firstOrNull { it.wire == detail.removeSuffix(".add") }
    }
}

/** What to do with the stored CA. */
sealed interface CaChange {
    /** Keep the stored CA, or none when the kind or flavour changes. */
    data object Keep : CaChange

    /** Erase the stored CA. The device then trusts its built in bundle. */
    data object Clear : CaChange

    /** Store [pem], PEM text of one or two certificates. The CA is public data, not a secret. */
    class Replace(val pem: String) : CaChange {
        override fun toString(): String = "CaChange.Replace(<${pem.length} chars>)"
    }
}

/**
 * The target as the owner edits it, every field of every kind. Only the fields of [kind] and
 * [flavor] are sent. A secret left null keeps the stored one, which is allowed only when the kind and
 * flavour stay and the board reports it set. A secret is never echoed by [toString].
 */
data class UploadDraft(
    val kind: UploadKind,
    val flavor: S3Flavor = S3Flavor.GENERIC,
    val endpoint: String = "",
    val publicEndpoint: String = "",
    val httpLan: Boolean = false,
    val region: String = DEFAULT_REGION,
    val bucket: String = "",
    val style: S3Style = S3Style.PATH,
    val prefix: String = "",
    val createOnly: CreateOnly = CreateOnly.AUTO,
    val sourceUrl: String = "",
    val hostName: String = "",
    val hostUrl: String = "",
    val ca: CaChange = CaChange.Keep,
    val scAccount: String = "",
    val scProduct: String = "",
    val scServiceAccount: String = "",
    val azAccount: String = "",
    val azContainer: String = "",
    val keyId: String? = null,
    val secret: String? = null,
    val scKey: String? = null,
    val sas: String? = null,
) {
    /** The fields this kind and flavour use, so the form shows only those. */
    val fields: Set<UploadField> get() = fieldsOf(kind, flavor)

    override fun toString(): String =
        "UploadDraft(kind=$kind, flavor=$flavor, keyId=${mark(keyId)}, secret=${mark(secret)}, scKey=${mark(scKey)}, sas=${mark(sas)})"

    private fun mark(v: String?) = if (v == null) "keep" else "<new>"

    companion object {
        /** The `up.s3.region` default. */
        const val DEFAULT_REGION = "us-east-1"

        /** The fields of [kind] and [flavor], plus the `all` keys. */
        fun fieldsOf(kind: UploadKind, flavor: S3Flavor): Set<UploadField> = buildSet {
            add(UploadField.KIND)
            add(UploadField.PREFIX)
            add(UploadField.CREATE_ONLY)
            add(UploadField.SOURCE_URL)
            add(UploadField.HOST_NAME)
            add(UploadField.HOST_URL)
            when (kind) {
                UploadKind.S3 -> {
                    addAll(listOf(UploadField.FLAVOR, UploadField.REGION, UploadField.BUCKET, UploadField.KEY_ID, UploadField.SECRET, UploadField.CA))
                    if (flavor != S3Flavor.GCS) add(UploadField.STYLE)
                    if (flavor == S3Flavor.GENERIC) addAll(listOf(UploadField.ENDPOINT, UploadField.PUBLIC_ENDPOINT, UploadField.HTTP_LAN))
                }
                UploadKind.SOURCE_COOP -> addAll(listOf(UploadField.SC_ACCOUNT, UploadField.SC_PRODUCT, UploadField.SC_SERVICE_ACCOUNT, UploadField.SC_KEY))
                UploadKind.AZURE_SAS -> addAll(listOf(UploadField.AZ_ACCOUNT, UploadField.AZ_CONTAINER, UploadField.AZ_SAS))
            }
        }

        /** The draft that edits [target], secrets kept. Null when the board holds no target this app knows. */
        fun of(target: UploadTarget): UploadDraft? {
            val kind = target.kind ?: return null
            return UploadDraft(
                kind = kind,
                flavor = target.s3?.flavor ?: S3Flavor.GENERIC,
                endpoint = target.endpoint.orEmpty(),
                publicEndpoint = target.publicEndpoint.orEmpty(),
                httpLan = target.s3?.httpLan ?: false,
                region = target.s3?.region?.ifEmpty { null } ?: DEFAULT_REGION,
                bucket = target.s3?.bucket.orEmpty(),
                style = target.s3?.style ?: S3Style.PATH,
                prefix = target.prefix.orEmpty(),
                createOnly = target.createOnly ?: CreateOnly.AUTO,
                sourceUrl = target.sourceUrl.orEmpty(),
                hostName = target.hostName.orEmpty(),
                hostUrl = target.hostUrl.orEmpty(),
                scAccount = target.sourceCoop?.account.orEmpty(),
                scProduct = target.sourceCoop?.product.orEmpty(),
                scServiceAccount = target.sourceCoop?.serviceAccount.orEmpty(),
                azAccount = target.azure?.account.orEmpty(),
                azContainer = target.azure?.container.orEmpty(),
            )
        }
    }
}

/** The result of [UploadRequests.plan]. */
sealed interface UploadPlan {
    /** The `SET_CONFIG` requests to send in order, the last one a Commit. */
    data class Ready(val requests: List<ConfigPatch>) : UploadPlan {
        /** Whether any request carries a secret, so the plan needs bonded Bluetooth. */
        val carriesSecret: Boolean get() = requests.any { it.carriesSecret }
    }

    /** The first problem of each field that has one. Nothing is sent. */
    data class Invalid(val problems: Map<UploadField, UploadProblem>) : UploadPlan
}

/** The `up.` actions, each alone in its own request. */
enum class UploadAction(val wire: String) {
    DISCARD(ConfigFields.UP_DISCARD),
    FORGET(ConfigFields.UP_FORGET),
    TEST(ConfigFields.UP_TEST),
    RETRY(ConfigFields.UP_RETRY),
}

/**
 * Turns an [UploadDraft] into the `SET_CONFIG` requests of the firmware "Request shapes" and
 * "Drafts and commit" rules. `up.` keys never share a request with another prefix. `up.kind` comes
 * first and `up.s3.flavor` second. Non secret draft keys go first, packed into requests of at most
 * [BODY_MAX] bytes, then each `.add` part alone, then the secrets with `up.commit=1`. A long secret
 * (the SAS) goes as its first part and each `.add` alone before a bare Commit.
 */
object UploadRequests {
    /** The longest `SET_CONFIG` body, in bytes (one BLE write of 512 bytes with the opcode). */
    const val BODY_MAX = 511

    /** The longest `key=value` line, in bytes. */
    const val LINE_MAX = 284

    /**
     * Whether [draft] starts a new target against [stored]. A new kind or flavour resets every other
     * field on the board and erases the stored secrets and CA at commit, so every secret is sent again.
     */
    fun startsFresh(draft: UploadDraft, stored: UploadTarget?): Boolean {
        if (stored?.kind == null || stored.kind != draft.kind) return true
        return draft.kind == UploadKind.S3 && stored.s3?.flavor != draft.flavor
    }

    /**
     * Whether [draft] asks for every key again against [stored]. A target that [startsFresh] does, and
     * so does any other endpoint, as a key belongs to one provider. The endpoint is compared byte for
     * byte, scheme, case, port and path included, as the board does (firmware 109afb3
     * `os_upload_config.cpp` `Config::commit`), which drops the keys when a commit from a link that
     * may not carry them moves the endpoint at all. The CA and the other fields stay as [startsFresh] says.
     */
    fun keysRenewed(draft: UploadDraft, stored: UploadTarget?): Boolean =
        startsFresh(draft, stored) || (draft.kind == UploadKind.S3 && draft.endpoint != stored?.endpoint.orEmpty())

    /**
     * The checks of the commit, run on the phone. [ownerProvider] is `owner.provider` from page 5,
     * used to tell a mirror from the owner's own bucket. [nowEpochS] is the phone clock for the SAS
     * expiry, null to skip that check.
     */
    fun problems(draft: UploadDraft, stored: UploadTarget?, ownerProvider: String?, nowEpochS: Long?): Map<UploadField, UploadProblem> {
        val renew = keysRenewed(draft, stored)
        val used = draft.fields
        val out = LinkedHashMap<UploadField, UploadProblem>()
        fun check(field: UploadField, problem: UploadProblem?) {
            if (field in used && problem != null && field !in out) out[field] = problem
        }
        fun required(field: UploadField, value: String) = check(field, if (value.isEmpty()) UploadProblem.REQUIRED else null)

        /** A secret: a new value is checked, a kept one needs a stored one of this same target. */
        fun secret(field: UploadField, value: String?, storedSet: Boolean?, rule: (String) -> UploadProblem?) {
            when {
                value == null -> check(field, if (renew || storedSet != true) UploadProblem.REQUIRED else null)
                value.isEmpty() -> check(field, UploadProblem.REQUIRED)
                else -> check(field, rule(value))
            }
        }

        if (draft.flavor == S3Flavor.GENERIC) {
            required(UploadField.ENDPOINT, draft.endpoint)
            check(UploadField.ENDPOINT, UploadRules.endpoint(draft.endpoint))
            if (draft.publicEndpoint.isNotEmpty() && stored?.publicEndpoint == null) check(UploadField.PUBLIC_ENDPOINT, UploadProblem.NEEDS_UPDATE)
            check(UploadField.PUBLIC_ENDPOINT, UploadRules.publicEndpoint(draft.publicEndpoint))
            if (draft.endpoint.isNotEmpty() && UploadRules.endpoint(draft.endpoint) == null) {
                check(UploadField.HTTP_LAN, UploadRules.endpointScheme(draft.endpoint, draft.httpLan))
            }
        }
        check(UploadField.REGION, UploadRules.region(draft.region))
        required(UploadField.BUCKET, draft.bucket)
        check(UploadField.BUCKET, UploadRules.bucket(draft.bucket, draft.flavor))
        check(UploadField.STYLE, UploadRules.style(draft.style, draft.bucket, if (draft.flavor == S3Flavor.GENERIC) draft.endpoint else ""))
        secret(UploadField.KEY_ID, draft.keyId, stored?.s3?.keyIdSet, UploadRules::keyId)
        secret(UploadField.SECRET, draft.secret, stored?.s3?.secretSet, UploadRules::secret)
        required(UploadField.SC_ACCOUNT, draft.scAccount)
        check(UploadField.SC_ACCOUNT, UploadRules.scAccount(draft.scAccount))
        required(UploadField.SC_PRODUCT, draft.scProduct)
        check(UploadField.SC_PRODUCT, UploadRules.scProduct(draft.scProduct))
        required(UploadField.SC_SERVICE_ACCOUNT, draft.scServiceAccount)
        check(UploadField.SC_SERVICE_ACCOUNT, UploadRules.scServiceAccount(draft.scServiceAccount))
        secret(UploadField.SC_KEY, draft.scKey, stored?.sourceCoop?.keySet, UploadRules::scKey)
        required(UploadField.AZ_ACCOUNT, draft.azAccount)
        check(UploadField.AZ_ACCOUNT, UploadRules.azAccount(draft.azAccount))
        required(UploadField.AZ_CONTAINER, draft.azContainer)
        check(UploadField.AZ_CONTAINER, UploadRules.azContainer(draft.azContainer))
        secret(UploadField.AZ_SAS, draft.sas, stored?.azure?.sasSet) { UploadRules.sas(it, nowEpochS) }
        (draft.ca as? CaChange.Replace)?.let { check(UploadField.CA, UploadRules.caPem(it.pem)) }
        check(UploadField.PREFIX, UploadRules.prefix(draft.prefix))
        if (UploadField.PUBLIC_ENDPOINT in used && UploadRules.readsAtSourceCoop(draft.publicEndpoint, draft.endpoint)) required(UploadField.PREFIX, draft.prefix)
        check(UploadField.HOST_NAME, UploadRules.hostName(draft.hostName))
        check(UploadField.HOST_URL, UploadRules.httpsLink(draft.hostUrl))
        if (draft.hostName.isNotEmpty()) required(UploadField.HOST_URL, draft.hostUrl)
        check(UploadField.SOURCE_URL, UploadRules.httpsLink(draft.sourceUrl))
        if (isMirror(draft.hostName, ownerProvider)) required(UploadField.SOURCE_URL, draft.sourceUrl)
        return out
    }

    /**
     * Whether a data host [hostName] makes the Collection a mirror: set, and not the owner's own
     * provider name compared trimmed and case folded.
     */
    fun isMirror(hostName: String, ownerProvider: String?): Boolean =
        hostName.isNotEmpty() && hostName.trim().lowercase() != ownerProvider.orEmpty().trim().lowercase()

    /**
     * The requests that save [draft], or the problems that stop it. A commit leaves `up.on` as it was, so
     * [turnOff] adds `up.on=0` to it for a target that needs a new confirmation.
     */
    fun plan(draft: UploadDraft, stored: UploadTarget?, ownerProvider: String?, nowEpochS: Long?, turnOff: Boolean = false): UploadPlan {
        val problems = problems(draft, stored, ownerProvider, nowEpochS)
        if (problems.isNotEmpty()) return UploadPlan.Invalid(problems)
        val fresh = startsFresh(draft, stored)
        val used = draft.fields
        val head = ArrayList<Pair<String, String>>()
        head += ConfigFields.UP_KIND to draft.kind.wire
        if (draft.kind == UploadKind.S3) head += ConfigFields.UP_S3_FLAVOR to draft.flavor.wire

        val plain = ArrayList<Pair<String, String>>()
        fun put(field: UploadField, value: String) {
            if (field in used) plain += field.wire to value
        }
        put(UploadField.ENDPOINT, draft.endpoint)
        // Also when it is empty, as a new endpoint does not clear it on the board.
        if (stored?.publicEndpoint != null) put(UploadField.PUBLIC_ENDPOINT, draft.publicEndpoint)
        put(UploadField.HTTP_LAN, if (draft.httpLan && UploadRules.isPrivateHttp(draft.endpoint)) "1" else "0")
        put(UploadField.REGION, draft.region)
        put(UploadField.BUCKET, draft.bucket)
        put(UploadField.STYLE, draft.style.wire)
        put(UploadField.SC_ACCOUNT, draft.scAccount)
        put(UploadField.SC_PRODUCT, draft.scProduct)
        put(UploadField.SC_SERVICE_ACCOUNT, draft.scServiceAccount)
        put(UploadField.AZ_ACCOUNT, draft.azAccount)
        put(UploadField.AZ_CONTAINER, draft.azContainer)
        put(UploadField.PREFIX, draft.prefix)
        put(UploadField.CREATE_ONLY, draft.createOnly.wire)
        put(UploadField.SOURCE_URL, draft.sourceUrl)
        put(UploadField.HOST_NAME, draft.hostName)
        put(UploadField.HOST_URL, draft.hostUrl)

        val requests = ArrayList<ConfigPatch>()
        val caParts: List<String> = when (val ca = draft.ca) {
            is CaChange.Replace -> if (UploadField.CA in used) UploadRules.caBase64(ca.pem).chunked(UploadRules.PART_MAX) else emptyList()
            CaChange.Clear -> if (UploadField.CA in used && !fresh) listOf("") else emptyList()
            CaChange.Keep -> emptyList()
        }
        caParts.firstOrNull()?.let { plain += ConfigFields.UP_CA to it }
        requests += pack(head, plain)
        caParts.drop(1).forEach { requests += patch(listOf(ConfigFields.UP_CA_ADD to it)) }

        val commit = ArrayList<Pair<String, String>>()
        if (UploadField.KEY_ID in used) draft.keyId?.let { commit += ConfigFields.UP_S3_KEY_ID to it }
        if (UploadField.SECRET in used) draft.secret?.let { commit += ConfigFields.UP_S3_SECRET to it }
        if (UploadField.SC_KEY in used) draft.scKey?.let { commit += ConfigFields.UP_SC_KEY to it }
        if (UploadField.AZ_SAS in used) {
            draft.sas?.chunked(UploadRules.PART_MAX)?.forEachIndexed { i, part ->
                requests += patch(listOf((if (i == 0) ConfigFields.UP_AZ_SAS else ConfigFields.UP_AZ_SAS_ADD) to part))
            }
        }
        commit += ConfigFields.UP_COMMIT to "1"
        if (turnOff) commit += ConfigFields.UP_ON to "0"
        requests += patch(commit)
        return UploadPlan.Ready(requests)
    }

    /** `up.on`, alone in its own request. */
    fun on(on: Boolean): ConfigPatch = patch(listOf(ConfigFields.UP_ON to if (on) "1" else "0"))

    /** One action, alone in its own request. */
    fun action(action: UploadAction): ConfigPatch = patch(listOf(action.wire to "1"))

    /** [head] then [lines] in requests of at most [BODY_MAX] bytes. [head] stays at the start of the first. */
    private fun pack(head: List<Pair<String, String>>, lines: List<Pair<String, String>>): List<ConfigPatch> {
        val out = ArrayList<ConfigPatch>()
        var current = ArrayList(head)
        var size = head.sumOf(::lineBytes)
        for (line in lines) {
            val n = lineBytes(line)
            if (current.isNotEmpty() && size + n > BODY_MAX) {
                out += patch(current)
                current = ArrayList()
                size = 0
            }
            current += line
            size += n
        }
        if (current.isNotEmpty()) out += patch(current)
        return out
    }

    /** One line with its `\n`. */
    private fun lineBytes(line: Pair<String, String>): Int = line.first.encodeToByteArray().size + 1 + line.second.encodeToByteArray().size + 1

    private fun patch(lines: List<Pair<String, String>>): ConfigPatch {
        lines.forEach { check(lineBytes(it) - 1 <= LINE_MAX) { "${it.first} line is over $LINE_MAX bytes" } }
        check(lines.sumOf(::lineBytes) <= BODY_MAX) { "upload request is over $BODY_MAX bytes" }
        return ConfigPatch.build { lines.forEach { (k, v) -> upload(k, v) } }
    }
}
