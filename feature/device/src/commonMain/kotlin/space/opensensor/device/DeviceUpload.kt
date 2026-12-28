package space.opensensor.device

import space.opensensor.data.protocol.CreateOnly
import space.opensensor.data.protocol.PairMode
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadProblem
import space.opensensor.data.protocol.UploadRequests
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.UploadTest

/**
 * A storage provider the form fills in, from the firmware's upload provider guide and the mobile
 * preset table. [endpointPattern] is a placeholder the owner completes, never sent as it is. [region]
 * is the first value, empty when the owner picks one. [guide] is the section of the guide, or a whole link.
 */
enum class UploadPreset(
    val label: String?,
    val kind: UploadKind,
    val flavor: S3Flavor = S3Flavor.GENERIC,
    val endpointPattern: String? = null,
    val region: String = "",
    val style: S3Style = S3Style.PATH,
    val createOnly: CreateOnly = CreateOnly.AUTO,
    val guide: String,
) {
    AWS("AWS S3", UploadKind.S3, S3Flavor.AWS, region = UploadDraft.DEFAULT_REGION, style = S3Style.VIRTUAL, guide = "aws-s3"),
    R2("Cloudflare R2", UploadKind.S3, endpointPattern = "https://ACCOUNT.r2.cloudflarestorage.com", region = "auto", guide = "cloudflare-r2"),
    B2("Backblaze B2", UploadKind.S3, endpointPattern = "https://s3.REGION.backblazeb2.com", createOnly = CreateOnly.OFF, guide = "backblaze-b2"),
    WASABI("Wasabi", UploadKind.S3, endpointPattern = "https://s3.REGION.wasabisys.com", guide = "wasabi"),
    SPACES("DigitalOcean Spaces", UploadKind.S3, endpointPattern = "https://REGION.digitaloceanspaces.com", guide = "digitalocean-spaces"),
    HETZNER("Hetzner", UploadKind.S3, endpointPattern = "https://LOCATION.your-objectstorage.com", style = S3Style.VIRTUAL, guide = "hetzner-object-storage"),
    MINIO("MinIO", UploadKind.S3, endpointPattern = "https://minio.example.org", region = UploadDraft.DEFAULT_REGION, guide = "minio-and-rustfs"),
    RUSTFS("RustFS", UploadKind.S3, endpointPattern = "https://rustfs.example.org", region = UploadDraft.DEFAULT_REGION, guide = "minio-and-rustfs"),
    CEPH("Ceph RGW", UploadKind.S3, endpointPattern = "https://rgw.example.org", region = "default", guide = "ceph-rgw"),
    GARAGE("Garage", UploadKind.S3, endpointPattern = "https://garage.example.org", region = "garage", createOnly = CreateOnly.OFF, guide = "garage"),
    SEAWEEDFS("SeaweedFS", UploadKind.S3, endpointPattern = "https://seaweedfs.example.org", region = UploadDraft.DEFAULT_REGION, guide = "seaweedfs"),
    GCS("Google Cloud Storage", UploadKind.S3, S3Flavor.GCS, region = "auto", guide = "google-cloud-storage"),
    AZURE("Azure Blob", UploadKind.AZURE_SAS, guide = "azure-blob-storage"),

    /**
     * The place Walkthru.Earth gives a Thing on source.coop. Every value follows from the Thing UUID
     * ([hostedDraft]), so the owner types the key only. Its name is translated.
     */
    HOSTED(null, UploadKind.SOURCE_COOP, guide = "https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/hosting.md"),
    SOURCE_COOP("source.coop", UploadKind.SOURCE_COOP, guide = "sourcecoop"),

    /** Any other S3 compatible store. Every S3 value stays editable. Its name is translated. */
    CUSTOM(null, UploadKind.S3, endpointPattern = "https://s3.example.org", region = UploadDraft.DEFAULT_REGION, guide = "what-a-key-needs"),
    ;

    /** The guide section on the firmware repository's main branch, or the guide of [HOSTED]. */
    val guideUrl: String get() = if ("://" in guide) guide else "$GUIDE#$guide"

    /** Whether the owner may change the style and the create only mode, which the preset otherwise fixes. */
    val editableStore: Boolean get() = this == CUSTOM

    /**
     * The draft after picking this preset. A change of kind or S3 flavour starts a new target, every
     * value resets and the keys are entered again, as the board resets them. A change between two
     * generic S3 presets keeps the bucket, prefix and host values and takes the store values. No value of
     * [HOSTED] stays when the owner leaves it. Null for [HOSTED] while [thing] is not known.
     */
    fun applyTo(current: UploadDraft?, stored: UploadTarget?, thing: String?): UploadDraft? {
        val held = stored?.takeIf { of(it, thing) == this }?.let(UploadDraft::of)
        if (this == HOSTED) return held ?: hostedDraft(thing)
        val base = UploadDraft(kind, flavor, region = region, style = style, createOnly = createOnly)
        if (current == null) return if (stored?.kind == kind && stored.flavor == flavor) (UploadDraft.of(stored) ?: base).withStore(this) else base
        if (current.copy(createOnly = CreateOnly.AUTO) == hostedDraft(thing)) return held ?: base
        if (current.kind != kind || (kind == UploadKind.S3 && current.flavor != flavor)) return base
        return current.withStore(this).copy(endpoint = "")
    }

    private fun UploadDraft.withStore(p: UploadPreset) = copy(region = p.region.ifEmpty { region }, style = p.style, createOnly = p.createOnly)

    companion object {
        const val GUIDE = "https://github.com/walkthru-earth/opensensor-space-firmware/blob/main/docs/shared/upload-providers.md"

        private const val HOST_ACCOUNT = "walkthru-earth"
        private const val HOST_NAME = "Walkthru.Earth"
        private val THING_UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        /** The presets the owner may pick, without [HOSTED] while [thing] is not known. */
        fun offered(thing: String?): List<UploadPreset> = entries.filter { it != HOSTED || hostedDraft(thing) != null }

        /**
         * The [HOSTED] target of [thing], the `INFO` Thing UUID, as `settingsOf` in `scripts/host-thing.mjs` of
         * walkthru-earth/opensensor-registry lists it. Null when [thing] is not a UUID in lower case.
         */
        fun hostedDraft(thing: String?): UploadDraft? = thing?.takeIf(THING_UUID::matches)?.let { id ->
            UploadDraft(
                UploadKind.SOURCE_COOP,
                scAccount = HOST_ACCOUNT,
                scProduct = id,
                scServiceAccount = "$HOST_ACCOUNT--$id",
                hostName = HOST_NAME,
                hostUrl = "https://walkthru.earth",
                sourceUrl = "https://source.coop/$HOST_ACCOUNT/$id",
            )
        }

        /**
         * Whether [target] holds exactly the values of [hostedDraft]. Create only is not one of them, as the
         * owner may turn it off after a test. An unread prefix is not an empty one.
         */
        private fun isHosted(target: UploadTarget, thing: String?): Boolean {
            val hosted = hostedDraft(thing) ?: return false
            return target.prefix != null && target.holds(hosted.copy(createOnly = target.createOnly ?: CreateOnly.AUTO))
        }

        /**
         * Whether [target] is a place that Walkthru.Earth hosts, so its files are public under CC BY 4.0. It asks
         * for less than [HOSTED], since an owner can type the values of the place by hand.
         */
        fun atWalkthru(target: UploadTarget?): Boolean = target?.let(UploadDraft::of)?.let(::atWalkthru) == true

        /** The same for a target that is not saved yet. */
        fun atWalkthru(draft: UploadDraft): Boolean = (draft.kind == UploadKind.SOURCE_COOP && draft.scAccount == HOST_ACCOUNT) ||
            draft.hostName.trim().equals(HOST_NAME, ignoreCase = true)

        /** The preset a stored target reads as, by kind, flavour and endpoint host, and by [thing] for [HOSTED]. */
        fun of(target: UploadTarget?, thing: String?): UploadPreset? {
            target ?: return null
            return when (target.kind) {
                UploadKind.AZURE_SAS -> AZURE
                UploadKind.SOURCE_COOP -> if (isHosted(target, thing)) HOSTED else SOURCE_COOP
                UploadKind.S3 -> when (target.flavor) {
                    S3Flavor.AWS -> AWS
                    S3Flavor.GCS -> GCS
                    else -> {
                        val host = target.endpoint.orEmpty().substringAfter("://").substringBefore('/').substringBefore(':').lowercase()
                        HOST_SUFFIXES.firstOrNull { (suffix, _) -> host.endsWith(suffix) }?.second ?: CUSTOM
                    }
                }
                null -> null
            }
        }

        private val HOST_SUFFIXES = listOf(
            ".r2.cloudflarestorage.com" to R2,
            ".backblazeb2.com" to B2,
            ".wasabisys.com" to WASABI,
            ".digitaloceanspaces.com" to SPACES,
            ".your-objectstorage.com" to HETZNER,
        )
    }
}

