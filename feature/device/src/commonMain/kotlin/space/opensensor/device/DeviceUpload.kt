package space.opensensor.device

import space.opensensor.data.protocol.CaChange
import space.opensensor.data.protocol.CreateOnly
import space.opensensor.data.protocol.PairMode
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadProblem
import space.opensensor.data.protocol.UploadRequests
import space.opensensor.data.protocol.UploadRules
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
     * The place Walkthru.Earth gives a Thing in its store on source.coop, reached through its gateway. The app
     * fills in every value ([hostedDraft]), so the owner types the secret only. Its name is translated.
     */
    HOSTED(null, UploadKind.S3, region = "us-west-2", guide = "https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/hosting.md"),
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
     * [HOSTED] stays when the owner leaves it. Null for [HOSTED] while [thing] is not known. [page] is the page
     * of the owner, empty for none and null while it is not known.
     */
    fun applyTo(current: UploadDraft?, stored: UploadTarget?, thing: String?, page: String?): UploadDraft? {
        val held = stored?.takeIf { of(it, thing) == this }?.let(UploadDraft::of)
        if (this == HOSTED) {
            // The board keeps a certificate between two generic targets, and would trust only that one here.
            val ca = if (stored?.caSet == true) CaChange.Clear else CaChange.Keep
            return hostedDraft(thing, page ?: held?.sourceUrl)?.copy(ca = ca)
        }
        val base = UploadDraft(kind, flavor, region = region, style = style, createOnly = createOnly)
        if (current == null) return if (stored?.kind == kind && stored.flavor == flavor) (UploadDraft.of(stored) ?: base).withStore(this) else base
        if (isHosted(current, thing)) return held ?: base
        if (current.kind != kind || (kind == UploadKind.S3 && current.flavor != flavor)) return base
        return current.withStore(this).copy(endpoint = "", publicEndpoint = "")
    }

    private fun UploadDraft.withStore(p: UploadPreset) = copy(region = p.region.ifEmpty { region }, style = p.style, createOnly = p.createOnly)

    companion object {
        const val GUIDE = "https://github.com/walkthru-earth/opensensor-space-firmware/blob/main/docs/shared/upload-providers.md"

        /** The gateway that takes the uploads of hosted Things, as in `gateway/wrangler.toml` of opensensor-registry. */
        const val HOST_ENDPOINT = "https://upload.opensensor.space"

        /** The folder in the bucket that holds the `thing=<uuid>/` folder of each hosted Thing. */
        const val HOST_PREFIX = "opensensor-space/dev"
        private const val HOST_ACCOUNT = "walkthru-earth"

        /** Who hosts the files, as the Collection names it. [HOST_PAGE] is the product of Walkthru.Earth there. */
        private const val HOST_NAME = "Source Cooperative"
        private const val HOST_PAGE = "https://source.coop/$HOST_ACCOUNT/opensensor-space"

        /** The host name of an older target of that place. */
        private const val OLD_HOST_NAME = "Walkthru.Earth"

        /** The page of a hosted Thing whose owner has none, with its UUID after it. */
        private const val REGISTRY_ROW = "https://registry.opensensor.space/#"
        private val THING_UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")

        /** The presets the owner may pick, without [HOSTED] while [thing] is not known. */
        fun offered(thing: String?): List<UploadPreset> = entries.filter { it != HOSTED || hostedDraft(thing) != null }

        /**
         * The [HOSTED] target of [thing], the `INFO` Thing UUID, as `boardSettings` in `scripts/lib/hosting.mjs` of
         * walkthru-earth/opensensor-registry lists it. The original data link is [page], the page of the owner, or
         * the row of the Thing in the registry. The access key ID is the UUID and goes with the secret
         * ([DeviceUploadState.draftWith]). Null when [thing] is not a UUID in lower case.
         */
        fun hostedDraft(thing: String?, page: String? = null): UploadDraft? = thing?.takeIf(THING_UUID::matches)?.let { id ->
            UploadDraft(
                UploadKind.S3,
                S3Flavor.GENERIC,
                endpoint = HOST_ENDPOINT,
                publicEndpoint = UploadRules.SOURCE_COOP_URL,
                region = HOSTED.region,
                bucket = HOST_ACCOUNT,
                style = S3Style.PATH,
                prefix = HOST_PREFIX,
                hostName = HOST_NAME,
                hostUrl = HOST_PAGE,
                sourceUrl = page?.takeIf { it.isNotEmpty() && UploadRules.httpsLink(it) == null } ?: "$REGISTRY_ROW$id",
            )
        }

        /**
         * Whether [draft] holds the values of [hostedDraft]. The original data link may be any page but the row of
         * another Thing, as the owner may change theirs later. Save sets create only and the certificate right.
         */
        private fun isHosted(draft: UploadDraft, thing: String?): Boolean {
            if (draft.sourceUrl.startsWith(REGISTRY_ROW) && draft.sourceUrl != "$REGISTRY_ROW$thing") return false
            return draft.copy(createOnly = CreateOnly.AUTO, ca = CaChange.Keep) == hostedDraft(thing, draft.sourceUrl)
        }

        /** The domains of Walkthru.Earth. An earlier or later name of the gateway is under one of them. */
        private val HOST_DOMAINS = listOf("opensensor.space", "walkthru.earth", "walkthru-earth.workers.dev")

        private fun hostOf(url: String) = url.substringAfter("://").substringBefore('/').substringBefore(':').lowercase()

        private fun isOurs(url: String): Boolean = hostOf(url).let { host -> HOST_DOMAINS.any { host == it || host.endsWith(".$it") } }

        /** Whether [url] is a page in the account of Walkthru.Earth at source.coop. */
        private fun inOurAccount(url: String): Boolean = hostOf(url) == "source.coop" && url.substringAfter("://").split('/', '?', '#').getOrNull(1) == HOST_ACCOUNT

        /**
         * Whether [draft] uploads through the gateway of Walkthru.Earth, which has rules of its own. By a name of
         * its domains, or by the store that people then read at source.coop, so under any other name too.
         */
        fun atGateway(draft: UploadDraft): Boolean = draft.kind == UploadKind.S3 && draft.flavor == S3Flavor.GENERIC &&
            (isOurs(draft.endpoint) || (draft.bucket == HOST_ACCOUNT && draft.publicEndpoint == UploadRules.SOURCE_COOP_URL && hostOf(draft.endpoint) != hostOf(UploadRules.SOURCE_COOP_URL)))

        /** The same for a stored target. */
        fun atGateway(target: UploadTarget?): Boolean = target?.let(UploadDraft::of)?.let(::atGateway) == true

        /**
         * Whether [target] is a place of Walkthru.Earth, so its files are public under CC BY 4.0. It asks
         * for less than [HOSTED], since an owner can type the values of the place by hand. The name of the host
         * alone says nothing, as an owner with an account of their own at source.coop may give the same.
         */
        fun atWalkthru(target: UploadTarget?): Boolean = target?.let(UploadDraft::of)?.let(::atWalkthru) == true

        /** The same for a target that is not saved yet. */
        fun atWalkthru(draft: UploadDraft): Boolean = when (draft.kind) {
            UploadKind.SOURCE_COOP -> draft.scAccount == HOST_ACCOUNT
            UploadKind.S3 -> atGateway(draft) ||
                (draft.flavor == S3Flavor.GENERIC && draft.bucket == HOST_ACCOUNT && UploadRules.readsAtSourceCoop(draft.publicEndpoint, draft.endpoint))
            UploadKind.AZURE_SAS -> false
        } || isOurs(draft.hostUrl) || inOurAccount(draft.hostUrl) || draft.hostName.trim().equals(OLD_HOST_NAME, ignoreCase = true)

        /** The preset a stored target reads as, by kind, flavour and endpoint host, and by [thing] for [HOSTED]. */
        fun of(target: UploadTarget?, thing: String?): UploadPreset? {
            target ?: return null
            return when (target.kind) {
                UploadKind.AZURE_SAS -> AZURE
                UploadKind.SOURCE_COOP -> SOURCE_COOP
                UploadKind.S3 -> when (target.flavor) {
                    S3Flavor.AWS -> AWS
                    S3Flavor.GCS -> GCS
                    else -> if (UploadDraft.of(target)?.let { isHosted(it, thing) } == true) {
                        HOSTED
                    } else {
                        val host = hostOf(target.endpoint.orEmpty())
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

/** What the owner starts at the target the board holds. Each one lets files or test files go there. */
enum class UploadStart { ON, TEST, RETRY }

/**
 * What the owner has to say yes to before [start], for exactly the [target] the board said it holds. A [gap]
 * comes first and leads to the same question. [trips] is true for a sensor set to Moving whose target needs a second
 * yes, to publishing where it goes ([TripRule], [DeviceConfigDialog.PublishTrips]).
 */
data class UploadQuestion(val start: UploadStart, val target: UploadTarget, val gap: CollectionGap?, val trips: Boolean = false)

/**
 * Whether [start] at [target] waits for a yes. A turn on always does, for the license. At a place of
 * Walkthru.Earth, or one that could be, a test and a retry do too, as the board keeps no word on what its owner
 * agreed to.
 */
internal fun asksFirst(start: UploadStart, target: UploadTarget): Boolean = start == UploadStart.ON || UploadPreset.atWalkthru(target) || !target.placeKnown

/**
 * The one rule for where a sensor goes. It is set to Moving, or upload starts on a sensor set to Moving, only after
 * its target was read at that tap and is another place than one of Walkthru.Earth, or the owner ticked the notice for
 * exactly this target. A target that could not be read never gets here, so nothing is sent.
 */
internal enum class TripRule {
    MAY_GO,

    /** [DeviceConfigDialog.PublishTrips] comes first. */
    NEEDS_NOTICE,

    /** At the gateway with no GNSS receiver. Its files would carry no location, which is not for that place. */
    NO_RECEIVER,
    ;

    companion object {
        /**
         * [target] is null for a board that says it has no upload pages. One with upload says the same while it starts,
         * so that is no proof of another place. Neither is a target the app cannot place ([placeKnown]).
         */
        fun of(target: UploadTarget?, receiver: Boolean, ticked: Boolean): TripRule = when {
            UploadPreset.atGateway(target) && !receiver -> NO_RECEIVER
            ticked -> MAY_GO
            target == null || target.mayBeWalkthru -> NEEDS_NOTICE
            else -> MAY_GO
        }
    }
}

/**
 * Whether the app could read every value that tells whose place this is ([UploadPreset.atWalkthru]). False for a
 * kind it does not know. An older board has no `public_endpoint`, and the gateway takes none of those.
 */
internal val UploadTarget.placeKnown: Boolean get() = hostName != null && hostUrl != null && when (kind) {
    UploadKind.S3 -> s3?.flavor != null && (s3?.flavor != S3Flavor.GENERIC || (endpoint != null && s3?.bucket != null))
    UploadKind.SOURCE_COOP -> sourceCoop?.account != null
    UploadKind.AZURE_SAS -> true
    null -> false
}

/** A place of Walkthru.Earth, or one the app cannot place. A board with no target has neither. */
internal val UploadTarget.mayBeWalkthru: Boolean get() = UploadPreset.atWalkthru(this) || (hasTarget && !placeKnown)

/**
 * Whether [this] is the target the owner saw as [other]. Any value that changed since makes it another one. The app
 * cannot read the values of a kind it does not know, so there every commit since, page 8 `gen`, makes it another one.
 */
internal fun UploadTarget.sameAs(other: UploadTarget): Boolean {
    val mine = UploadDraft.of(this)
    return kindText == other.kindText && mine == UploadDraft.of(other) && (mine != null || gen == other.gen)
}

/** Why a sensor cannot take a place that Walkthru.Earth runs. The form names it instead of offering the place. */
enum class HostedRefusal {
    /** Page 9 has no `public_endpoint`, so the Collection would name the gateway, where nobody can read. */
    NEEDS_UPDATE,

    /** The app could not read whether the sensor is set to Fixed or Moving. */
    MOBILITY_UNKNOWN,

    /** Set to Moving with no GNSS receiver. Its files carry no location, so nobody could find them. */
    NO_RECEIVER,
    ;

    companion object {
        fun of(target: UploadTarget?, location: DeviceLocationState): HostedRefusal? = when {
            target?.publicEndpoint == null -> NEEDS_UPDATE
            location.mobility == null -> MOBILITY_UNKNOWN
            location.movingWithoutGnss -> NO_RECEIVER
            else -> null
        }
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

    /** Saved, and the same commit turned a running upload off, as the place needs a yes of its own. */
    SAVED_OFF,

    /** Nothing was sent. A test on the board waits or runs, and would write its files at the new place. */
    TEST_WAITS,

    /** Nothing was sent, as page 11 did not say whether a test waits. */
    TEST_UNKNOWN,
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

    /** Turned on at the owner's own storage, but the target could not be read back. Upload stays on. */
    ON_NOT_CONFIRMED,

    /** Turned on, but the target read back is not the one agreed to, or could not be read. So it is off again. */
    OFF_AGAIN,

    /** As [OFF_AGAIN], but the board did not take the turn off either. */
    MAY_BE_ON,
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
     * The card asks for a refresh and starts nothing until one succeeds. The switch still turns upload off.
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
     * What the switch shows, on also when nobody knows, so a tap always can turn upload off. Page 11 counts only
     * while the card is [stale], as it follows a turn off a moment later than page 8.
     */
    val switchOn: Boolean get() = stored != null && (stored.on != false || (stale && status?.state != null && status.state != UploadState.OFF))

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

    /**
     * Whether page 11 changes with no act of the owner, so an open card has to read it again. The state decides and not
     * `queued`, which can be 0 while the board still works. Page 11 follows `up.on` and `up.retry` only once the board
     * took them up, so upload that is on and reads `off`, and a stop right after a retry, count too.
     */
    val moves: Boolean get() = supported == true && !working && !testing && when (status?.state) {
        UploadState.UPLOADING, UploadState.BACKOFF, UploadState.WAIT_NETWORK, UploadState.WAIT_CLOCK, UploadState.WAIT_STORAGE -> true
        UploadState.OFF -> stored?.on == true
        UploadState.STOPPED -> result == DeviceUploadResult.RETRYING
        UploadState.IDLE, UploadState.NO_TARGET, null -> false
    }

    /** The card shows once the board offered upload, or when its first read failed and can be tried again. */
    val shown: Boolean get() = supported == true || (supported == null && result != null)

    /**
     * [stored] as the form's checks read it. A key of [UploadPreset.HOSTED] opens the folder of one Thing only,
     * and the board never says whose key it holds. So a move to or from the hosted place counts the stored keys
     * as not set, also when both have the endpoint of the gateway.
     */
    val storedForForm: UploadTarget? get() {
        val moves = form != null && (form.preset == UploadPreset.HOSTED) != (UploadPreset.of(stored, thing) == UploadPreset.HOSTED)
        return if (moves) stored?.copy(s3 = stored.s3?.copy(keyIdSet = false, secretSet = false)) else stored
    }

    /**
     * The draft of the form with the typed [secrets]. The access key ID of the hosted place is the Thing UUID, so
     * the app adds it whenever a secret goes, and whenever the board holds no ID to keep.
     */
    fun draftWith(secrets: UploadSecrets): UploadDraft? = form?.draft?.let(secrets::applyTo)?.let { draft ->
        if (form.preset != UploadPreset.HOSTED) draft else draft.copy(keyId = thing.takeIf { draft.secret != null || !secretStored(UploadField.KEY_ID) })
    }

    /** Every problem of the form with the typed [secrets], the same check Save runs. */
    fun problems(secrets: UploadSecrets): Map<UploadField, UploadProblem> {
        val draft = draftWith(secrets) ?: return emptyMap()
        return UploadRequests.problems(draft, storedForForm, ownerProvider, nowEpochS)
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
        UploadField.KEY_ID -> storedForForm?.s3?.keyIdSet == true
        UploadField.SECRET -> storedForForm?.s3?.secretSet == true
        UploadField.SC_KEY -> stored?.sourceCoop?.keySet == true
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