/**
 * The secret values the owner typed, held by the card in memory only and handed over on Save. A
 * null value keeps the board's stored secret. `toString` never prints a value.
 */
class UploadSecrets(val keyId: String? = null, val secret: String? = null, val scKey: String? = null, val sas: String? = null) {
    operator fun get(field: UploadField): String? = when (field) {
        UploadField.KEY_ID -> keyId
        UploadField.SECRET -> secret
        UploadField.SC_KEY -> scKey
        UploadField.AZ_SAS -> sas
        else -> null
    }

    fun with(field: UploadField, value: String?): UploadSecrets = when (field) {
        UploadField.KEY_ID -> UploadSecrets(value, secret, scKey, sas)
        UploadField.SECRET -> UploadSecrets(keyId, value, scKey, sas)
        UploadField.SC_KEY -> UploadSecrets(keyId, secret, value, sas)
        UploadField.AZ_SAS -> UploadSecrets(keyId, secret, scKey, value)
        else -> this
    }

    fun applyTo(draft: UploadDraft): UploadDraft = draft.copy(keyId = keyId, secret = secret, scKey = scKey, sas = sas)

    override fun toString(): String = "UploadSecrets(${listOf("keyId" to keyId, "secret" to secret, "scKey" to scKey, "sas" to sas).joinToString { (k, v) -> "$k=${if (v == null) "keep" else "<redacted>"}" }})"
    override fun equals(other: Any?): Boolean = other is UploadSecrets && other.keyId == keyId && other.secret == secret && other.scKey == scKey && other.sas == sas
    override fun hashCode(): Int = listOf(keyId, secret, scKey, sas).hashCode()

    companion object {
        val NONE = UploadSecrets()
    }
}

/**
 * The open target form. [draft] never holds a secret, the card keeps those and hands them over on
 * Save. [checked] turns on the required field marks after a refused Save. [sourceAsked] is true once
 * the board asked for the original data link, and stays while the form is open.
 */
data class UploadForm(val preset: UploadPreset?, val draft: UploadDraft?, val checked: Boolean = false, val sourceAsked: Boolean = false)

/** How the last upload request ended, for the line under the card. */
enum class DeviceUploadResult {
    SAVED,
    NOT_CONFIRMED,
    FAILED,
    READ_FAILED,

    /** `ERROR` 12, [DeviceUploadState.rejected] names the field when the app knows it. */
    REJECTED,

    /** `ERROR` 7 `up-draft`, another phone or link is editing the target. */
    DRAFT_HELD,

    /** The link was LAN, or `ERROR` 13 `ble-only`. */
    NEEDS_BLUETOOTH,

    /** `ERROR` 13 `ble-auth`, the pairing mode is `none`. */
    NEEDS_PAIRING,

    /**
     * `ERROR` 12 naming a secret the request did not carry. The board dropped its stored keys, as after a
     * generic endpoint change over LAN or serial (firmware #284), so they go again over paired Bluetooth.
     */
    KEYS_NEEDED,
    TURNED_ON,
    TURNED_OFF,
    FORGOTTEN,
    RETRYING,
    TEST_TIMEOUT,
}

/**
 * The upload target of the sensor (firmware pages 8 to 12). [supported] is null until page 8
 * answered, false when the board has no upload and the card stays hidden. [test] is the last test
 * this screen started, while [testing] it polls page 11.
 */
data class DeviceUploadState(
    val supported: Boolean? = null,
    val working: Boolean = false,
    val stored: UploadTarget? = null,
    val status: UploadStatus? = null,
    val form: UploadForm? = null,
    val result: DeviceUploadResult? = null,
    val rejected: UploadField? = null,
    val testing: Boolean = false,
    val test: UploadTest? = null,
    /** The owner provider from the site, to tell a mirror from the first host. */
    val ownerProvider: String? = null,
    /** The Thing UUID of `INFO`, which [UploadPreset.HOSTED] needs. Null until known. */
    val thing: String? = null,
    /** The time the form's checks use, taken at refresh, open and Save. Shown ages tick on their own. */
    val nowEpochS: Long? = null,
    /**
     * A refresh failed, or the read back after an action did, so [stored] may not be the board's state.
     * The card asks for a refresh and keeps the switch off limits until one succeeds.
     */
    val stale: Boolean = false,
    /**
     * Counts the saves whose plan left for the board. The card drops the keys typed for one when it
     * changes, and keeps them after a save the phone stopped, so the owner fixes the field only.
     */
    val plansSent: Int = 0,
) {
    val hasTarget: Boolean get() = stored?.hasTarget == true && stored.complete == true

    /**
     * False only when the last read of both pages says the board does not upload ([uploadIsOff]). It decides
     * what the card says. Moving never trusts it and reads the pages again ([DeviceUploadController.refresh]).
     */
    val mayBeOn: Boolean get() = supported != false && (stale || !uploadIsOff(stored, status))

    /**
     * The board holds an S3 target without its keys. A commit from LAN, serial or a link that may not
     * carry keys that changes a generic endpoint erases them (firmware #284), and page 8 then reads
     * `complete` 0 with `key_id_set` and `secret_set` 0 until the keys come over paired Bluetooth.
     */
    val keysDropped: Boolean get() = stored?.let {
        it.hasTarget && it.complete == false && it.kind == UploadKind.S3 && it.s3?.keyIdSet == false && it.s3?.secretSet == false
    } == true

    /** The card warns of [keysDropped], unless the result line under it already says so. */
    val showsKeysDroppedWarning: Boolean get() = keysDropped && result != DeviceUploadResult.KEYS_NEEDED

    /** The card shows once the board offered upload, or when its first read failed and can be tried again. */
    val shown: Boolean get() = supported == true || (supported == null && result == DeviceUploadResult.READ_FAILED)

    /**
     * [stored] as the form's checks read it. A source.coop key belongs to one service account, so between
     * [UploadPreset.HOSTED] and another product the stored key counts as not set and is entered again.
     */
    val storedForForm: UploadTarget? get() {
        val moves = form?.preset?.kind == UploadKind.SOURCE_COOP && form.preset != UploadPreset.of(stored, thing)
        return if (moves) stored?.copy(sourceCoop = stored.sourceCoop?.copy(keySet = false)) else stored
    }

    /** Every problem of the form with the typed [secrets], the same check Save runs. */
    fun problems(secrets: UploadSecrets): Map<UploadField, UploadProblem> {
        val draft = form?.draft ?: return emptyMap()
        return UploadRequests.problems(secrets.applyTo(draft), storedForForm, ownerProvider, nowEpochS)
    }

    /** Whether the form starts a new target, so every key is entered again. */
    val startsFresh: Boolean get() = form?.draft?.let { UploadRequests.startsFresh(it, stored) } ?: true

    /** Whether the form asks for every key again, for a new provider or any other endpoint text. */
    val keysRenewed: Boolean get() = form?.draft?.let { UploadRequests.keysRenewed(it, stored) } ?: true

    /**
     * Whether the stored target holds [field], a secret the board reports only as set or not, and the
     * form may keep it.
     */
    fun secretStored(field: UploadField): Boolean = !keysRenewed && when (field) {
        UploadField.KEY_ID -> stored?.s3?.keyIdSet == true
        UploadField.SECRET -> stored?.s3?.secretSet == true
        UploadField.SC_KEY -> storedForForm?.sourceCoop?.keySet == true
        UploadField.AZ_SAS -> stored?.azure?.sasSet == true
        else -> false
    }

    /** Seconds from [nowS] until the stored SAS expires, null when the board did not say. Negative once expired. */
    fun sasLeftS(nowS: Long): Long? = stored?.azure?.sasExpiry?.let { it - nowS }
}

/** The SAS expiry warning shows from this many seconds before the end, 14 days. */
const val SAS_WARN_S = 14L * 86_400L

/** Whether this link may carry an upload secret now, bonded Bluetooth in pairing mode random or fixed. */
val DeviceConfigUiState.uploadSecretsAllowed: Boolean get() =
    overBle && snapshot.config?.config?.ble?.pairMode.let { it == PairMode.RANDOM || it == PairMode.FIXED }

/**
 * Whether page 8 and page 11 both say that upload is off. Page 11 says `off` only while `up.on` is 0, and
 * `no_target` when upload is on without a complete target. An unread page or an unknown answer is not off.
 */
internal fun uploadIsOff(target: UploadTarget?, status: UploadStatus?): Boolean = target?.on == false && status?.state == UploadState.OFF
