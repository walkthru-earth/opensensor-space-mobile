package space.opensensor.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.test.testTimeSource
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.DeviceErrorException
import space.opensensor.data.ble.SecretNeedsBluetoothException
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.BleConfig
import space.opensensor.data.protocol.CaChange
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.CreateOnly
import space.opensensor.data.protocol.CreateOnlyOutcome
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.LocationConfig
import space.opensensor.data.protocol.Opcode
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.SourceCoopTarget
import space.opensensor.data.protocol.ThingConfig
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadPlan
import space.opensensor.data.protocol.UploadProblem
import space.opensensor.data.protocol.UploadRequests
import space.opensensor.data.protocol.UploadRules
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.protocol.UploadTest
import space.opensensor.data.protocol.UploadTestResult
import space.opensensor.data.protocol.UploadTestState
import space.opensensor.data.protocol.sha256Hex
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.upload_err_not_accepted
import space.opensensor.device.resources.upload_on_button
import space.opensensor.device.resources.upload_on_consent
import space.opensensor.device.resources.upload_on_consent_hosted
import space.opensensor.device.resources.upload_on_consent_moving
import space.opensensor.device.resources.upload_on_consent_moving_asked
import space.opensensor.device.resources.upload_retry
import space.opensensor.device.resources.upload_store_file_binds
import space.opensensor.device.resources.upload_store_test_binds
import space.opensensor.device.resources.upload_test
import space.opensensor.device.resources.upload_test_hosted_button
import space.opensensor.device.resources.upload_test_hosted_confirm
import space.opensensor.device.resources.upload_test_unknown_confirm
import space.opensensor.device.resources.upload_unknown_place
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import space.opensensor.settings.RefusedConfirmed
import kotlin.io.encoding.Base64
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Placeholders only, never a real key.
private const val KEY_ID = "EXAMPLEKEYID"
private const val SECRET = "example-secret-placeholder"
private const val SC_KEY = "sck_EXAMPLEKEYEXAMPLEKEYEXAMPLE00003Kr3e"
private const val THING = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
private const val NOW_S = 1_900_000_000L

private val info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", dict = "af5cb12e6541840adcf96908b8c48766f564d10306617aa93329a6cb86492b1c")

private fun snapshotConfig(pair: String) = ConfigSnapshot(
    config = DeviceConfig(ble = BleConfig(pair = pair, pinSet = 1, pinDefault = 0, bonds = 1, display = 1)),
    rebootRequired = false,
    rawJson = "{}",
    atEpochMs = 1L,
)

private fun error(code: ProtocolError, detail: String) = DeviceErrorException.of(Frame.Error(Opcode.SET_CONFIG, code.code, detail))

/** The place at the public network, as the owner could type it. */
internal const val HOST_ENDPOINT = "https://upload.opensensor.space"
internal const val HOST_PREFIX = "opensensor-space/dev"

/** A board with upload pages. It keeps a committed target only when a request carries `up.commit`. */
internal class UploadSource(transport: TransportKind = TransportKind.BLE, pair: String = "random") : DeviceConfigSource {
    override val snapshot = MutableStateFlow(
        DeviceConfigSnapshot(address = "AA", connection = ConnectionState.Ready(247), transport = transport, info = info, config = snapshotConfig(pair)),
    )
    override val notices = MutableSharedFlow<DeviceConfigNotice>(extraBufferCapacity = 8)

    /** Null is firmware without upload, page 8 `ERROR` 1. */
    var target: UploadTarget? = UploadTarget(on = false, complete = false, gen = 0)
    var status = UploadStatus(state = UploadState.OFF, collection = CollectionState.OK)

    /** Page 8 takes the request and never answers while set. */
    var targetSilent = false

    /** Page 8 answers with this while set, on every try. */
    var targetError: Exception? = null

    /** Holds each page 11 read until completed, when set. */
    var statusGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null
    var statusCalls = 0

    /** Page 11 fails to read while set. */
    var statusFails = false

    /** The owner site of pages 5 and 6, null on firmware without site keys. */
    var site: ThingSite? = null

    override suspend fun readSite(): ThingSite? = site

    /** `thing.mobility` of page 1, null on firmware without it. A write is kept, and [mobilitySent] holds each. */
    var mobility: ThingMobility? = null
    val mobilitySent = mutableListOf<String>()

    /** The board has a GNSS receiver, so page 1 reports its cell, empty with no fix. */
    var receiver = false
    var locationFails = false

    /** `location.cell` of page 1. */
    var cell = ""

    override suspend fun readLocation(): DeviceConfig? {
        if (locationFails) throw error(ProtocolError.BUSY, "busy")
        return mobility?.let { DeviceConfig(location = LocationConfig(cell = cell, resolution = 8, country = "", gnssCellText = "".takeIf { receiver }), thing = ThingConfig(mobility = it.wire)) }
    }

    override suspend fun writeLocation(patch: ConfigPatch): DeviceConfig? {
        mobilitySent += patch.encode()
        mobility = ThingMobility.entries.first { patch.encode() == "thing.mobility=${it.wire}\n" }
        return readLocation()
    }

    /** Keeps an Organisation, and page 11 `collection` then follows it, as the board does. */
    override suspend fun writeSite(patch: ConfigPatch): ThingSite? {
        val lines = patch.encode().lines().filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }
        lines["owner.provider"]?.let { provider ->
            site = site?.copy(provider = provider)
            status = status.copy(collection = if (provider.isEmpty()) CollectionState.NO_PROVIDER else CollectionState.OK)
        }
        return site
    }

    val sent = mutableListOf<Map<String, String>>()

    /** Whether each request reached a link held for a plan bound to Bluetooth, sent or refused. */
    val bluetoothOnly = mutableListOf<Boolean>()

    /** The links open now. A new request takes Wi-Fi first, as both phones order them. */
    val open = mutableListOf(transport)

    /** The link each request went out on. */
    val sentOn = mutableListOf<TransportKind>()

    /** Runs after each pick of the link a new request would take, with that link. */
    var afterPick: ((TransportKind?) -> Unit)? = null

    /** Runs after each request the board took, as a link that opens or closes mid plan. */
    var afterWrite: ((Map<String, String>) -> Unit)? = null

    /** The target reads after this many more fail, null never. */
    var readsBeforeFailure: Int? = null

    /** The next request whose keys hold this key fails with this error, before the board takes it. */
    var failOn: Pair<String, Exception>? = null

    /** The next request whose keys hold this key is taken by the board, then its answer never comes. */
    var silentOn: String? = null

    /**
     * The next [dropsLeft] requests whose keys hold this key go out as the phone turns response
     * notifications off and on. The board drops each unjudged with the draft, and no answer comes.
     */
    var droppedOn: String? = null
    var dropsLeft = 1

    /** Runs when a request is dropped, as the link changing with the resubscribe. */
    var onDrop: (() -> Unit)? = null

    /** The link each page 8 `gen` read of a plan went out on. */
    val genReads = mutableListOf<TransportKind>()

    /** Page 8 `gen` reads after this many more fail, null never. */
    var genReadsBeforeFailure: Int? = null

    /** The next page 8 `gen` reads that fail, then it answers again. */
    var genFailures = 0

    /** Statuses page 11 answers in turn after a test starts, the last one repeats. */
    var testStatuses: List<UploadStatus> = emptyList()
    private var statusReads = 0

    /** The board refuses each request that turns upload off while set. */
    var offFails = false

    /** The snapshot still says busy after the next target reads, as on a phone right after a read of its own. */
    var busyAfterRead = false

    /** Runs before each read of the target. */
    var beforeTargetRead: () -> Unit = {}

    override suspend fun readUploadTarget(): UploadTarget? {
        beforeTargetRead()
        if (busyAfterRead) snapshot.value = snapshot.value.copy(busy = true)
        if (targetSilent) kotlinx.coroutines.awaitCancellation()
        targetError?.let { throw it }
        readsBeforeFailure?.let { left ->
            if (left <= 0) throw error(ProtocolError.BUSY, "busy")
            readsBeforeFailure = left - 1
        }
        return target
    }
    override suspend fun readUploadStatus(): UploadStatus {
        statusCalls++
        statusGate?.await()
        if (statusFails) throw error(ProtocolError.BUSY, "busy")
        // A new object for each answer, as each one is parsed anew. The state keeps the old object when both are equal.
        if (testStatuses.isEmpty()) return status.copy()
        return testStatuses[minOf(statusReads++, testStatuses.lastIndex)].copy()
    }

    /** The reads of page 11 for a card left open, and what holds each until completed, when set. */
    var peeks = 0
    var peekGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    /** The platform found the link in use, or the read failed. */
    var peekRefused = false
    var peekFails = false

    override suspend fun peekUploadStatus(): UploadStatus? {
        peeks++
        val answer = status
        peekGate?.await()
        if (peekFails) throw error(ProtocolError.BUSY, "busy")
        return answer.copy().takeUnless { peekRefused }
    }

    /** How often the phone set the clock of the board, and whether the board takes that. */
    var clockSets = 0
    var takesClock = true

    override suspend fun setClock(): Boolean {
        if (takesClock) clockSets++
        return takesClock
    }

    /** Page 8 is read for its `gen` alone, and finds the link in use while [genPeeksRefused]. */
    var genPeeks = 0
    var genPeeksRefused = false

    override suspend fun peekUploadGen(): Long? {
        genPeeks++
        return target?.gen.takeUnless { genPeeksRefused }
    }

    /** Holds each write until completed, when set. */
    var gate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    override suspend fun <T> onUploadLink(bluetoothOnly: Boolean, block: suspend (UploadLink) -> T): T {
        val pick = {
            val link = if (bluetoothOnly) open.firstOrNull { it == TransportKind.BLE } else open.minByOrNull { if (it == TransportKind.LAN) 0 else 1 }
            afterPick?.invoke(link)
            link
        }
        val held = pick() ?: if (bluetoothOnly) throw SecretNeedsBluetoothException(TransportKind.LAN) else throw IllegalStateException("link busy")
        return block(boundUploadLink(held, { pick() }, { kind -> readGen(kind) }) { kind, patch -> write(kind, patch, bluetoothOnly) })
    }

    /** Holds each page 8 `gen` read until completed, when set. */
    var genGate: kotlinx.coroutines.CompletableDeferred<Unit>? = null

    private suspend fun readGen(kind: TransportKind): Long? {
        genGate?.await()
        if (kind !in open) throw IllegalStateException("closed")
        genReadsBeforeFailure?.let { left ->
            if (left <= 0) throw IllegalStateException("no answer")
            genReadsBeforeFailure = left - 1
        }
        if (genFailures > 0) {
            genFailures--
            throw IllegalStateException("no answer")
        }
        genReads += kind
        return target?.gen
    }

    private suspend fun write(kind: TransportKind, patch: ConfigPatch, bluetoothOnly: Boolean) {
        this.bluetoothOnly += bluetoothOnly
        gate?.await()
        if (kind !in open) throw IllegalStateException("closed")
        val lines = patch.encode().lines().filter { it.isNotEmpty() }.associate { it.substringBefore('=') to it.substringAfter('=') }
        if (offFails && lines[ConfigFields.UP_ON] == "0") throw IllegalStateException("no answer")
        failOn?.let { (key, e) ->
            if (key in lines) {
                failOn = null
                throw e
            }
        }
        if (patch.carriesSecret && kind != TransportKind.BLE) throw SecretNeedsBluetoothException(kind)
        sent += lines
        sentOn += kind
        droppedOn?.let { key ->
            if (key in lines) {
                if (--dropsLeft <= 0) droppedOn = null
                draft.clear()
                draftCa = null
                onDrop?.invoke()
                throw IllegalStateException("no answer")
            }
        }
        val gen = target?.gen ?: 0
        if (ConfigFields.UP_DISCARD in lines) {
            draft.clear()
            draftCa = null
        } else {
            draft += lines.filterKeys { it.startsWith("up.") && it !in ConfigFields.SECRET_KEYS }
            lines[ConfigFields.UP_CA]?.let { draftCa = it }
            lines[ConfigFields.UP_CA_ADD]?.let { draftCa = (draftCa ?: "") + it }
        }
        if (ConfigFields.UP_COMMIT in lines) {
            draftCa?.let { b64 -> caSha = if (b64.isEmpty()) "" else ParquetVerify.sha256Hex(Base64.decode(b64)).take(16) }
            // A commit leaves `up.on` as it was.
            target = committed(draft, gen + 1).copy(on = target?.on == true)
            draft.clear()
            draftCa = null
        }
        lines[ConfigFields.UP_ON]?.let { target = target?.copy(on = it == "1") }
        if (ConfigFields.UP_FORGET in lines) target = UploadTarget(on = false, complete = false, gen = gen + 1)
        afterWrite?.invoke(lines)
        silentOn?.let { key ->
            if (key in lines) {
                silentOn = null
                throw IllegalStateException("no answer")
            }
        }
    }

    /** The open draft's non secret values, by key. */
    private val draft = mutableMapOf<String, String>()

    /** The open draft's CA in base64, null when the draft keeps the stored one. */
    private var draftCa: String? = null

    /** `ca_sha256` of the committed CA, empty without one. */
    private var caSha = ""

    /** The target a commit of [v] stores, its keys set. */
    private fun committed(v: Map<String, String>, gen: Long) = UploadTarget(
        on = false,
        kind = UploadKind.of(v[ConfigFields.UP_KIND]) ?: UploadKind.S3,
        complete = true,
        gen = gen,
        createOnly = CreateOnly.of(v[ConfigFields.UP_CREATE_ONLY]),
        caSet = caSha.isNotEmpty(),
        caSha256 = caSha,
        s3 = S3Target(
            flavor = S3Flavor.of(v[ConfigFields.UP_S3_FLAVOR]),
            region = v[ConfigFields.UP_S3_REGION],
            bucket = v[ConfigFields.UP_S3_BUCKET],
            style = S3Style.of(v[ConfigFields.UP_S3_STYLE]),
            httpLan = v[ConfigFields.UP_S3_HTTP_LAN] == "1",
            keyIdSet = true,
            secretSet = true,
        ).takeIf { v[ConfigFields.UP_KIND] != UploadKind.SOURCE_COOP.wire },
        sourceCoop = SourceCoopTarget(
            account = v[ConfigFields.UP_SC_ACCOUNT],
            product = v[ConfigFields.UP_SC_PRODUCT],
            serviceAccount = v[ConfigFields.UP_SC_SERVICE_ACCOUNT],
            keySet = true,
        ).takeIf { v[ConfigFields.UP_KIND] == UploadKind.SOURCE_COOP.wire },
        endpoint = v[ConfigFields.UP_ENDPOINT],
        publicEndpoint = target?.publicEndpoint?.let { v[ConfigFields.UP_PUBLIC_ENDPOINT].orEmpty() },
        prefix = v[ConfigFields.UP_PREFIX],
        sourceUrl = v[ConfigFields.UP_SOURCE_URL],
        hostName = v[ConfigFields.UP_HOST_NAME],
        hostUrl = v[ConfigFields.UP_HOST_URL],
    )

    /** Another link's commit of an AWS target in bucket [bucket], as when this phone held no draft. */
    fun commitFromAnotherLink(bucket: String) {
        target = committed(mapOf(ConfigFields.UP_S3_FLAVOR to "aws", ConfigFields.UP_S3_BUCKET to bucket, ConfigFields.UP_PREFIX to "dev"), (target?.gen ?: 0) + 1)
    }

    override fun refreshConfig() = Unit
    override fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange) = Unit
    override fun reboot() = Unit
    override fun scanWifi() = Unit
    override fun clearWifiScan() = Unit
    override fun fetchToken() = Unit
    override fun rotateToken() = Unit
    override fun clearBonds() = Unit
    override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot = error("unused")
    override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) = Unit
    override fun reconnect() = Unit
    override fun reconnectOverBluetooth() = Unit
}

@OptIn(ExperimentalCoroutinesApi::class)
class DeviceUploadControllerTest {
    init {
        Metrics.install(emptyList())
    }

    private fun TestScope.controller(source: UploadSource, level: DetailLevel = DetailLevel.DETAILED): DeviceConfigController {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return DeviceConfigController(scope, source, MutableStateFlow(level), templates = MutableStateFlow(emptyList()), nowEpochS = { NOW_S }, time = testTimeSource)
    }

    private fun TestScope.notices(c: DeviceConfigController): MutableList<DeviceConfigNotice> {
        val out = mutableListOf<DeviceConfigNotice>()
        backgroundScope.launch(UnconfinedTestDispatcher(testScheduler)) { c.notices.collect { out += it } }
        return out
    }

    /** The question about the target the board holds now. */
    private fun consent(start: UploadStart, source: UploadSource) = DeviceConfigDialog.UploadConsent(start, checkNotNull(source.target))

    /** Opens the form on AWS with a bucket and prefix typed. */
    private fun DeviceConfigController.awsForm() {
        openUploadForm()
        chooseUploadPreset(UploadPreset.AWS)
        editUpload(UploadField.BUCKET, "things")
        editUpload(UploadField.PREFIX, "dev")
    }

    private val keys = UploadSecrets(keyId = KEY_ID, secret = SECRET)

    /** A stored target whose prefix the form changed, so Save sends one plan without a key. */
    private fun DeviceConfigController.prefixEditedWithoutKeys(source: UploadSource) {
        awsForm()
        saveUpload(keys)
        openUploadForm()
        editUpload(UploadField.PREFIX, "dev2")
        source.sent.clear()
        source.sentOn.clear()
        source.genReads.clear()
    }

    /**
     * Saves the AWS target with its keys, then opens it again with a long CA replaced. Its plan holds
     * no key and takes several requests, the first CA part in the draft and each add alone.
     */
    private fun DeviceConfigController.caReplaceForm(source: UploadSource) {
        awsForm()
        saveUpload(keys)
        source.sent.clear()
        source.sentOn.clear()
        source.bluetoothOnly.clear()
        openUploadForm()
        editUploadCa(CaChange.Replace("-----BEGIN CERTIFICATE-----\n${"TUlJQkV4YW1wbGVPbmx5".repeat(40)}\n-----END CERTIFICATE-----\n"))
    }

    private fun movingSource(on: Boolean = false) = UploadSource().apply {
        target = generic(keys = true).copy(on = on)
        status = UploadStatus(state = if (on) UploadState.IDLE else UploadState.OFF, collection = CollectionState.OK)
        mobility = ThingMobility.FIXED
    }

    /** One tap on Moving, with time for a board that never answers. True when the owner is asked, and then nothing is sent. */
    private fun TestScope.movingAsks(c: DeviceConfigController, source: UploadSource): Boolean {
        val sent = source.mobilitySent.size
        c.saveMobility(ThingMobility.MOVING)
        advanceTimeBy(60_000)
        assertFalse(c.state.value.location.working, "the choice is free again")
        assertFalse(c.state.value.upload.working)
        val asks = c.dialog.value == DeviceConfigDialog.MovingWhileUploading(checkNotNull(source.target))
        assertEquals(if (asks) sent else sent + 1, source.mobilitySent.size, "asked $asks")
        return asks
    }

    private enum class Page { ON, OFF, FAILED, SILENT }

    /**
     * [MISSING] is what the contract says a build without upload answers, `ERROR` 1 `page`. A board with upload
     * says the same while it starts, so it proves nothing. [JSON] is `ERROR` 1 of a board that has the page
     * and could not write it.
     */
    private enum class Page8 { ON, OFF, FAILED, SILENT, MISSING, JSON }

    private fun UploadSource.answer(page8: Page8, page11: Page) {
        target = if (page8 == Page8.MISSING) null else generic(keys = true).copy(on = page8 == Page8.ON)
        targetError = if (page8 == Page8.JSON) error(ProtocolError.MALFORMED_REQUEST, "json") else null
        readsBeforeFailure = if (page8 == Page8.FAILED) 0 else null
        targetSilent = page8 == Page8.SILENT
        status = UploadStatus(state = if (page11 == Page.ON) UploadState.IDLE else UploadState.OFF, collection = CollectionState.OK)
        statusFails = page11 == Page.FAILED
        statusGate = if (page11 == Page.SILENT) kotlinx.coroutines.CompletableDeferred() else null
    }

    /**
     * Every answer of page 8 and page 11 at the tap on Moving, after each answer they gave before it. Two fresh answers
     * that say off at the owner's own store send it at once. A target that was not read sends nothing and asks nothing.
     * A board that says it has no upload pages shows the notice, as one that still starts says the same.
     */
    @Test
    fun movingFollowsOnlyWhatTheTargetSaysAtTheTap() = runTest {
        for (before8 in Page8.entries) {
            for (before11 in Page.entries) {
                for (page8 in Page8.entries) {
                    for (page11 in Page.entries) {
                        val case = "before $before8 $before11, at the tap $page8 $page11"
                        val source = movingSource().apply { answer(before8, before11) }
                        val c = controller(source)
                        // A first read that never ends is still under way at the tap, so no target can be read.
                        val hadPages = before8 == Page8.ON || before8 == Page8.OFF
                        val reading = before8 == Page8.SILENT || (hadPages && before11 == Page.SILENT)
                        advanceTimeBy(60_000)
                        assertEquals(reading, c.state.value.upload.working, case)
                        source.answer(page8, page11)
                        // Once a link showed the pages, a board that has none any more is a failed read.
                        val read = !reading && (page8 == Page8.ON || page8 == Page8.OFF || (page8 == Page8.MISSING && !hadPages))
                        val question = when {
                            !read -> null
                            page8 == Page8.MISSING -> DeviceConfigDialog.PublishTrips(null)
                            page8 == Page8.OFF && page11 == Page.OFF -> null
                            else -> DeviceConfigDialog.MovingWhileUploading(checkNotNull(source.target))
                        }
                        c.saveMobility(ThingMobility.MOVING)
                        advanceTimeBy(60_000)
                        assertEquals(question, c.dialog.value, case)
                        assertEquals(if (read && question == null) 1 else 0, source.mobilitySent.size, case)
                        assertEquals(!read, c.state.value.location.result == DeviceLocationResult.UPLOAD_UNREAD, case)
                        assertFalse(c.state.value.location.working, case)
                        question ?: continue
                        // One yes sends it while the target is the one of the question, whatever page 11 answers.
                        c.confirm()
                        advanceTimeBy(60_000)
                        assertEquals(null, c.dialog.value, case)
                        assertEquals(1, source.mobilitySent.size, case)
                    }
                }
            }
        }
    }

    /** `no_target` is on without a complete target, and a state of a later version is not known. */
    @Test
    fun onlyTheStateOffOfPage11CountsAsOff() = runTest {
        for (state in UploadState.entries + null) {
            val source = movingSource()
            val c = controller(source)
            source.status = UploadStatus(state = state)
            assertEquals(state != UploadState.OFF, movingAsks(c, source), "$state")
        }
        val source = movingSource()
        val c = controller(source)
        source.target = generic(keys = true).copy(on = null)
        assertTrue(movingAsks(c, source), "page 8 without up.on")
    }

    /** The same wrong answer again is no better than the first, on a tap or on the card's Try again. */
    @Test
    fun anAnswerThatOnlyLooksLikeMissingPagesSendsNothingHoweverOftenItComes() = runTest {
        for (page8 in listOf(Page8.MISSING, Page8.JSON)) {
            for (seen in listOf(true, false)) {
                val source = movingSource(on = true)
                if (!seen) source.answer(page8, Page.ON)
                val c = controller(source)
                advanceTimeBy(60_000)
                source.answer(page8, Page.ON)
                repeat(3) {
                    c.saveMobility(ThingMobility.MOVING)
                    advanceTimeBy(60_000)
                    val notice = page8 == Page8.MISSING && !seen
                    assertEquals(if (notice) DeviceConfigDialog.PublishTrips(null) else null, c.dialog.value, "$page8, seen $seen, tap $it")
                    if (!notice) assertEquals(DeviceLocationResult.UPLOAD_UNREAD, c.state.value.location.result)
                    assertEquals(emptyList(), source.mobilitySent)
                    c.dismiss()
                    c.onAction(DeviceConfigAction.UploadRetryRead)
                    advanceTimeBy(60_000)
                }
                // The card of a board that showed the pages stays, and says that it could not read them.
                if (seen) assertTrue(c.state.value.upload.shown && c.state.value.upload.stale, "$page8")
                if (!seen) assertEquals(page8 == Page8.JSON, c.state.value.upload.shown, "a card only when the page may be there")
            }
        }
    }

    /** What the last link answers late says nothing about the new one, so it neither sends nor asks. */
    @Test
    fun aCheckOfTheLastLinkDoesNothingOnTheNextOne() = runTest {
        for (state in listOf(UploadState.OFF, UploadState.IDLE)) {
            val source = movingSource()
            val c = controller(source)
            val open = source.snapshot.value
            val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
            source.statusGate = gate
            c.saveMobility(ThingMobility.MOVING)
            source.snapshot.value = open.copy(connection = ConnectionState.Disconnected)
            source.statusGate = null
            source.snapshot.value = open
            assertEquals(false, c.state.value.upload.stored?.on, "the new link is read")
            source.status = UploadStatus(state = state)
            gate.complete(Unit)
            advanceTimeBy(60_000)
            assertEquals(emptyList(), source.mobilitySent, "$state")
            assertEquals(null, c.dialog.value, "$state")
            assertEquals(ThingMobility.FIXED, c.state.value.location.mobility)
        }
    }

    /** Back to a fixed area shares less, so it never asks and reads nothing first. */
    @Test
    fun fixedIsSentAtOnce() = runTest {
        val source = movingSource(on = true).apply { mobility = ThingMobility.MOVING }
        val c = controller(source)
        source.targetSilent = true
        c.saveMobility(ThingMobility.FIXED)
        assertEquals(null, c.dialog.value)
        assertEquals(ThingMobility.FIXED, c.state.value.location.mobility)
    }

    /** The board refused for missing keys, so its target is not the one read before, and page 8 then fails. */
    @Test
    fun aFailedReadAfterAKeysRefusalLeavesTheUploadUnknown() = runTest {
        for (save in listOf(true, false)) {
            val source = movingSource()
            val c = controller(source)
            val refusal = error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_S3_KEY_ID)
            if (save) {
                c.openUploadForm()
                c.editUpload(UploadField.PREFIX, "field")
                source.failOn = ConfigFields.UP_COMMIT to refusal
                source.readsBeforeFailure = 0
                c.saveUpload(UploadSecrets.NONE)
            } else {
                c.setUploadOn(true)
                source.failOn = ConfigFields.UP_ON to refusal
                // The confirm reads the target before it sends.
                source.readsBeforeFailure = 1
                c.confirm()
            }
            assertEquals(DeviceUploadResult.KEYS_NEEDED, c.state.value.upload.result, "save $save")
            assertTrue(c.state.value.upload.stale, "save $save")
            assertTrue(c.state.value.upload.mayBeOn, "save $save")
            c.saveMobility(ThingMobility.MOVING)
            advanceTimeBy(60_000)
            assertEquals(DeviceLocationResult.UPLOAD_UNREAD, c.state.value.location.result, "save $save")
            assertEquals(emptyList(), source.mobilitySent, "save $save")
        }
    }

    /** Another phone turned upload on, and this one read page 11 alone. The older page 8 does not win. */
    @Test
    fun aPage11ThatSaysOnWinsOverAnOlderPage8() = runTest {
        val source = movingSource()
        val c = controller(source)
        source.status = UploadStatus(state = UploadState.IDLE, collection = CollectionState.OK)
        c.setUploadOn(true)
        c.dismiss()
        assertEquals(false, c.state.value.upload.stored?.on)
        assertTrue(c.state.value.upload.mayBeOn)
        assertTrue(movingAsks(c, source))
    }

    /** The card's note and switch follow the last read, and a good one clears them. */
    @Test
    fun aFailedRefreshMakesTheUploadUnknownUntilTheNextGoodOne() = runTest {
        for (page11 in listOf(false, true)) {
            val source = movingSource().apply { mobility = ThingMobility.MOVING }
            val c = controller(source)
            assertFalse(c.state.value.mayUploadATrack)
            if (page11) source.statusFails = true else source.readsBeforeFailure = 0
            c.onAction(DeviceConfigAction.UploadRetryRead)
            // Past the tries of a busy board.
            advanceTimeBy(60_000)
            assertEquals(DeviceUploadResult.READ_FAILED, c.state.value.upload.result)
            assertTrue(c.state.value.upload.stale)
            assertTrue(c.state.value.mayUploadATrack, "the card says so while nobody knows")
            source.statusFails = false
            source.readsBeforeFailure = null
            c.onAction(DeviceConfigAction.UploadRetryRead)
            assertFalse(c.state.value.upload.stale)
            assertFalse(c.state.value.mayUploadATrack)
        }
    }

    /** A link that closes during the check sends nothing and asks nothing. The next tap checks again. */
    @Test
    fun aLinkLostDuringTheCheckSendsNothing() = runTest {
        val source = movingSource()
        val c = controller(source)
        val open = source.snapshot.value
        source.statusGate = kotlinx.coroutines.CompletableDeferred()
        c.saveMobility(ThingMobility.MOVING)
        // A second tap while the board is asked changes nothing.
        c.saveMobility(ThingMobility.MOVING)
        source.snapshot.value = open.copy(connection = ConnectionState.Disconnected)
        source.statusGate?.complete(Unit)
        advanceTimeBy(60_000)
        assertEquals(null, c.dialog.value)
        assertEquals(emptyList(), source.mobilitySent)
        source.snapshot.value = open
        assertFalse(c.state.value.location.working)
        assertFalse(movingAsks(c, source))
    }

    @Test
    fun aLostLinkClosesTheMovingQuestion() = runTest {
        val source = UploadSource().apply {
            target = generic(keys = true).copy(on = true)
            mobility = ThingMobility.FIXED
        }
        val c = controller(source)
        c.saveMobility(ThingMobility.MOVING)
        assertEquals(DeviceConfigDialog.MovingWhileUploading(checkNotNull(source.target)), c.dialog.value)
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        assertEquals(null, c.dialog.value)
        c.confirm()
        assertEquals(emptyList(), source.mobilitySent)
    }

    /** Each notice and the question without a receiver stand for what the last link said. */
    @Test
    fun aLostLinkClosesTheNoticeAboutTheTrips() = runTest {
        for (receiver in listOf(true, false)) {
            val source = hostedSource().apply {
                this.receiver = receiver
                target = hostedTarget
            }
            val c = controller(source)
            c.saveMobility(ThingMobility.MOVING)
            assertEquals(if (receiver) DeviceConfigDialog.PublishTrips(source.target) else DeviceConfigDialog.MovingWithoutGps, c.dialog.value)
            val shown = c.dialog.value
            source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
            assertNull(c.dialog.value, "$receiver")
            c.confirm(shown)
            advanceTimeBy(60_000)
            assertEquals(emptyList(), source.mobilitySent)
        }
        val source = movingHosted(on = true)
        val c = controller(source)
        c.retryUpload()
        c.confirm()
        assertTrue(c.dialog.value is DeviceConfigDialog.PublishTrips)
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        assertNull(c.dialog.value)
        assertTrue(source.sent.isEmpty())
    }

    @Test
    fun aBoardWithoutUploadShowsNoCard() = runTest {
        val source = UploadSource().apply { target = null }
        val c = controller(source)
        assertEquals(false, c.state.value.upload.supported)
        assertFalse(DeviceSection.Upload in c.state.value.sections)
    }

    @Test
    fun aBoardWithUploadShowsTheCardOffWithNoTarget() = runTest {
        val c = controller(UploadSource())
        val upload = c.state.value.upload
        assertEquals(true, upload.supported)
        assertFalse(upload.hasTarget)
        assertEquals(UploadState.OFF, upload.status?.state)
        assertTrue(DeviceSection.Upload in c.state.value.sections)
    }

    @Test
    fun saveSendsTheDraftThenTheKeysWithTheCommitAndReadsBack() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        val last = source.sent.last()
        assertEquals("1", last[ConfigFields.UP_COMMIT])
        assertEquals(KEY_ID, last[ConfigFields.UP_S3_KEY_ID])
        assertEquals(listOf(ConfigFields.UP_KIND, ConfigFields.UP_S3_FLAVOR), source.sent.first().keys.take(2))
        // A key never rides a request before the commit.
        source.sent.dropLast(1).forEach { assertTrue(ConfigFields.UP_S3_SECRET !in it) }
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.SAVED, upload.result)
        assertNull(upload.form)
        assertTrue(upload.hasTarget)
        assertFalse(upload.toString().contains(SECRET))
        assertFalse(upload.toString().contains(KEY_ID))
    }

    @Test
    fun keysOverWifiAreNotSentAndAskForBluetooth() = runTest {
        val source = UploadSource(transport = TransportKind.LAN)
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        assertTrue(source.sent.isEmpty())
        assertEquals(DeviceUploadResult.NEEDS_BLUETOOTH, c.state.value.upload.result)
    }

    @Test
    fun keysWithPairingNoneAreNotSent() = runTest {
        val source = UploadSource(pair = "none")
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        assertTrue(source.sent.isEmpty())
        assertEquals(DeviceUploadResult.NEEDS_PAIRING, c.state.value.upload.result)
    }

    @Test
    fun anIncompleteFormSendsNothingAndMarksItsFields() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.AWS)
        c.saveUpload(UploadSecrets.NONE)
        assertTrue(source.sent.isEmpty())
        val upload = c.state.value.upload
        assertEquals(true, upload.form?.checked)
        assertTrue(UploadField.BUCKET in upload.problems(UploadSecrets.NONE))
        assertTrue(UploadField.KEY_ID in upload.problems(UploadSecrets.NONE))
    }

    @Test
    fun aRefusedCommitDiscardsTheDraftAndNamesTheField() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.failOn = ConfigFields.UP_COMMIT to error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_S3_SECRET)
        c.saveUpload(keys)
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.REJECTED, upload.result)
        assertEquals(UploadField.SECRET, upload.rejected)
        assertTrue(upload.form != null)
        assertFalse(upload.hasTarget)
    }

    /** A committed generic S3 target, with its keys or with the keys the board dropped (firmware #284). */
    private fun generic(keys: Boolean) = UploadTarget(
        on = false,
        kind = UploadKind.S3,
        kindText = "s3",
        complete = keys,
        gen = if (keys) 1 else 2,
        s3 = S3Target(flavor = S3Flavor.GENERIC, region = "eu-central-1", bucket = "things", style = S3Style.PATH, httpLan = false, keyIdSet = keys, secretSet = keys),
        endpoint = "https://s3.eu-central-1.wasabisys.com",
        prefix = "dev",
        hostName = "",
        hostUrl = "",
    )

    @Test
    fun aTargetWhoseKeysTheBoardDroppedAsksForThemOverBluetooth() = runTest {
        val source = UploadSource(transport = TransportKind.LAN).apply { target = generic(keys = false) }
        val c = controller(source)
        val upload = c.state.value.upload
        assertTrue(upload.keysDropped)
        assertTrue(upload.showsKeysDroppedWarning)
        assertFalse(upload.hasTarget)
        c.openUploadForm()
        val form = c.state.value.upload
        assertEquals(S3Flavor.GENERIC, form.form?.draft?.flavor)
        assertFalse(form.secretStored(UploadField.KEY_ID))
        assertEquals(UploadProblem.REQUIRED, form.problems(UploadSecrets.NONE)[UploadField.KEY_ID])
        assertEquals(UploadProblem.REQUIRED, form.problems(UploadSecrets.NONE)[UploadField.SECRET])
        assertFalse(c.saveUpload(keys))
        assertTrue(source.sent.isEmpty())
        assertEquals(DeviceUploadResult.NEEDS_BLUETOOTH, c.state.value.upload.result)

        assertFalse(DeviceUploadState(stored = generic(keys = true)).keysDropped)
        assertFalse(DeviceUploadState(stored = generic(keys = true)).showsKeysDroppedWarning)
        assertFalse(DeviceUploadState(stored = UploadTarget(on = false, complete = false, gen = 0)).keysDropped)
    }

    /**
     * Firmware #284. Another link changed the generic endpoint over LAN after this phone read page 8,
     * so the board dropped the keys. Over bonded Bluetooth it keeps the endpoint and finds no stored
     * key, so it refuses a commit that keeps them with `ERROR` 12 `up.s3.key_id`.
     */
    @Test
    fun aCommitRefusedForKeysItDidNotCarryReadsTheTargetAgainAndAsksForThemOverBluetooth() = runTest {
        val source = UploadSource().apply { target = generic(keys = true) }
        val c = controller(source)
        c.openUploadForm()
        c.editUpload(UploadField.PREFIX, "field")
        source.target = generic(keys = false)
        source.failOn = ConfigFields.UP_COMMIT to error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_S3_KEY_ID)
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.KEYS_NEEDED, upload.result)
        assertEquals(UploadField.KEY_ID, upload.rejected)
        assertTrue(upload.keysDropped)
        assertEquals(UploadProblem.REQUIRED, upload.problems(UploadSecrets.NONE)[UploadField.KEY_ID])
        assertFalse(upload.showsKeysDroppedWarning, "the result line says it")
        assertEquals("field", upload.form?.draft?.prefix)
    }

    /**
     * The same refusal when the owner renews only the secret and keeps the key id. The board names
     * the key id, which the request did not carry, so it is still [DeviceUploadResult.KEYS_NEEDED].
     */
    @Test
    fun aRefusalOfTheKeptKeyIdWhenOnlyTheSecretWasSentAsksForTheKeys() = runTest {
        val source = UploadSource().apply { target = generic(keys = true) }
        val c = controller(source)
        c.openUploadForm()
        assertTrue(c.state.value.upload.secretStored(UploadField.KEY_ID))
        val stopped = UploadStatus(state = UploadState.STOPPED, err = UploadError.CONFIG)
        source.target = generic(keys = false)
        source.status = stopped
        source.failOn = ConfigFields.UP_COMMIT to error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_S3_KEY_ID)
        assertTrue(c.saveUpload(UploadSecrets(secret = SECRET)))
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.KEYS_NEEDED, upload.result)
        assertEquals(UploadField.KEY_ID, upload.rejected)
        assertTrue(upload.keysDropped)
        assertEquals(stopped, upload.status)
        assertFalse(upload.secretStored(UploadField.KEY_ID))
    }

    private fun noSource() = UploadStatus(state = UploadState.IDLE, collection = CollectionState.NO_SOURCE_URL)

    @Test
    fun aFailedReadAfterAStorageSaveDropsTheOldCollection() = runTest {
        val source = UploadSource().apply {
            target = generic(keys = true)
            status = noSource()
        }
        val c = controller(source)
        c.openUploadForm()
        c.editUpload(UploadField.SOURCE_URL, "https://example.org/data")
        source.statusFails = true
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.SAVED, upload.result)
        assertEquals(UploadState.IDLE, upload.status?.state)
        assertNull(upload.status?.collection, "the answer belongs to the settings before the save")
    }

    @Test
    fun aFailedReadAfterTheBoardAsksForItsKeysDropsTheOldCollection() = runTest {
        val refusal = error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_S3_KEY_ID)
        val source = UploadSource().apply {
            target = generic(keys = true)
            status = noSource()
        }
        val c = controller(source)
        c.openUploadForm()
        c.editUpload(UploadField.PREFIX, "field")
        source.statusFails = true
        source.failOn = ConfigFields.UP_COMMIT to refusal
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertEquals(DeviceUploadResult.KEYS_NEEDED, c.state.value.upload.result)
        assertNull(c.state.value.upload.status?.collection, "after a save")

        val other = UploadSource().apply {
            target = generic(keys = true)
            status = UploadStatus(state = UploadState.OFF, collection = CollectionState.OK)
        }
        val on = controller(other)
        on.setUploadOn(true)
        other.statusFails = true
        other.failOn = ConfigFields.UP_ON to refusal
        on.confirm()
        assertEquals(DeviceUploadResult.KEYS_NEEDED, on.state.value.upload.result)
        assertNull(on.state.value.upload.status?.collection, "after the switch")
    }

    @Test
    fun theOriginalDataLinkStaysInItsOpenFormWhenTheReadsAfterASaveFail() = runTest {
        for (keysAsked in listOf(false, true)) {
            val source = UploadSource().apply {
                target = generic(keys = true)
                status = noSource()
            }
            val c = controller(source)
            c.openUploadForm()
            assertEquals(true, c.state.value.upload.form?.sourceAsked)
            c.editUpload(UploadField.SOURCE_URL, "https://example.org/data")
            source.statusFails = true
            if (keysAsked) {
                source.failOn = ConfigFields.UP_COMMIT to error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_S3_KEY_ID)
            } else {
                source.afterWrite = { if (ConfigFields.UP_COMMIT in it) source.readsBeforeFailure = 0 }
            }
            assertTrue(c.saveUpload(UploadSecrets.NONE))
            val upload = c.state.value.upload
            assertEquals(if (keysAsked) DeviceUploadResult.KEYS_NEEDED else DeviceUploadResult.NOT_CONFIRMED, upload.result)
            assertNull(upload.status?.collection)
            assertEquals("https://example.org/data", upload.form?.draft?.sourceUrl)
            assertEquals(true, upload.form?.sourceAsked)
            c.editUpload(UploadField.SOURCE_URL, "")
            assertEquals(true, c.state.value.upload.form?.sourceAsked, "an emptied field stays to be typed again")
        }
    }

    @Test
    fun theOpenFormTakesALaterQuestionForTheLink() = runTest {
        val source = UploadSource().apply {
            target = generic(keys = true)
            status = UploadStatus(state = UploadState.OFF, collection = CollectionState.OK)
        }
        val c = controller(source)
        c.openUploadForm()
        assertEquals(false, c.state.value.upload.form?.sourceAsked)
        source.status = noSource()
        c.setUploadOn(true)
        assertEquals(true, c.state.value.upload.form?.sourceAsked)
    }

    private fun wifiSource() = UploadSource(transport = TransportKind.LAN).apply { snapshot.value = snapshot.value.copy(info = snapshot.value.info?.copy(thing = THING)) }

    /** The link ends and another one opens, to the sensor [thing], as after Reconnect over Bluetooth. */
    private fun UploadSource.changeLink(thing: String = THING, transport: TransportKind = TransportKind.BLE) {
        val open = snapshot.value
        snapshot.value = open.copy(connection = ConnectionState.Disconnected)
        snapshot.value = open.copy(transport = transport, info = open.info?.copy(thing = thing))
    }

    @Test
    fun theOpenFormKeepsWhatWasTypedWhenTheLinkChanges() = runTest {
        val source = wifiSource()
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.CUSTOM)
        c.editUpload(UploadField.ENDPOINT, "https://s3.example.org")
        c.editUpload(UploadField.BUCKET, "air")
        val typed = c.state.value.upload.form
        // Save without the keys marks the fields, and the marks do not come along.
        assertFalse(c.saveUpload(UploadSecrets.NONE))
        source.changeLink()
        assertEquals(typed, c.state.value.upload.form)
        val draft = assertNotNull(c.state.value.upload.form?.draft)
        assertEquals(listOf(null, null, null, null), listOf(draft.keyId, draft.secret, draft.scKey, draft.sas))
        assertEquals(emptyList(), source.sent)
        c.closeUploadForm()
        source.changeLink()
        assertNull(c.state.value.upload.form, "a closed form stays closed")
    }

    /** The board may hold the new target already, so the form comes back only when the phone knows how that Save ended. */
    @Test
    fun theFormOfASaveThatWasNotConfirmedStaysClosedOnANewLink() = runTest {
        for ((then, comesBack) in listOf("link" to false, "failed read" to false, "good read" to true, "refused" to true)) {
            val source = UploadSource().apply { snapshot.value = snapshot.value.copy(info = snapshot.value.info?.copy(thing = THING)) }
            val c = controller(source)
            c.openUploadForm()
            c.awsForm()
            if (then == "refused") {
                source.failOn = ConfigFields.UP_COMMIT to error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_S3_BUCKET)
            } else {
                source.afterWrite = { if (ConfigFields.UP_COMMIT in it) source.readsBeforeFailure = 0 }
            }
            assertTrue(c.saveUpload(keys), then)
            advanceTimeBy(60_000)
            assertEquals(if (then == "refused") DeviceUploadResult.REJECTED else DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result, then)
            if (then != "failed read") source.readsBeforeFailure = null
            if (then.endsWith("read")) c.refresh()
            advanceTimeBy(60_000)
            assertNotNull(c.state.value.upload.form, then)

            source.readsBeforeFailure = null
            source.changeLink()
            advanceTimeBy(60_000)
            assertEquals(true, c.state.value.upload.supported, then)
            assertEquals(comesBack, c.state.value.upload.form != null, then)
        }
    }

    /** That rule is for the form that was sent. One opened after it was never sent, so its typing is kept like any other. */
    @Test
    fun aFormOpenedAnewAfterASaveThatWasNotConfirmedComesBackOnANewLink() = runTest {
        val source = UploadSource().apply { snapshot.value = snapshot.value.copy(info = snapshot.value.info?.copy(thing = THING)) }
        val c = controller(source)
        c.openUploadForm()
        c.awsForm()
        source.afterWrite = { if (ConfigFields.UP_COMMIT in it) source.readsBeforeFailure = 0 }
        assertTrue(c.saveUpload(keys))
        advanceTimeBy(60_000)
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
        c.closeUploadForm()
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.CUSTOM)
        c.editUpload(UploadField.BUCKET, "typed-after")
        val typed = assertNotNull(c.state.value.upload.form)
        val sent = source.sent.size

        source.readsBeforeFailure = null
        source.changeLink()
        advanceTimeBy(60_000)
        assertEquals(true, c.state.value.upload.supported)
        assertEquals(typed, c.state.value.upload.form)
        assertEquals(sent, source.sent.size, "nothing is sent by itself")
    }

    @Test
    fun theOpenFormWaitsForAGoodRead() = runTest {
        val source = wifiSource()
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.CUSTOM)
        c.editUpload(UploadField.BUCKET, "air")
        source.readsBeforeFailure = 0
        source.changeLink()
        // Past the tries of a busy board.
        advanceTimeBy(60_000)
        assertNull(c.state.value.upload.form)
        source.changeLink()
        advanceTimeBy(60_000)
        assertNull(c.state.value.upload.form)
        assertEquals(DeviceUploadResult.READ_FAILED, c.state.value.upload.result)
        source.readsBeforeFailure = null
        c.refresh()
        assertEquals("air", c.state.value.upload.form?.draft?.bucket)
    }

    @Test
    fun theOpenFormNeverReachesAnotherSensor() = runTest {
        val source = wifiSource()
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.CUSTOM)
        source.changeLink(thing = "0190a5f0-0000-7000-8000-000000000002")
        assertEquals(true, c.state.value.upload.supported)
        assertNull(c.state.value.upload.form)
        source.changeLink()
        assertNull(c.state.value.upload.form, "nor comes back later")
    }

    @Test
    fun aFormTheBoardAskedNoLinkForDoesNotShowTheField() = runTest {
        val source = UploadSource().apply {
            target = generic(keys = true)
            status = UploadStatus(state = UploadState.IDLE, collection = CollectionState.OK)
        }
        val c = controller(source)
        c.openUploadForm()
        assertEquals(false, c.state.value.upload.form?.sourceAsked)
    }

    @Test
    fun aDraftHeldByAnotherLinkSaysSoAndDiscardsNothing() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.failOn = ConfigFields.UP_KIND to error(ProtocolError.BUSY, "up-draft")
        c.saveUpload(keys)
        assertTrue(source.sent.isEmpty())
        assertEquals(DeviceUploadResult.DRAFT_HELD, c.state.value.upload.result)
    }

    @Test
    fun uploadOnWaitsForTheConsentAndOffIsSentAsItIs() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        source.sent.clear()
        c.setUploadOn(true)
        assertEquals(consent(UploadStart.ON, source), c.dialog.value)
        assertTrue(source.sent.isEmpty())
        c.confirm()
        assertEquals(listOf(mapOf(ConfigFields.UP_ON to "1")), source.sent)
        assertEquals(true, c.state.value.upload.stored?.on)
        c.setUploadOn(false)
        assertNull(c.dialog.value)
        assertEquals(mapOf(ConfigFields.UP_ON to "0"), source.sent.last())
    }

    @Test
    fun forgetWaitsForItsDialogAndCancelSendsNothing() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        source.sent.clear()
        c.requestForgetUpload()
        c.dismiss()
        assertTrue(source.sent.isEmpty())
        c.requestForgetUpload()
        assertEquals(DeviceConfigDialog.ForgetUpload, c.dialog.value)
        c.confirm()
        assertEquals(listOf(mapOf(ConfigFields.UP_FORGET to "1")), source.sent)
        assertEquals(DeviceUploadResult.FORGOTTEN, c.state.value.upload.result)
        assertFalse(c.state.value.upload.hasTarget)
    }

    @Test
    fun aTestPollsStatusUntilItIsDone() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        val done = UploadTest(state = UploadTestState.DONE, result = UploadTestResult.FAILED, createOnly = CreateOnlyOutcome.REJECTED, at = NOW_S)
        source.testStatuses = listOf(
            UploadStatus(state = UploadState.OFF, test = UploadTest(state = UploadTestState.RUNNING)),
            UploadStatus(state = UploadState.OFF, test = done),
        )
        c.testUpload()
        assertEquals(mapOf(ConfigFields.UP_TEST to "1"), source.sent.last())
        assertTrue(c.state.value.upload.testing)
        advanceTimeBy(DeviceUploadController.TEST_POLL_MS * 3)
        val upload = c.state.value.upload
        assertFalse(upload.testing)
        assertEquals(done, upload.test)
        assertNull(upload.result)
    }

    /** A board that uploads to the owner's own storage, with the card on the screen. */
    private fun uploadingSource() = UploadSource().apply {
        target = generic(keys = true).copy(on = true)
        status = UploadStatus(state = UploadState.UPLOADING, collection = CollectionState.OK, queued = 2)
    }
    private val idle = UploadStatus(state = UploadState.IDLE, collection = CollectionState.OK, queued = 0)
    private val DeviceConfigController.shownStatus get() = state.value.upload.status

    @Test
    fun anOpenCardFollowsTheUploadUntilItIsAtRest() = runTest {
        val source = uploadingSource()
        val c = controller(source)
        c.showUpload(true)
        advanceTimeBy(60_000)
        assertEquals(UploadState.UPLOADING, c.shownStatus?.state)
        source.status = idle
        advanceTimeBy(30_001)
        assertEquals(idle, c.shownStatus, "the card says so without a refresh")
        val reads = source.peeks
        advanceTimeBy(3_600_000)
        assertEquals(reads, source.peeks, "nothing is read once the uploader rests")
    }

    /** The board reads the Items of files the store has already, then `queued` is 0 while it still works. */
    @Test
    fun theStateAndNotTheQueueSaysThatTheBoardIsAtRest() = runTest {
        val source = uploadingSource().apply { status = status.copy(queued = 0, taken = 3) }
        val c = controller(source)
        c.showUpload(true)
        advanceTimeBy(60_000)
        assertTrue(source.peeks >= 3)
        source.status = idle.copy(queued = 4)
        advanceTimeBy(30_001)
        val reads = source.peeks
        advanceTimeBy(600_000)
        assertEquals(source.status, c.shownStatus)
        assertEquals(reads, source.peeks)
    }

    @Test
    fun aLongUploadIsReadAtMostTwiceAMinute() = runTest {
        val source = uploadingSource()
        val c = controller(source)
        c.showUpload(true)
        advanceTimeBy(1_800_001)
        assertTrue(source.peeks in 55..62, "${source.peeks} reads in half an hour")
    }

    @Test
    fun aCardThatIsNotOnTheScreenReadsNothing() = runTest {
        val source = uploadingSource()
        val c = controller(source)
        advanceTimeBy(600_000)
        assertEquals(0, source.peeks, "never shown")
        c.showUpload(true)
        advanceTimeBy(5_001)
        assertEquals(1, source.peeks)
        c.showUpload(false)
        advanceTimeBy(600_000)
        assertEquals(1, source.peeks, "gone from the screen")
        c.showUpload(true)
        source.status = idle
        advanceTimeBy(5_001)
        assertEquals(idle, c.shownStatus, "and back on it")
    }

    @Test
    fun aBoardAtRestIsNotRead() = runTest {
        for (state in listOf(UploadState.IDLE, UploadState.STOPPED, UploadState.NO_TARGET, null)) {
            val source = uploadingSource().apply { status = UploadStatus(state = state) }
            controller(source).showUpload(true)
            advanceTimeBy(600_000)
            assertEquals(0, source.peeks, "$state")
        }
        val off = uploadingSource().apply {
            target = target?.copy(on = false)
            status = UploadStatus(state = UploadState.OFF)
        }
        controller(off).showUpload(true)
        advanceTimeBy(600_000)
        assertEquals(0, off.peeks, "off")
    }

    /** Each use of the link by something else, and the reads go on when it ends. */
    @Test
    fun theFollowingReadsWaitWhileTheLinkIsInUse() = runTest {
        val uses = listOf<(DeviceConfigSnapshot) -> DeviceConfigSnapshot>({ it.copy(syncRunning = true) }, { it.copy(busy = true) }, { it.copy(heldInBackground = true) })
        for ((i, use) in uses.withIndex()) {
            val source = uploadingSource()
            val c = controller(source)
            c.showUpload(true)
            val free = source.snapshot.value
            source.snapshot.value = use(free)
            advanceTimeBy(600_000)
            assertEquals(0, source.peeks, "use $i")
            source.status = idle
            source.snapshot.value = free
            advanceTimeBy(1)
            assertEquals(idle, c.shownStatus, "use $i")
        }
    }

    @Test
    fun noFollowingReadRunsDuringATestOrARequestOfTheCard() = runTest {
        val source = uploadingSource()
        val c = controller(source)
        c.showUpload(true)
        source.gate = kotlinx.coroutines.CompletableDeferred()
        c.setUploadOn(false)
        assertTrue(c.state.value.upload.working)
        advanceTimeBy(600_000)
        assertEquals(0, source.peeks, "a request")
        source.gate?.complete(Unit)
        source.gate = null
        source.testStatuses = listOf(source.status.copy(test = UploadTest(state = UploadTestState.RUNNING)))
        c.testUpload()
        assertTrue(c.state.value.upload.testing)
        val before = source.peeks
        advanceTimeBy(100_000)
        assertTrue(c.state.value.upload.testing)
        assertEquals(before, source.peeks, "a test")
    }

    /** The read left before the tap, so what it says is older than what the tap read back. */
    @Test
    fun aReadOvertakenByATurnOffIsDropped() = runTest {
        val source = uploadingSource()
        val c = controller(source)
        c.showUpload(true)
        source.peekGate = kotlinx.coroutines.CompletableDeferred()
        advanceTimeBy(5_001)
        assertEquals(1, source.peeks)
        source.status = UploadStatus(state = UploadState.OFF, collection = CollectionState.OK)
        c.setUploadOn(false)
        assertEquals(DeviceUploadResult.TURNED_OFF, c.state.value.upload.result, "the open read stops no tap")
        source.peekGate?.complete(Unit)
        advanceTimeBy(1)
        assertEquals(UploadState.OFF, c.shownStatus?.state)
    }

    @Test
    fun aReadOfTheLastLinkSaysNothingOnTheNextOne() = runTest {
        val source = uploadingSource()
        val c = controller(source)
        c.showUpload(true)
        source.peekGate = kotlinx.coroutines.CompletableDeferred()
        advanceTimeBy(5_001)
        val ready = source.snapshot.value
        source.snapshot.value = ready.copy(connection = ConnectionState.Disconnected)
        source.status = idle
        source.snapshot.value = ready
        source.peekGate?.complete(Unit)
        advanceTimeBy(1)
        assertEquals(idle, c.shownStatus)
    }

    /** Page 11 follows `up.on` and `up.retry` only when the task of the board took its first step. */
    @Test
    fun aStartThatPage11DoesNotShowYetIsFollowedForAMoment() = runTest {
        for ((start, before) in listOf(UploadStart.ON to UploadState.OFF, UploadStart.RETRY to UploadState.STOPPED)) {
            for (starts in listOf(true, false)) {
                val source = uploadingSource().apply {
                    target = target?.copy(on = start == UploadStart.RETRY)
                    status = UploadStatus(state = before, collection = CollectionState.OK)
                }
                val c = controller(source)
                c.showUpload(true)
                c.start(start)
                c.confirm()
                assertEquals(before, c.shownStatus?.state, "$start")
                assertEquals(0, source.peeks)
                if (starts) source.status = idle
                advanceTimeBy(600_000)
                assertEquals(if (starts) UploadState.IDLE else before, c.shownStatus?.state, "$start")
                assertEquals(if (starts) 1 else 3, source.peeks, "$start $starts, an answer equal to the last one counts too")
            }
        }
    }

    /** A read the link had no room for, or that failed, is no answer of the board. */
    @Test
    fun aStartIsFollowedUntilTheBoardAnswersAndNotForever() = runTest {
        for (refused in listOf(true, false)) {
            val source = uploadingSource().apply {
                target = target?.copy(on = false)
                status = UploadStatus(state = UploadState.OFF, collection = CollectionState.OK)
            }
            val c = controller(source)
            c.showUpload(true)
            c.start(UploadStart.ON)
            c.confirm()
            source.peekRefused = refused
            source.peekFails = !refused
            advanceTimeBy(100_000)
            assertTrue(source.peeks > 3, "${source.peeks} reads")
            source.peekRefused = false
            source.peekFails = false
            source.status = idle
            advanceTimeBy(30_001)
            assertEquals(UploadState.IDLE, c.shownStatus?.state, "the card is right once the board answers")
        }
        val silent = uploadingSource().apply {
            status = UploadStatus(state = UploadState.OFF, collection = CollectionState.OK)
            peekRefused = true
        }
        controller(silent).showUpload(true)
        advanceTimeBy(600_000)
        val reads = silent.peeks
        assertTrue(reads in 4..12, "$reads reads")
        advanceTimeBy(3_600_000)
        assertEquals(reads, silent.peeks, "a board that never answers is left alone")
    }

    /** A save of the site reads page 11 again and does not end the following, so an open read can come back after it. */
    private suspend fun TestScope.overtakenBySiteSave(source: UploadSource, late: UploadStatus, newer: UploadStatus): DeviceConfigController {
        source.site = ThingSite()
        val c = controller(source)
        c.showUpload(true)
        source.status = late
        source.peekGate = kotlinx.coroutines.CompletableDeferred()
        advanceTimeBy(5_001)
        assertEquals(1, source.peeks)
        source.status = newer
        c.editSite(SiteField.PROVIDER, "Example")
        assertEquals(DeviceSiteResult.SAVED, c.saveSiteAndWait())
        advanceTimeBy(1)
        assertEquals(newer, c.shownStatus, "read after the save")
        source.peekGate?.complete(Unit)
        source.peekGate = null
        advanceTimeBy(1)
        return c
    }

    @Test
    fun aReadOvertakenByTheReadAfterASiteSaveIsDropped() = runTest {
        val source = uploadingSource()
        val newer = source.status.copy(queued = 1)
        val c = overtakenBySiteSave(source, late = source.status.copy(queued = 7), newer = newer)
        assertEquals(newer, c.shownStatus, "the late answer is older")
    }

    /** The late answer says to wait for ten minutes, the one that counts says that the board uploads. */
    @Test
    fun theNextPauseComesFromTheStatusThatCounts() = runTest {
        val source = uploadingSource()
        val c = overtakenBySiteSave(source, late = UploadStatus(state = UploadState.BACKOFF, retrySeconds = 600), newer = source.status.copy(queued = 1))
        source.status = idle
        advanceTimeBy(30_001)
        assertEquals(idle, c.shownStatus)
    }

    @Test
    fun aBoardThatWaitsForItsNextTryIsReadAfterIt() = runTest {
        val source = uploadingSource().apply { status = UploadStatus(state = UploadState.BACKOFF, retrySeconds = 600) }
        val c = controller(source)
        c.showUpload(true)
        advanceTimeBy(600_000)
        assertEquals(1, source.peeks, "once for a fresh time, then not before the try")
        source.status = idle
        advanceTimeBy(10_000)
        assertEquals(idle, c.shownStatus)
    }

    /** A phone whose clock runs, with files that wait for five hours. */
    private fun TestScope.waiting(source: UploadSource, seconds: Long = 18_000): DeviceConfigController {
        source.status = idle.copy(queued = 4, waitUntil = NOW_S + seconds)
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.DETAILED), templates = MutableStateFlow(emptyList()), nowEpochS = { NOW_S + testScheduler.currentTime / 1_000 }, time = testTimeSource)
    }

    @Test
    fun filesThatWaitForATimeAreReadAgainAfterIt() = runTest {
        val source = uploadingSource()
        val c = waiting(source)
        c.showUpload(true)
        advanceTimeBy(17_990_000)
        assertEquals(1, source.peeks, "once for a fresh answer, then not before the time")
        assertEquals(NOW_S + 18_000, c.shownStatus?.waitUntil)
        // The board needs a moment for its next step.
        advanceTimeBy(60_000)
        assertTrue(source.peeks in 2..5, "${source.peeks} reads")
        source.status = idle
        advanceTimeBy(30_001)
        assertEquals(idle, c.shownStatus)
        val reads = source.peeks
        advanceTimeBy(3_600_000)
        assertEquals(reads, source.peeks, "at rest with nothing that waits")
    }

    /** The next day of the store comes while the card stays open. */
    @Test
    fun aNewTimeIsWaitedForToo() = runTest {
        val source = uploadingSource()
        val c = waiting(source)
        c.showUpload(true)
        advanceTimeBy(6_000)
        source.status = idle.copy(queued = 96, waitUntil = NOW_S + 104_400)
        advanceTimeBy(18_030_000)
        assertEquals(NOW_S + 104_400, c.shownStatus?.waitUntil)
        val reads = source.peeks
        advanceTimeBy(80_000_000)
        assertEquals(reads, source.peeks)
    }

    /** A clock that is off or a fault of the board. The card then says what it says without the time, and goes on reading. */
    @Test
    fun aTimeThatMakesNoSenseIsNotShownAndNotWaitedFor() = runTest {
        for ((wait, shown) in listOf(-301L to false, -300L to true, 0L to true, 4 * 86_400L to true, 4 * 86_400L + 1 to false, 2_000_000_000L to false)) {
            assertEquals((NOW_S + wait).takeIf { shown }, idle.copy(queued = 4, waitUntil = NOW_S + wait).waitsUntil(NOW_S), "$wait")
        }
        assertNull(idle.waitsUntil(NOW_S))
        for (wait in listOf(-86_400L, 30 * 86_400L)) {
            val source = uploadingSource()
            val c = waiting(source, wait)
            c.showUpload(true)
            advanceTimeBy(1_800_001)
            assertTrue(source.peeks in 55..62, "${source.peeks} reads in half an hour for $wait")
            source.status = idle
            advanceTimeBy(30_001)
            assertEquals(idle, c.shownStatus)
        }
    }

    /** Else the card says "Uploading" until the time that no longer counts. */
    @Test
    fun aSaveThatReadsPage11EndsTheWait() = runTest {
        val source = uploadingSource().apply { site = ThingSite() }
        val c = waiting(source)
        c.showUpload(true)
        advanceTimeBy(60_000)
        source.status = idle.copy(state = UploadState.UPLOADING, queued = 4)
        c.editSite(SiteField.PROVIDER, "Example")
        assertEquals(DeviceSiteResult.SAVED, c.saveSiteAndWait())
        advanceTimeBy(1)
        assertEquals(UploadState.UPLOADING, c.shownStatus?.state)
        source.status = idle
        advanceTimeBy(30_001)
        assertEquals(idle, c.shownStatus)
    }

    /** The time is of the store that was asked. */
    @Test
    fun aNewTargetHasNoTimeOfTheOldOne() = runTest {
        val source = uploadingSource()
        val c = waiting(source)
        assertEquals(NOW_S + 18_000, c.shownStatus?.waitUntil)
        source.afterWrite = { lines -> if (ConfigFields.UP_COMMIT in lines) source.statusFails = true }
        c.openUploadForm()
        c.editUpload(UploadField.PREFIX, "field")
        assertTrue(c.saveUpload(UploadSecrets(keyId = "AKIAEXAMPLE", secret = "example-secret-placeholder")))
        advanceTimeBy(60_000)
        assertNull(c.shownStatus?.waitUntil, "page 11 could not be read after it")
    }

    @Test
    fun aFollowingReadThatFailsChangesNothingAndIsTriedAgain() = runTest {
        for (refused in listOf(true, false)) {
            val source = uploadingSource()
            val c = controller(source)
            val notices = notices(c)
            c.showUpload(true)
            val shown = c.state.value.upload
            source.peekRefused = refused
            source.peekFails = !refused
            advanceTimeBy(40_000)
            assertTrue(source.peeks >= 3)
            assertEquals(shown, c.state.value.upload)
            assertEquals(emptyList(), notices)
            source.peekRefused = false
            source.peekFails = false
            source.status = idle
            advanceTimeBy(30_001)
            assertEquals(idle, c.shownStatus)
        }
    }

    @Test
    fun aTestThatNeverEndsStopsPolling() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        source.testStatuses = listOf(UploadStatus(test = UploadTest(state = UploadTestState.RUNNING)))
        c.testUpload()
        advanceTimeBy(DeviceUploadController.TEST_WAIT_MS + DeviceUploadController.TEST_POLL_MS)
        assertFalse(c.state.value.upload.testing)
        assertEquals(DeviceUploadResult.TEST_TIMEOUT, c.state.value.upload.result)
    }

    @Test
    fun anotherKindStartsFreshAndAnotherGenericPresetKeepsTheBucket() = runTest {
        val c = controller(UploadSource())
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.R2)
        c.editUpload(UploadField.BUCKET, "things")
        c.chooseUploadPreset(UploadPreset.B2)
        assertEquals("things", c.state.value.upload.form?.draft?.bucket)
        c.chooseUploadPreset(UploadPreset.AZURE)
        val draft = c.state.value.upload.form?.draft
        assertEquals(UploadKind.AZURE_SAS, draft?.kind)
        assertEquals("", draft?.bucket)
    }

    @Test
    fun awsPicksThePathStyleForADottedBucket() = runTest {
        val c = controller(UploadSource())
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.AWS)
        c.editUpload(UploadField.BUCKET, "my.things")
        assertEquals(space.opensensor.data.protocol.S3Style.PATH, c.state.value.upload.form?.draft?.style)
    }

    @Test
    fun aTestOnABusyLinkIsNotSent() = runTest {
        val source = UploadSource()
        val c = controller(source)
        val out = notices(c)
        source.snapshot.value = source.snapshot.value.copy(busy = true)
        c.testUpload()
        assertTrue(source.sent.isEmpty())
        assertEquals(listOf<DeviceConfigNotice>(DeviceConfigNotice.Device(DeviceMessage.Busy)), out)
    }

    @Test
    fun everyRequestOfAPlanWithKeysStaysOnBluetoothAndSoDoesItsDiscard() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.failOn = ConfigFields.UP_COMMIT to error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_S3_SECRET)
        c.saveUpload(keys)
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        assertTrue(source.bluetoothOnly.size > 2)
        assertTrue(source.bluetoothOnly.all { it })
    }

    @Test
    fun aPlanWithoutKeysAndTheSwitchMayTakeEitherLink() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        source.bluetoothOnly.clear()
        c.openUploadForm()
        c.editUpload(UploadField.PREFIX, "dev2")
        c.saveUpload(UploadSecrets.NONE)
        assertEquals(DeviceUploadResult.SAVED, c.state.value.upload.result)
        c.setUploadOn(false)
        assertTrue(source.bluetoothOnly.isNotEmpty())
        assertTrue(source.bluetoothOnly.none { it })
    }

    @Test
    fun aFailedReadAfterTheCommitIsNotConfirmedAndStale() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.readsBeforeFailure = 0
        c.saveUpload(keys)
        assertTrue(ConfigFields.UP_DISCARD !in source.sent.last())
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, upload.result)
        assertTrue(upload.stale)
        source.readsBeforeFailure = null
        c.retryUploadRead()
        assertFalse(c.state.value.upload.stale)
        assertTrue(c.state.value.upload.hasTarget)
    }

    /** Only the owner's own storage stays on. A place that is, or could be, of Walkthru.Earth goes off again. */
    @Test
    fun aTurnOnThatCannotBeReadBackStaysOnAtOwnStorageOnly() = runTest {
        val unknown = ownStore.copy(hostName = null)
        for ((target, staysOn) in listOf(ownStore to true, hostedTarget to false, unknown to false)) {
            for (lost in listOf(false, true)) {
                val source = hostedSource().apply { this.target = target }
                val c = controller(source)
                // The tap and the confirm read the target before the request goes.
                source.readsBeforeFailure = 2
                c.setUploadOn(true)
                if (lost) source.silentOn = ConfigFields.UP_ON
                c.confirm()
                advanceTimeBy(60_000)
                val upload = c.state.value.upload
                assertEquals(if (staysOn) DeviceUploadResult.ON_NOT_CONFIRMED else DeviceUploadResult.OFF_AGAIN, upload.result, "$target")
                assertEquals(staysOn, source.target?.on, "$target")
                assertEquals(staysOn, upload.switchOn, "$target")
                assertTrue(upload.stale && !upload.working, "$target")
            }
        }
    }

    /** The check stays open, so the next good read still finds another target. The same one ends it. */
    @Test
    fun theNextGoodReadSettlesATurnOnThatWasNotReadBack() = runTest {
        for (now in listOf(ownStore, hostedTarget, ownStore.copy(prefix = "other"))) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            c.turnOnUnread(this, source)
            source.target = now.copy(on = true, gen = 2)
            c.retryUploadRead()
            assertEquals(now == ownStore, source.target?.on, "$now")
            assertEquals(if (now == ownStore) null else DeviceUploadResult.OFF_AGAIN, c.state.value.upload.result, "$now")
            assertFalse(c.state.value.upload.stale, "$now")
        }
    }

    /** Turns upload on, and the target cannot be read back. */
    private fun DeviceConfigController.turnOnUnread(scope: TestScope, source: UploadSource) {
        source.readsBeforeFailure = 2
        setUploadOn(true)
        confirm()
        scope.advanceTimeBy(60_000)
        source.readsBeforeFailure = null
        assertEquals(DeviceUploadResult.ON_NOT_CONFIRMED, state.value.upload.result)
    }

    /** Once the turn on is settled, what another phone of the owner turns on later is not touched. */
    @Test
    fun aSettledTurnOnLeavesALaterTargetAlone() = runTest {
        val settle = listOf<Pair<String, (DeviceConfigController, UploadSource) -> Unit>>(
            "read back" to { c, _ ->
                c.setUploadOn(true)
                c.confirm()
            },
            "refused" to { c, source ->
                c.setUploadOn(true)
                source.failOn = ConfigFields.UP_ON to error(ProtocolError.INVALID_CONFIG, ConfigFields.UP_ON)
                c.confirm()
                assertEquals(DeviceUploadResult.REJECTED, c.state.value.upload.result)
            },
            "saved" to { c, source ->
                c.turnOnUnread(this, source)
                c.openUploadForm()
                c.editUpload(UploadField.PREFIX, "prod")
                c.saveUpload(UploadSecrets.NONE)
                assertEquals(DeviceUploadResult.SAVED, c.state.value.upload.result)
            },
            "test" to { c, source ->
                c.turnOnUnread(this, source)
                c.testUpload()
                advanceTimeBy(DeviceUploadController.TEST_WAIT_MS + 1_000)
            },
            "never overwrite off" to { c, source ->
                c.turnOnUnread(this, source)
                c.turnOffUploadCreateOnly()
                assertEquals(CreateOnly.OFF, source.target?.createOnly)
            },
        )
        for ((name, act) in settle) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            act(c, source)
            advanceTimeBy(1_000)
            source.target = source.target?.copy(on = true, prefix = "later", gen = 9)
            c.retryUploadRead()
            assertEquals(true, source.target?.on, name)
            assertNull(c.state.value.upload.result, name)
        }
    }

    /** A start that finds another target than the one turned on turns upload off, and does nothing else. */
    @Test
    fun aStartThatFindsAnotherTargetTurnsUploadOffFirst() = runTest {
        for (start in UploadStart.entries) {
            for (fails in listOf(false, true)) {
                val source = hostedSource().apply { target = ownStore }
                val c = controller(source)
                c.turnOnUnread(this, source)
                source.sent.clear()
                source.offFails = fails
                source.target = hostedTarget.copy(on = true, gen = 2)
                c.start(start)
                advanceTimeBy(60_000)
                val upload = c.state.value.upload
                assertNull(c.dialog.value, "$start")
                assertEquals(fails, source.target?.on, "$start")
                assertTrue(source.sent.all { it == mapOf(ConfigFields.UP_ON to "0") }, "$start")
                assertEquals(if (fails) DeviceUploadResult.MAY_BE_ON else DeviceUploadResult.OFF_AGAIN, upload.result, "$start")
                assertEquals(fails, upload.stale, "$start")
                assertEquals(fails, upload.switchOn, "$start")
                assertFalse(upload.working, "$start")
            }
        }
    }

    /** A commit keeps `up.on`, so one at a target nobody agreed to is not sent. The next read turns it off. */
    @Test
    fun neverOverwriteOffIsNotSentWhileAnotherTargetMayBeOn() = runTest {
        val source = hostedSource().apply { target = ownStore }
        val c = controller(source)
        c.turnOnUnread(this, source)
        source.offFails = true
        source.target = ownStore.copy(on = true, prefix = "other", gen = 2)
        c.retryUploadRead()
        advanceTimeBy(60_000)
        assertEquals(DeviceUploadResult.MAY_BE_ON, c.state.value.upload.result)
        source.offFails = false
        source.sent.clear()
        c.turnOffUploadCreateOnly()
        assertTrue(source.sent.isEmpty())
        c.retryUploadRead()
        assertEquals(false, source.target?.on)
    }

    /** Nothing of the turn on left the phone, so there is nothing to check on the next link. */
    @Test
    fun aTurnOnThatNeverLeftChecksNothing() = runTest {
        val source = hostedSource().apply { target = ownStore }
        val c = controller(source)
        c.setUploadOn(true)
        val open = source.snapshot.value
        source.genGate = kotlinx.coroutines.CompletableDeferred()
        c.confirm()
        source.snapshot.value = open.copy(connection = ConnectionState.Disconnected)
        advanceTimeBy(1_000)
        assertTrue(source.sent.isEmpty())
        source.target = hostedTarget.copy(on = true, gen = 5)
        source.snapshot.value = open
        advanceTimeBy(1_000)
        assertEquals(true, source.target?.on)
    }

    /** After some minutes a turn on elsewhere is more likely the owner's own. */
    @Test
    fun theCheckOfATurnOnEndsAfterSomeMinutes() = runTest {
        for ((minutes, staysOn) in listOf(4 to false, 6 to true)) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            c.setUploadOn(true)
            val open = source.snapshot.value
            source.afterWrite = {
                source.afterWrite = null
                source.targetError = IllegalStateException("closed")
                source.snapshot.value = open.copy(connection = ConnectionState.Disconnected)
            }
            c.confirm()
            source.targetError = null
            source.target = hostedTarget.copy(on = true, gen = 5)
            advanceTimeBy(minutes * 60_000L)
            source.snapshot.value = open
            advanceTimeBy(1_000)
            assertEquals(staysOn, source.target?.on, "$minutes")
        }
    }

    /** Nothing has left yet, so Cancel ends the save, and the next one goes out as usual. */
    @Test
    fun cancelEndsASaveThatStillWaits() = runTest {
        val source = hostedSource().apply { target = ownStore }
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        source.statusGate = gate
        c.saveUpload(hostedSecret)
        assertTrue(c.state.value.upload.working)
        c.closeUploadForm()
        assertNull(c.state.value.upload.form)
        assertFalse(c.state.value.upload.working)
        gate.complete(Unit)
        advanceTimeBy(60_000)
        assertTrue(source.sent.isEmpty())
        assertEquals(ownStore, source.target)
        assertNull(c.state.value.upload.result)

        source.statusGate = null
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        c.saveUpload(hostedSecret)
        assertEquals(HOST_ENDPOINT, source.target?.endpoint)
    }

    /** Once the plan left, the board may hold it, so Cancel waits for the end. */
    @Test
    fun cancelDoesNotEndASaveThatLeft() = runTest {
        val source = hostedSource().apply { target = ownStore }
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        source.gate = gate
        c.saveUpload(hostedSecret)
        c.closeUploadForm()
        assertTrue(c.state.value.upload.working && c.state.value.upload.form != null)
        source.gate = null
        gate.complete(Unit)
        advanceTimeBy(1_000)
        assertEquals(HOST_ENDPOINT, source.target?.endpoint)
        assertNull(c.state.value.upload.form)
    }

    /** The key leaves only with the pairing it was typed for. */
    @Test
    fun aSaveThatWaitedChecksThePairingAgain() = runTest {
        val source = hostedSource().apply { target = ownStore }
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        source.statusGate = gate
        c.saveUpload(hostedSecret)
        source.snapshot.value = source.snapshot.value.copy(config = snapshotConfig("none"))
        gate.complete(Unit)
        advanceTimeBy(1_000)
        val upload = c.state.value.upload
        assertTrue(source.sent.isEmpty())
        assertEquals(DeviceUploadResult.NEEDS_PAIRING, upload.result)
        assertEquals(0, upload.plansSent)
        assertTrue(!upload.working && upload.form != null)
    }

    @Test
    fun aSaveDropsTheTestOfTheTargetBefore() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        val done = UploadTest(state = UploadTestState.DONE, result = UploadTestResult.OK, at = NOW_S)
        source.testStatuses = listOf(UploadStatus(state = UploadState.OFF, test = done))
        c.testUpload()
        advanceTimeBy(DeviceUploadController.TEST_POLL_MS * 2)
        assertEquals(done, c.state.value.upload.test)
        c.openUploadForm()
        c.editUpload(UploadField.PREFIX, "dev2")
        c.saveUpload(UploadSecrets.NONE)
        assertNull(c.state.value.upload.test)
    }

    @Test
    fun aSaveStartedOnOneLinkWritesNothingOnTheNext() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        source.gate = gate
        c.saveUpload(keys)
        assertTrue(c.state.value.upload.working)
        // The link drops and comes back while the first request is on its way.
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Ready(247))
        source.gate = null
        gate.complete(Unit)
        assertTrue(source.sent.none { ConfigFields.UP_DISCARD in it })
        assertNull(c.state.value.upload.result)
        assertFalse(c.state.value.upload.working)
        assertNull(c.state.value.upload.form, "the board may hold the target already")
    }

    @Test
    fun aCaReplaceSplitsAPlanWithoutKeysThatStaysOnTheLinkItTook() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.caReplaceForm(source)
        source.open.add(0, TransportKind.LAN)
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertTrue(source.sent.size > 2)
        assertTrue(ConfigFields.UP_COMMIT in source.sent.last())
        assertTrue(source.sentOn.all { it == TransportKind.LAN })
        assertEquals(DeviceUploadResult.SAVED, c.state.value.upload.result)
    }

    @Test
    fun wifiOpeningMidPlanStopsItAndTheDraftIsDiscardedOnBluetooth() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.caReplaceForm(source)
        source.afterWrite = { if (source.sent.size == 1) source.open.add(0, TransportKind.LAN) }
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertEquals(listOf(TransportKind.BLE, TransportKind.BLE), source.sentOn, "the draft and its discard")
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        assertTrue(source.sent.none { ConfigFields.UP_COMMIT in it })
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, upload.result)
        assertFalse(upload.stale, "the pages were read again")
        assertTrue(upload.form != null)
    }

    @Test
    fun wifiClosingMidPlanStopsItAndNothingGoesOverBluetooth() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.caReplaceForm(source)
        source.open.add(0, TransportKind.LAN)
        source.afterWrite = { if (source.sent.size == 1) source.open.remove(TransportKind.LAN) }
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        // Bluetooth stays ready, yet the rest of the plan and its discard never take it.
        assertEquals(listOf(TransportKind.LAN), source.sentOn)
        assertEquals(1, source.sent.size)
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, upload.result)
        assertFalse(upload.stale)
        assertTrue(upload.hasTarget)
    }

    /**
     * #403, commit landed. The board judged the commit, then the phone turned response notifications
     * off and on, so its answer was lost. Page 8 `gen` moved past the value read before the plan.
     */
    @Test
    fun aCommitWithNoAnswerWhoseGenMovedIsSavedAndNotSentAgain() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.silentOn = ConfigFields.UP_COMMIT
        assertTrue(c.saveUpload(keys))
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.SAVED, upload.result)
        assertTrue(upload.hasTarget, "the read back shows what the board stored")
        assertFalse(upload.stale)
        assertNull(upload.form)
        assertEquals(1, source.sent.count { ConfigFields.UP_COMMIT in it }, "never sent again")
        assertTrue(source.sent.none { ConfigFields.UP_DISCARD in it })
        assertEquals(listOf(TransportKind.BLE, TransportKind.BLE), source.genReads, "before the plan and after the lost answer")
        assertTrue(source.sentOn.all { it == TransportKind.BLE })
    }

    /**
     * #403, commit lost. The commit went out as the phone turned response notifications off and on,
     * so the board dropped it unjudged with the draft. `gen` stayed, and the whole plan goes again
     * from its first request, keys included, on the same Bluetooth link.
     */
    @Test
    fun aCommitLostToAResubscribeIsSentAgainWithItsKeysOnTheSameLink() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.droppedOn = ConfigFields.UP_COMMIT
        assertTrue(c.saveUpload(keys))
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.SAVED, upload.result)
        assertTrue(upload.hasTarget)
        val commits = source.sent.withIndex().filter { ConfigFields.UP_COMMIT in it.value }.map { it.index }
        assertEquals(2, commits.size, "one resend")
        val discard = source.sent.indexOfFirst { ConfigFields.UP_DISCARD in it }
        assertEquals(commits[0] + 1, discard, "what may be left of the draft goes first")
        assertEquals(listOf(ConfigFields.UP_KIND, ConfigFields.UP_S3_FLAVOR), source.sent[discard + 1].keys.take(2), "from the first key")
        assertEquals(KEY_ID, source.sent[commits[1]][ConfigFields.UP_S3_KEY_ID])
        assertTrue(ConfigFields.UP_S3_SECRET in source.sent[commits[1]])
        assertTrue(source.sentOn.all { it == TransportKind.BLE })
        assertTrue(source.bluetoothOnly.all { it })
    }

    /**
     * #403. The board dropped this phone's commit with the resubscribe, and another link committed
     * its own target meanwhile, so `gen` moved. The target read back does not hold what this Save
     * sent, so the card never says saved.
     */
    @Test
    fun aMovedGenFromAnotherLinksCommitIsNotSaved() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.droppedOn = ConfigFields.UP_COMMIT
        source.onDrop = { source.commitFromAnotherLink("others") }
        assertTrue(c.saveUpload(keys))
        assertEquals(1, source.sent.count { ConfigFields.UP_COMMIT in it }, "gen moved, so nothing goes again")
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, upload.result)
        assertEquals("others", upload.stored?.s3?.bucket, "the card shows what the board holds")
        assertTrue(upload.form != null)
    }

    /** A CA counted from `gen` alone shows saved only when page 8 `ca_sha256` is the one sent. */
    @Test
    fun aCaCommitWithNoAnswerIsSavedOnlyWhenTheBoardHoldsThatCa() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.caReplaceForm(source)
        source.silentOn = ConfigFields.UP_COMMIT
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertEquals(DeviceUploadResult.SAVED, c.state.value.upload.result)
        assertEquals(true, c.state.value.upload.stored?.caSet)
    }

    /**
     * #404 review. Another link commits the same bucket, prefix and region with another CA while the
     * board holds no draft of this phone. `gen` moves and the readable fields match, yet the CA does
     * not, so the card never says saved.
     */
    @Test
    fun matchingFieldsWithAnotherCaAreNotSaved() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.caReplaceForm(source)
        source.droppedOn = ConfigFields.UP_COMMIT
        source.onDrop = { source.target = source.target?.copy(gen = (source.target?.gen ?: 0) + 1, caSet = true, caSha256 = "0123456789abcdef") }
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertEquals(1, source.sent.count { ConfigFields.UP_COMMIT in it })
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
    }

    /** The create only switch counts a commit from `gen` alone only when the board holds it. */
    @Test
    fun createOnlyOffWithNoAnswerIsSavedOnlyWhenTheBoardHoldsIt() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        c.saveUpload(keys)
        source.silentOn = ConfigFields.UP_COMMIT
        c.turnOffUploadCreateOnly()
        assertEquals(DeviceUploadResult.SAVED, c.state.value.upload.result)
        assertEquals(CreateOnly.OFF, c.state.value.upload.stored?.createOnly)
        source.droppedOn = ConfigFields.UP_COMMIT
        source.onDrop = { source.commitFromAnotherLink("others") }
        c.turnOffUploadCreateOnly()
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
    }

    /** One resend only. A second loss ends unconfirmed, with the draft discarded. */
    @Test
    fun aCommitLostTwiceIsSentAgainOnceThenNotConfirmed() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.droppedOn = ConfigFields.UP_COMMIT
        source.dropsLeft = 5
        assertTrue(c.saveUpload(keys))
        assertEquals(2, source.sent.count { ConfigFields.UP_COMMIT in it })
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
        assertFalse(c.state.value.upload.hasTarget)
    }

    /**
     * #403, the link may no longer carry a key. Pairing turned to none with the resubscribe, so the
     * keys never go again, and the save ends unconfirmed with the draft discarded.
     */
    @Test
    fun aLostCommitIsNotSentAgainWhenTheLinkMayNoLongerCarryKeys() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.droppedOn = ConfigFields.UP_COMMIT
        source.onDrop = { source.snapshot.value = source.snapshot.value.copy(config = snapshotConfig("none")) }
        assertTrue(c.saveUpload(keys))
        assertEquals(1, source.sent.count { ConfigFields.UP_COMMIT in it })
        assertEquals(1, source.sent.count { ConfigFields.UP_S3_SECRET in it })
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
    }

    /** #403. When the Bluetooth link closed with the lost answer, nothing goes again on any link. */
    @Test
    fun aLostCommitIsNotSentAgainWhenItsLinkClosed() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.droppedOn = ConfigFields.UP_COMMIT
        source.onDrop = { source.open.clear() }
        assertTrue(c.saveUpload(keys))
        assertEquals(1, source.sent.count { ConfigFields.UP_COMMIT in it })
        assertEquals(listOf(TransportKind.BLE), source.genReads)
        assertTrue(source.sentOn.all { it == TransportKind.BLE })
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
    }

    /**
     * #404 review. Wi-Fi opens with the lost answer of a plan without a key, so a new request would take
     * it. Page 8 is never read on Bluetooth after that, and nothing goes again.
     */
    @Test
    fun aLostCommitIsNotSentAgainWhenWifiOpenedBeforePage8() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.prefixEditedWithoutKeys(source)
        source.droppedOn = ConfigFields.UP_COMMIT
        source.onDrop = { source.open.add(0, TransportKind.LAN) }
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertEquals(listOf(TransportKind.BLE), source.genReads, "page 8 read only before the plan")
        assertEquals(1, source.sent.count { ConfigFields.UP_COMMIT in it })
        assertEquals(1, source.sent.count { ConfigFields.UP_DISCARD in it })
        assertTrue(source.sentOn.all { it == TransportKind.BLE })
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
    }

    /**
     * #404 review. A request refused because Wi-Fi opened mid plan ends the plan even when Wi-Fi closed
     * again before page 8 could be read, so the plan never follows a link it lost.
     */
    @Test
    fun aPlanThatLostItsLinkIsNotSentAgainWhenTheLinkComesBack() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.prefixEditedWithoutKeys(source)
        source.afterWrite = { if (source.sent.size == 1) source.open.add(0, TransportKind.LAN) }
        source.afterPick = { if (it == TransportKind.LAN) source.open.remove(TransportKind.LAN) }
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertEquals(listOf(TransportKind.BLE), source.genReads, "page 8 read only before the plan")
        assertEquals(2, source.sent.size, "the first request and its discard")
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        assertTrue(source.sent.none { ConfigFields.UP_COMMIT in it })
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
    }

    /** Without page 8 after the lost answer the phone cannot tell, so nothing goes again. */
    @Test
    fun aLostCommitWithPage8UnreadIsNotSentAgain() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.droppedOn = ConfigFields.UP_COMMIT
        source.genReadsBeforeFailure = 1
        assertTrue(c.saveUpload(keys))
        assertEquals(1, source.sent.count { ConfigFields.UP_COMMIT in it })
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
    }

    @Test
    fun aFirstRequestWithNoAnswerCountsAsAnOpenDraft() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.silentOn = ConfigFields.UP_KIND
        source.genReadsBeforeFailure = 1
        assertTrue(c.saveUpload(keys))
        assertEquals(2, source.sent.size)
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent.last())
        assertEquals(listOf(true, true), source.bluetoothOnly)
        assertEquals(DeviceUploadResult.NOT_CONFIRMED, c.state.value.upload.result)
        assertFalse(c.state.value.upload.hasTarget)
    }

    /** A draft request with no answer goes again from the first key, as its commit never left. */
    @Test
    fun aDraftRequestWithNoAnswerDiscardsAndSendsThePlanAgain() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.awsForm()
        source.silentOn = ConfigFields.UP_KIND
        assertTrue(c.saveUpload(keys))
        assertEquals(mapOf(ConfigFields.UP_DISCARD to "1"), source.sent[1])
        assertEquals(source.sent[0], source.sent[2])
        assertEquals(1, source.sent.count { ConfigFields.UP_COMMIT in it })
        assertEquals(DeviceUploadResult.SAVED, c.state.value.upload.result)
    }

    @Test
    fun onlyASaveThatLeftForTheBoardDropsTheTypedKeys() = runTest {
        val source = UploadSource()
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.AWS)
        assertFalse(c.saveUpload(keys), "a field problem stops it on the phone")
        assertEquals(0, c.state.value.upload.plansSent)
        c.editUpload(UploadField.BUCKET, "things")
        c.editUpload(UploadField.PREFIX, "dev")
        assertTrue(c.saveUpload(keys))
        assertEquals(1, c.state.value.upload.plansSent)
    }

    @Test
    fun pickingAwsAgainKeepsThePathStyleOfADottedBucket() = runTest {
        val c = controller(UploadSource())
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.AWS)
        c.editUpload(UploadField.BUCKET, "my.things")
        c.chooseUploadPreset(UploadPreset.AWS)
        assertEquals("my.things", c.state.value.upload.form?.draft?.bucket)
        assertEquals(space.opensensor.data.protocol.S3Style.PATH, c.state.value.upload.form?.draft?.style)
    }

    @Test
    fun secretsAreNeverPrinted() {
        val secrets = UploadSecrets(keyId = KEY_ID, secret = SECRET)
        assertFalse(secrets.toString().contains(KEY_ID))
        assertFalse(secrets.toString().contains(SECRET))
        assertFalse(DeviceConfigAction.UploadSave(secrets).toString().contains(SECRET))
    }

    @Test
    fun presetsReadBackFromTheEndpointHost() {
        val r2 = UploadTarget(kind = UploadKind.S3, s3 = S3Target(flavor = S3Flavor.GENERIC), endpoint = "https://example0.r2.cloudflarestorage.com")
        assertEquals(UploadPreset.R2, UploadPreset.of(r2, null))
        assertEquals(UploadPreset.CUSTOM, UploadPreset.of(r2.copy(endpoint = "https://s3.example.org"), null))
        assertEquals(UploadPreset.AZURE, UploadPreset.of(UploadTarget(kind = UploadKind.AZURE_SAS), null))
        assertNull(UploadPreset.of(UploadTarget(kindText = "future"), null))
    }

    /** A sensor whose firmware knows `up.public_endpoint`, set to [mobility]. */
    private fun hostedSource(thing: String? = THING, mobility: ThingMobility? = ThingMobility.FIXED) = UploadSource().apply {
        snapshot.value = snapshot.value.copy(info = info.copy(thing = thing))
        target = target?.copy(publicEndpoint = "")
        this.mobility = mobility
    }

    private val registryRow = "https://registry.opensensor.space/#$THING"

    /** The target the board reports for the place Walkthru.Earth gives [THING]. */
    private val hostedTarget = UploadTarget(
        on = false,
        kind = UploadKind.S3,
        complete = true,
        gen = 1,
        createOnly = CreateOnly.AUTO,
        s3 = S3Target(S3Flavor.GENERIC, region = "us-west-2", bucket = "walkthru-earth", style = S3Style.PATH, httpLan = false, keyIdSet = true, secretSet = true),
        endpoint = "https://upload.opensensor.space",
        publicEndpoint = "https://data.source.coop",
        prefix = "opensensor-space/dev",
        sourceUrl = registryRow,
        hostName = "Source Cooperative",
        hostUrl = "https://source.coop/walkthru-earth/opensensor-space",
    )

    /** A generic store of the owner. */
    private val ownStore = hostedTarget.copy(
        s3 = hostedTarget.s3?.copy(region = "us-east-1", bucket = "things"),
        endpoint = "https://s3.example.org",
        publicEndpoint = "",
        prefix = "dev",
        sourceUrl = "",
        hostName = "",
        hostUrl = "",
    )

    private val hostedSecret = UploadSecrets(secret = SECRET)

    /** The lines `scripts/host-thing.mjs` of opensensor-registry prints for a Thing, and the secret the owner types. */
    @Test
    fun theHostedPlaceNeedsOnlyTheSecretAndReadsBack() = runTest {
        val source = hostedSource()
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        assertFalse(c.saveUpload(UploadSecrets.NONE))
        assertEquals(mapOf(UploadField.SECRET to UploadProblem.REQUIRED), c.state.value.upload.problems(UploadSecrets.NONE))
        assertTrue(source.sent.isEmpty())

        assertTrue(c.saveUpload(hostedSecret))
        assertEquals(
            mapOf(
                "up.kind" to "s3",
                "up.s3.flavor" to "generic",
                "up.endpoint" to "https://upload.opensensor.space",
                "up.s3.style" to "path",
                "up.s3.region" to "us-west-2",
                "up.s3.bucket" to "walkthru-earth",
                "up.prefix" to "opensensor-space/dev",
                "up.public_endpoint" to "https://data.source.coop",
                "up.s3.key_id" to THING,
                "up.host_name" to "Source Cooperative",
                "up.host_url" to "https://source.coop/walkthru-earth/opensensor-space",
                "up.source_url" to registryRow,
                "up.s3.secret" to SECRET,
                "up.s3.http_lan" to "0",
                "up.create_only" to "auto",
                "up.commit" to "1",
                "up.on" to "0",
            ),
            source.sent.fold(emptyMap<String, String>()) { all, request -> all + request },
        )
        assertTrue(source.bluetoothOnly.all { it })
        val upload = c.state.value.upload
        assertEquals(DeviceUploadResult.SAVED, upload.result)
        assertFalse(upload.toString().contains(SECRET))
        c.openUploadForm()
        assertEquals(UploadPreset.HOSTED, c.state.value.upload.form?.preset)
        assertTrue(c.state.value.upload.secretStored(UploadField.SECRET))

        // Nothing is typed, so no key goes, also not the ID the app knows.
        source.sent.clear()
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertTrue(source.sent.none { "up.s3.key_id" in it || "up.s3.secret" in it })
    }

    @Test
    fun theSourceOfAHostedThingIsThePageOfItsOwner() = runTest {
        for ((url, link) in listOf("https://example.org/air" to "https://example.org/air", "" to registryRow, null to registryRow)) {
            val source = hostedSource().apply { site = ThingSite(provider = "Osu school", url = url) }
            val c = controller(source)
            c.openUploadForm()
            c.chooseUploadPreset(UploadPreset.HOSTED)
            assertEquals(link, c.state.value.upload.form?.draft?.sourceUrl)
            assertTrue(c.saveUpload(hostedSecret))
            assertEquals(link, source.target?.sourceUrl)
            assertEquals(UploadPreset.HOSTED, UploadPreset.of(source.target, THING), "$url")
        }
        // A page the owner changed later goes with the next Save, and an unread site keeps the stored one.
        val stored = hostedTarget.copy(sourceUrl = "https://example.org/old")
        for ((site, link) in listOf(ThingSite(url = "https://example.org/new") to "https://example.org/new", null to "https://example.org/old")) {
            val c = controller(hostedSource().apply { target = stored; this.site = site })
            c.openUploadForm()
            assertEquals(UploadPreset.HOSTED, c.state.value.upload.form?.preset)
            assertEquals(link, c.state.value.upload.form?.draft?.sourceUrl)
        }
    }

    /** A MUST of the spec. Such a board would publish the address of the gateway, where nobody can read. */
    @Test
    fun aBoardThatDoesNotKnowThePublicEndpointGetsNoHostedPlace() = runTest {
        val source = hostedSource().apply { target = target?.copy(publicEndpoint = null) }
        val c = controller(source)
        c.openUploadForm()
        assertEquals(HostedRefusal.NEEDS_UPDATE, c.state.value.hostedRefusal)
        c.chooseUploadPreset(UploadPreset.HOSTED)
        assertNull(c.state.value.upload.form?.preset)

        // Nor by hand.
        c.gatewayByHand()
        assertFalse(c.saveUpload(keys))
        assertTrue(source.sent.isEmpty())
    }

    private fun DeviceConfigController.gatewayByHand() {
        chooseUploadPreset(UploadPreset.CUSTOM)
        editUpload(UploadField.ENDPOINT, HOST_ENDPOINT)
        editUpload(UploadField.BUCKET, "walkthru-earth")
        editUpload(UploadField.PREFIX, HOST_PREFIX)
    }

    @Test
    fun aHostedPlaceNeedsAFixedSensorOrAReceiver() = runTest {
        for ((mobility, refusal) in listOf(ThingMobility.MOVING to HostedRefusal.NO_RECEIVER, null to HostedRefusal.MOBILITY_UNKNOWN)) {
            val source = hostedSource(mobility = mobility)
            val c = controller(source)
            c.openUploadForm()
            assertEquals(refusal, c.state.value.hostedRefusal, "$mobility")
            c.chooseUploadPreset(UploadPreset.HOSTED)
            assertNull(c.state.value.upload.form?.preset)
            c.gatewayByHand()
            assertFalse(c.saveUpload(keys))
            assertTrue(source.sent.isEmpty())
            c.editUpload(UploadField.ENDPOINT, "https://s3.example.org")
            assertTrue(c.saveUpload(keys), "the owner's own store takes a moving sensor")
        }
        val moved = hostedSource(mobility = ThingMobility.MOVING).apply { target = hostedTarget }
        val c = controller(moved)
        assertTrue(c.state.value.unplacedAtGateway)
        c.openUploadForm()
        assertEquals(UploadPreset.HOSTED, c.state.value.upload.form?.preset)
        assertFalse(c.saveUpload(hostedSecret))
        assertTrue(moved.sent.isEmpty())

        val tracked = hostedSource(mobility = ThingMobility.MOVING).apply { receiver = true }
        val open = controller(tracked)
        open.openUploadForm()
        assertNull(open.state.value.hostedRefusal)
        open.chooseUploadPreset(UploadPreset.HOSTED)
        assertTrue(open.saveUpload(hostedSecret))
        assertEquals(false, tracked.target?.on, "a save turns nothing on")
        assertTrue(open.state.value.movingAtGateway)
        assertFalse(open.state.value.unplacedAtGateway)
    }

    private fun movingHosted(on: Boolean = false) = hostedSource(mobility = ThingMobility.MOVING).apply {
        receiver = true
        target = hostedTarget.copy(on = on)
        status = UploadStatus(state = if (on) UploadState.IDLE else UploadState.OFF, collection = CollectionState.OK)
    }

    private val turnedOn = listOf(mapOf(ConfigFields.UP_ON to "1"))

    /** The yes to the place comes first and sends nothing. The notice about the trips is the last question. */
    @Test
    fun turningOnForAMovingSensorNeedsBothAnswers() = runTest {
        val source = movingHosted()
        val c = controller(source)
        val question = consent(UploadStart.ON, source).copy(trips = true)
        c.setUploadOn(true)
        assertEquals(question, c.dialog.value)
        c.confirm()
        assertEquals(DeviceConfigDialog.PublishTrips(source.target, UploadStart.ON), c.dialog.value)
        assertTrue(source.sent.isEmpty())
        c.dismiss()
        assertNull(c.dialog.value)
        assertTrue(source.sent.isEmpty(), "Keep private")

        c.setUploadOn(true)
        c.confirm()
        c.confirm()
        assertEquals(turnedOn, source.sent)
        assertNull(c.dialog.value)
    }

    /** Page 11 `refused` falls to 0 when a person asks for one more offer, and grows again with each file refused again. */
    @Test
    fun aConfirmedNumberOfRefusedFilesWarnsAgainOnlyWhenItGrows() = runTest {
        val kept = MutableStateFlow(RefusedConfirmed())
        val source = hostedSource().apply { target = ownStore.copy(on = true) }
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()), nowEpochS = { NOW_S }, time = testTimeSource, refusals = RefusedConfirmations({ kept }, { _, n -> kept.value = n }))
        fun reads(refused: Long?): Boolean {
            source.status = UploadStatus(state = UploadState.IDLE, collection = CollectionState.OK, refused = refused)
            c.refresh()
            advanceTimeBy(5_000)
            assertEquals(refused, c.state.value.upload.status?.refused)
            return c.state.value.warnsOfRefused
        }
        assertFalse(reads(null), "firmware v0.1.0")
        assertTrue(reads(5))
        c.confirmRefused()
        assertFalse(c.state.value.warnsOfRefused)
        assertFalse(reads(null), "before the first walk")
        assertFalse(reads(5))
        assertTrue(reads(6))
        assertEquals(5, kept.value.count)
        assertFalse(reads(2), "a lower number replaces the kept one")
        assertEquals(2, kept.value.count)
        assertTrue(reads(3))
        c.confirmRefused()
        assertEquals(3, kept.value.count)

        // The app asked for the offer itself, so the same number refused again is news.
        c.retryUpload()
        advanceTimeBy(5_000)
        assertEquals(DeviceUploadResult.RETRYING, c.state.value.upload.result)
        c.confirmRefused()
        assertEquals(3, kept.value.count, "a confirm holds while the card still shows the result")
        c.retryUpload()
        advanceTimeBy(5_000)
        assertEquals(mapOf(ConfigFields.UP_RETRY to "1"), source.sent.last())
        assertEquals(0, kept.value.count)
        assertTrue(reads(3))
    }

    /** Another store counts its own files, also when another phone chose it while this one was away. */
    @Test
    fun aConfirmedNumberHoldsForItsStoreOnly() = runTest {
        for (here in listOf(true, false)) {
            val source = hostedSource().apply { target = ownStore.copy(on = true) }
            source.status = UploadStatus(state = UploadState.IDLE, collection = CollectionState.OK, refused = 5)
            val kept = MutableStateFlow(RefusedConfirmed(5, source.target?.gen))
            val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
            val c = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()), nowEpochS = { NOW_S }, time = testTimeSource, refusals = RefusedConfirmations({ kept }, { _, n -> kept.value = n }))
            assertFalse(c.state.value.warnsOfRefused)
            if (here) {
                // The board knows no count until its next walk of the card.
                source.afterWrite = { if (ConfigFields.UP_COMMIT in it) source.status = source.status.copy(refused = null) }
                c.openUploadForm()
                c.chooseUploadPreset(UploadPreset.HOSTED)
                assertTrue(c.saveUpload(hostedSecret))
            } else {
                source.commitFromAnotherLink("other")
            }
            advanceTimeBy(60_000)
            source.status = source.status.copy(refused = 3)
            c.refresh()
            advanceTimeBy(60_000)
            assertTrue(c.state.value.warnsOfRefused, "here $here")
            c.confirmRefused()
            assertFalse(c.state.value.warnsOfRefused)
            assertEquals(RefusedConfirmed(3, source.target?.gen), kept.value)
        }
    }

    /** Another phone changed the target, and the read of page 11 after it failed. */
    @Test
    fun aCountIsNotKeptForAnotherTargetWhenItsReadFails() = runTest {
        val source = hostedSource().apply { target = ownStore.copy(on = true) }
        source.status = UploadStatus(state = UploadState.IDLE, collection = CollectionState.OK, queued = 7, taken = 2, refused = 5)
        val kept = MutableStateFlow(RefusedConfirmed())
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()), nowEpochS = { NOW_S }, time = testTimeSource, refusals = RefusedConfirmations({ kept }, { _, n -> kept.value = n }))
        fun turnOff() {
            c.setUploadOn(false)
            advanceTimeBy(60_000)
            assertEquals(DeviceUploadResult.TURNED_OFF, c.state.value.upload.result)
        }
        source.statusFails = true
        turnOff()
        assertEquals(5, c.state.value.upload.status?.refused, "the same target keeps its count")
        assertTrue(c.state.value.warnsOfRefused)

        source.commitFromAnotherLink("other")
        turnOff()
        val upload = c.state.value.upload
        assertEquals(source.target?.gen, upload.stored?.gen)
        assertEquals(listOf(7L, null, null), listOf(upload.status?.queued, upload.status?.taken, upload.status?.refused))
        c.confirmRefused()
        assertEquals(RefusedConfirmed(), kept.value, "nothing to confirm")

        source.statusFails = false
        source.status = source.status.copy(refused = 3)
        c.refresh()
        advanceTimeBy(60_000)
        assertTrue(c.state.value.warnsOfRefused)
    }

    /** The screen still shows the consent when the second tap comes, so nobody saw the notice or its tick. */
    @Test
    fun aSecondTapOnTheConsentIsNoYesToTheTrips() = runTest {
        val source = movingHosted()
        val c = controller(source)
        c.setUploadOn(true)
        val shown = c.dialog.value
        c.confirm(shown)
        c.confirm(shown)
        assertEquals(DeviceConfigDialog.PublishTrips(source.target, UploadStart.ON), c.dialog.value)
        assertTrue(source.sent.isEmpty())
    }

    /** Another phone set it to Moving while the question for a fixed sensor was open. */
    @Test
    fun aSensorThatBecameMovingAsksAgain() = runTest {
        val source = movingHosted().apply { mobility = ThingMobility.FIXED }
        val c = controller(source)
        c.setUploadOn(true)
        assertEquals(consent(UploadStart.ON, source), c.dialog.value)
        source.mobility = ThingMobility.MOVING
        c.confirm()
        assertTrue(source.sent.isEmpty())
        assertEquals(consent(UploadStart.ON, source).copy(trips = true), c.dialog.value)
    }

    @Test
    fun aHostedStartSendsNothingWhilePageOneCannotBeRead() = runTest {
        val source = movingHosted()
        val c = controller(source)
        source.locationFails = true
        c.setUploadOn(true)
        advanceTimeBy(60_000)
        assertNull(c.dialog.value)
        assertTrue(source.sent.isEmpty())
        assertEquals(DeviceUploadResult.READ_FAILED, c.state.value.upload.result)
        assertFalse(c.state.value.upload.working)
    }

    @Test
    fun aMovingSensorWithoutAReceiverStartsNothingAtTheGateway() = runTest {
        val source = movingHosted().apply { receiver = false }
        val c = controller(source)
        c.setUploadOn(true)
        c.retryUpload()
        assertNull(c.dialog.value)
        assertTrue(source.sent.isEmpty())
        assertFalse(c.state.value.upload.working)
    }

    @Test
    fun theOwnersOwnStoreAsksAsBeforeForAMovingSensor() = runTest {
        val source = movingHosted().apply { target = ownStore }
        val c = controller(source)
        c.setUploadOn(true)
        assertEquals(consent(UploadStart.ON, source), c.dialog.value)
        c.confirm()
        assertEquals(turnedOn, source.sent)
    }

    /** Its files would carry no location, so upload is off before the sensor moves. */
    @Test
    fun aHostedSensorWithoutAReceiverTurnsUploadOffBeforeItMoves() = runTest {
        for (fails in listOf(false, true)) {
            val source = movingHosted(on = true).apply {
                mobility = ThingMobility.FIXED
                receiver = false
            }
            val c = controller(source)
            c.saveMobility(ThingMobility.MOVING)
            advanceTimeBy(60_000)
            assertEquals(DeviceConfigDialog.MovingWithoutGps, c.dialog.value)
            assertTrue(source.sent.isEmpty() && source.mobilitySent.isEmpty())
            source.offFails = fails
            c.confirm()
            advanceTimeBy(60_000)
            assertEquals(if (fails) emptyList() else listOf("thing.mobility=moving\n"), source.mobilitySent, "$fails")
            assertEquals(fails, source.target?.on)
            assertFalse(c.state.value.location.working)
        }
    }

    /** On or off, since a later turn on would send the files of that time too. */
    @Test
    fun aHostedSensorShowsTheNoticeBeforeItIsSetToMoving() = runTest {
        for (on in listOf(true, false)) {
            val source = hostedSource().apply {
                receiver = true
                target = hostedTarget.copy(on = on)
                status = UploadStatus(state = if (on) UploadState.IDLE else UploadState.OFF, collection = CollectionState.OK)
            }
            val c = controller(source)
            c.saveMobility(ThingMobility.MOVING)
            advanceTimeBy(60_000)
            assertEquals(DeviceConfigDialog.PublishTrips(source.target), c.dialog.value, "$on")
            assertTrue(source.mobilitySent.isEmpty())
            c.dismiss()
            assertTrue(source.mobilitySent.isEmpty())
            c.saveMobility(ThingMobility.MOVING)
            advanceTimeBy(60_000)
            c.confirm()
            assertEquals(listOf("thing.mobility=moving\n"), source.mobilitySent)
        }
    }

    private fun uploadingHosted() = hostedSource().apply {
        receiver = true
        target = hostedTarget.copy(on = true)
        status = UploadStatus(state = UploadState.IDLE, collection = CollectionState.OK)
    }

    private val moved = listOf("thing.mobility=moving\n")

    @Test
    fun anUnreadTargetNeverSetsTheSensorToMoving() = runTest {
        val source = uploadingHosted().apply { targetError = error(ProtocolError.BUSY, "busy") }
        val c = controller(source)
        advanceTimeBy(60_000)
        c.saveMobility(ThingMobility.MOVING)
        advanceTimeBy(60_000)
        assertNull(c.dialog.value)
        assertEquals(DeviceLocationResult.UPLOAD_UNREAD, c.state.value.location.result)
        assertEquals(DeviceUploadResult.READ_FAILED, c.state.value.upload.result)
        c.confirm()
        assertEquals(emptyList(), source.mobilitySent)

        // The next tap reads again.
        source.targetError = null
        c.saveMobility(ThingMobility.MOVING)
        advanceTimeBy(60_000)
        assertEquals(DeviceConfigDialog.PublishTrips(source.target), c.dialog.value)
        assertNull(c.state.value.location.result)
    }

    /** The first read after connecting, or any other, ends before the tap reads for itself. */
    @Test
    fun aTapWhileTheFirstReadRunsWaitsForIt() = runTest {
        val source = uploadingHosted()
        val gate = kotlinx.coroutines.CompletableDeferred<Unit>()
        source.statusGate = gate
        val c = controller(source)
        assertTrue(c.state.value.upload.working)
        c.saveMobility(ThingMobility.MOVING)
        assertTrue(c.state.value.location.working)
        assertNull(c.dialog.value)
        gate.complete(Unit)
        advanceTimeBy(60_000)
        assertEquals(DeviceConfigDialog.PublishTrips(source.target), c.dialog.value)
        assertEquals(emptyList(), source.mobilitySent)
    }

    /** Another phone moved the storage while a question was open. Each yes counts for the target it was asked about. */
    @Test
    fun aYesToMovingCountsForTheTargetItWasAskedAbout() = runTest {
        val own = ownStore.copy(on = true)
        for (asked in listOf(own, hostedTarget, null)) {
            val source = uploadingHosted().apply { target = asked }
            val c = controller(source)
            c.saveMobility(ThingMobility.MOVING)
            advanceTimeBy(60_000)
            assertEquals(if (asked == own) DeviceConfigDialog.MovingWhileUploading(own) else DeviceConfigDialog.PublishTrips(asked), c.dialog.value)
            source.target = hostedTarget.copy(on = true, gen = 9, prefix = "opensensor-space/other")
            c.confirm()
            advanceTimeBy(60_000)
            assertEquals(emptyList(), source.mobilitySent, "$asked")
            assertEquals(DeviceConfigDialog.PublishTrips(source.target), c.dialog.value, "$asked")

            source.readsBeforeFailure = 0
            c.confirm()
            advanceTimeBy(60_000)
            assertEquals(emptyList(), source.mobilitySent, "$asked")
            assertNull(c.dialog.value)
            assertEquals(DeviceLocationResult.UPLOAD_UNREAD, c.state.value.location.result, "$asked")

            source.readsBeforeFailure = null
            c.saveMobility(ThingMobility.MOVING)
            advanceTimeBy(60_000)
            c.confirm()
            advanceTimeBy(60_000)
            assertEquals(moved, source.mobilitySent, "$asked")
        }
    }

    /** Places that could be of Walkthru.Earth show the notice too, before Moving and before each start. */
    @Test
    fun theNoticeShowsAtEachPlaceThatIsNotSurelyAnotherOne() = runTest {
        val product = UploadTarget(on = false, kind = UploadKind.SOURCE_COOP, complete = true, gen = 3, sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "example", keySet = true), hostName = "", hostUrl = "")
        val unread = ownStore.copy(hostUrl = null)
        for ((place, notice) in listOf(hostedTarget to true, product to true, unread to true, ownStore to false)) {
            val source = hostedSource().apply {
                receiver = true
                target = place
            }
            val c = controller(source)
            c.saveMobility(ThingMobility.MOVING)
            advanceTimeBy(60_000)
            assertEquals(if (notice) DeviceConfigDialog.PublishTrips(place) else null, c.dialog.value, "$place")
            assertEquals(if (notice) emptyList() else moved, source.mobilitySent, "$place")
            c.dismiss()
            source.mobility = ThingMobility.MOVING
            for (start in listOf(UploadStart.ON, UploadStart.RETRY)) {
                if (start == UploadStart.ON) c.setUploadOn(true) else c.retryUpload()
                if (start == UploadStart.ON || notice) c.confirm()
                assertEquals(if (notice) DeviceConfigDialog.PublishTrips(place, start) else null, c.dialog.value, "$start $place")
                assertEquals(!notice, source.sent.isNotEmpty(), "$start $place")
                c.dismiss()
                source.sent.clear()
            }
        }
    }

    /** Files go up again, so they need the same two answers as a turn on. Without them upload goes on as it was. */
    @Test
    fun anotherOfferOfAMovingSensorNeedsBothAnswers() = runTest {
        val source = movingHosted(on = true)
        val c = controller(source)
        c.retryUpload()
        assertEquals(consent(UploadStart.RETRY, source).copy(trips = true), c.dialog.value)
        c.confirm()
        val notice = DeviceConfigDialog.PublishTrips(source.target, UploadStart.RETRY)
        assertEquals(notice, c.dialog.value)
        assertTrue(notice.uploadStaysOn)
        c.dismiss()
        assertTrue(source.sent.isEmpty())
        assertEquals(true, source.target?.on)
        c.retryUpload()
        c.confirm()
        c.confirm()
        assertEquals(listOf(mapOf(ConfigFields.UP_RETRY to "1")), source.sent)
        assertFalse(DeviceConfigDialog.PublishTrips(source.target, UploadStart.ON).uploadStaysOn)
        assertFalse(DeviceConfigDialog.PublishTrips(source.target).uploadStaysOn)
    }

    /** Its two files are public, and the board never deletes them. */
    @Test
    fun aTestAtAHostedPlaceAsksFirst() = runTest {
        val source = hostedSource().apply { target = hostedTarget }
        val c = controller(source)
        c.testUpload()
        assertEquals(consent(UploadStart.TEST, source), c.dialog.value)
        c.dismiss()
        assertTrue(source.sent.isEmpty())
        c.testUpload()
        c.confirm()
        assertEquals(listOf(mapOf(ConfigFields.UP_TEST to "1")), source.sent)

        c.dismiss()
        val own = hostedSource().apply { target = ownStore }
        controller(own).also { it.testUpload() }.also { assertNull(it.dialog.value) }
        assertEquals(listOf(mapOf(ConfigFields.UP_TEST to "1")), own.sent)
    }

    @Test
    fun aLostLinkClosesTheQuestionOfAHostedTest() = runTest {
        val source = hostedSource().apply { target = hostedTarget }
        val c = controller(source)
        c.testUpload()
        source.snapshot.value = source.snapshot.value.copy(connection = ConnectionState.Disconnected)
        assertNull(c.dialog.value)
    }

    /** The gateway takes no data file without the header. */
    @Test
    fun neverOverwriteStaysOnAtTheGateway() = runTest {
        val source = hostedSource().apply { target = hostedTarget }
        val c = controller(source)
        c.turnOffUploadCreateOnly()
        assertTrue(source.sent.isEmpty())
    }

    /** A commit alone keeps `up.on`, so files would become public with no confirmation for this place. */
    @Test
    fun aMoveToWalkthruEarthTurnsUploadOffUntilItIsConfirmed() = runTest {
        val source = hostedSource().apply { target = ownStore.copy(on = true) }
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        assertTrue(c.saveUpload(hostedSecret))
        assertEquals(false, c.state.value.upload.stored?.on)
        assertEquals(DeviceUploadResult.SAVED_OFF, c.state.value.upload.result)
        c.setUploadOn(true)
        assertEquals(consent(UploadStart.ON, source), c.dialog.value)
        assertTrue(UploadPreset.atWalkthru(c.state.value.upload.stored))
        c.confirm()
        assertEquals(true, c.state.value.upload.stored?.on)

        // The board does not say what its owner agreed to, so a later save there asks again too.
        c.openUploadForm()
        assertTrue(c.saveUpload(hostedSecret))
        assertEquals(false, c.state.value.upload.stored?.on)
        assertEquals(DeviceUploadResult.SAVED_OFF, c.state.value.upload.result)
    }

    /** One test for each way a running upload could reach the hosted place by a save. All end off. */
    @Test
    fun everySaveAtAPlaceOfWalkthruEarthEndsWithUploadOff() = runTest {
        val account = UploadTarget(
            on = true,
            kind = UploadKind.SOURCE_COOP,
            complete = true,
            gen = 1,
            createOnly = CreateOnly.AUTO,
            sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "opensensor-space", serviceAccount = "walkthru-earth--x", keySet = true),
            endpoint = "",
            publicEndpoint = "",
            prefix = "dev",
            sourceUrl = "",
            hostName = "",
            hostUrl = "",
        )
        val before = mapOf(
            "the source.coop account of Walkthru.Earth" to account,
            "the owner's store with that host name" to ownStore.copy(on = true, hostName = "Walkthru.Earth", hostUrl = "https://walkthru.earth"),
            "the hosted place itself" to hostedTarget.copy(on = true),
            "the hosted place without its keys" to hostedTarget.copy(on = true, complete = false, s3 = hostedTarget.s3?.copy(keyIdSet = false, secretSet = false)),
        )
        for ((name, target) in before) {
            val source = hostedSource().apply { this.target = target }
            val c = controller(source)
            c.openUploadForm()
            c.chooseUploadPreset(UploadPreset.HOSTED)
            assertTrue(c.saveUpload(hostedSecret), name)
            assertEquals(HOST_ENDPOINT, source.target?.endpoint, name)
            assertEquals(false, source.target?.on, name)
            assertEquals("0", source.sent.single { ConfigFields.UP_COMMIT in it }[ConfigFields.UP_ON], "in one request with the commit, $name")
        }
    }

    /** Another phone moved the sensor to a running store of its own while the form was open. */
    @Test
    fun aSaveOnAnOldReadEndsWithUploadOffToo() = runTest {
        val source = hostedSource().apply { target = hostedTarget }
        val c = controller(source)
        c.openUploadForm()
        source.target = ownStore.copy(on = true)
        assertTrue(c.saveUpload(hostedSecret))
        assertEquals(HOST_ENDPOINT, source.target?.endpoint)
        assertEquals(false, source.target?.on)
    }

    /** At Simple the form has no host name, so only the store itself tells whose place it is. */
    @Test
    fun theValuesOfTheGuideTypedByHandAreThePlaceOfWalkthruEarth() = runTest {
        for (endpoint in listOf(HOST_ENDPOINT, "https://opensensor-gateway.walkthru-earth.workers.dev", "https://gateway.example.org")) {
            val source = hostedSource().apply { target = ownStore.copy(on = true) }
            val c = controller(source, DetailLevel.SIMPLE)
            c.openUploadForm()
            c.editUpload(UploadField.ENDPOINT, endpoint)
            c.editUpload(UploadField.PUBLIC_ENDPOINT, "https://data.source.coop")
            c.editUpload(UploadField.REGION, "us-west-2")
            c.editUpload(UploadField.BUCKET, "walkthru-earth")
            c.editUpload(UploadField.PREFIX, "opensensor-space/dev")
            assertTrue(c.saveUpload(UploadSecrets(keyId = THING, secret = SECRET)), endpoint)
            assertEquals(endpoint, source.target?.endpoint)
            assertEquals(false, source.target?.on, endpoint)
            source.sent.clear()
            c.testUpload()
            assertTrue(source.sent.isEmpty(), endpoint)
            assertEquals(consent(UploadStart.TEST, source), c.dialog.value, endpoint)
        }
    }

    private fun DeviceConfigController.start(start: UploadStart) = when (start) {
        UploadStart.ON -> setUploadOn(true)
        UploadStart.TEST -> testUpload()
        UploadStart.RETRY -> retryUpload()
    }

    /** The card still shows the owner's store, and another phone moved the sensor since. */
    @Test
    fun everyStartReadsTheTargetAgainAndAsksForThatPlace() = runTest {
        for (start in UploadStart.entries) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            source.target = hostedTarget
            c.start(start)
            assertTrue(source.sent.isEmpty(), "$start")
            assertEquals(consent(start, source), c.dialog.value, "$start")
            assertEquals(hostedTarget, c.state.value.upload.stored, "$start")
            c.dismiss()
            assertTrue(source.sent.isEmpty(), "$start")
            c.start(start)
            c.confirm()
            val key = when (start) {
                UploadStart.ON -> ConfigFields.UP_ON
                UploadStart.TEST -> ConfigFields.UP_TEST
                UploadStart.RETRY -> ConfigFields.UP_RETRY
            }
            assertEquals(listOf(mapOf(key to "1")), source.sent, "$start")
        }
    }

    /** The yes was for the owner's store, and the sensor moved while the question was open. */
    @Test
    fun aYesCountsOnlyForTheTargetTheQuestionWasAbout() = runTest {
        for (start in UploadStart.entries) {
            val source = hostedSource().apply { target = if (start == UploadStart.ON) ownStore else hostedTarget }
            val c = controller(source)
            c.start(start)
            source.target = hostedTarget.copy(prefix = "other")
            c.confirm()
            assertTrue(source.sent.isEmpty(), "$start")
            assertEquals(consent(start, source), c.dialog.value, "$start")
            c.confirm()
            assertEquals(1, source.sent.size, "$start")
        }
    }

    @Test
    fun aTargetTheAppCannotReadStartsNothing() = runTest {
        for (start in UploadStart.entries) {
            for (confirming in listOf(false, true)) {
                val source = hostedSource().apply { target = hostedTarget }
                val c = controller(source)
                if (confirming) c.start(start)
                source.targetError = error(ProtocolError.BUSY, "busy")
                if (confirming) c.confirm() else c.start(start)
                advanceTimeBy(60_000)
                val upload = c.state.value.upload
                assertTrue(source.sent.isEmpty(), "$start $confirming")
                assertNull(c.dialog.value, "$start $confirming")
                assertEquals(DeviceUploadResult.READ_FAILED, upload.result, "$start $confirming")
                assertTrue(upload.stale, "$start $confirming")
                assertFalse(upload.working || upload.testing, "$start $confirming")
            }
        }
    }

    /** Another commit landed after the last read, or the board does not answer for its count. */
    @Test
    fun aCommitAfterTheLastReadStopsTheStart() = runTest {
        for (start in UploadStart.entries) {
            for (silent in listOf(false, true)) {
                val source = hostedSource().apply { target = ownStore }
                val c = controller(source)
                if (start == UploadStart.ON) c.start(start)
                if (silent) source.genReadsBeforeFailure = 0
                source.afterPick = { if (!silent) source.target = hostedTarget.copy(gen = 2) }
                if (start == UploadStart.ON) c.confirm() else c.start(start)
                advanceTimeBy(60_000)
                assertTrue(source.sent.isEmpty(), "$start $silent")
                assertTrue(c.state.value.upload.stale, "$start $silent")
                assertFalse(c.state.value.upload.working || c.state.value.upload.testing, "$start $silent")
            }
        }
    }

    /** The save landed, its read back failed, and the card still knows the old store. */
    @Test
    fun aTestAfterAFailedReadBackAsksForTheNewPlace() = runTest {
        val source = hostedSource().apply { target = ownStore }
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        source.readsBeforeFailure = 0
        c.saveUpload(hostedSecret)
        source.readsBeforeFailure = null
        assertTrue(c.state.value.upload.stale)
        c.closeUploadForm()
        source.sent.clear()
        c.testUpload()
        assertTrue(source.sent.isEmpty())
        assertEquals(consent(UploadStart.TEST, source), c.dialog.value)
    }

    /** It commits every value of the card again, which could move the sensor back to a place it left. */
    @Test
    fun turningNeverOverwriteOffSendsNothingOnAnOldRead() = runTest {
        for (fails in listOf(false, true)) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            if (fails) source.targetError = error(ProtocolError.BUSY, "busy") else source.target = hostedTarget
            c.turnOffUploadCreateOnly()
            advanceTimeBy(60_000)
            assertTrue(source.sent.isEmpty(), "$fails")
            assertEquals(DeviceUploadResult.READ_FAILED, c.state.value.upload.result, "$fails")
        }
        val source = hostedSource().apply { target = ownStore.copy(on = true, hostName = "Walkthru.Earth", hostUrl = "https://walkthru.earth", sourceUrl = "https://example.org") }
        val c = controller(source)
        c.turnOffUploadCreateOnly()
        assertEquals(CreateOnly.OFF, source.target?.createOnly)
        assertEquals(false, source.target?.on)
        assertEquals(DeviceUploadResult.SAVED_OFF, c.state.value.upload.result)
    }

    /** The choice of the words the owner says yes to. */
    @Test
    fun theConsentTextFollowsThePlace() {
        val refused = Res.string.upload_on_consent_hosted to Res.string.upload_on_consent_moving_asked
        val product = UploadTarget(kind = UploadKind.SOURCE_COOP, sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "opensensor-space"))
        assertEquals(refused, consentText(hostedTarget))
        assertEquals(refused, consentText(hostedTarget.copy(endpoint = "https://gateway.example.org", hostName = "", hostUrl = "")))
        assertEquals(Res.string.upload_on_consent_hosted to Res.string.upload_on_consent_moving, consentText(product))
        assertEquals(Res.string.upload_on_consent to null, consentText(ownStore))
    }

    /** Title, words and button of each question, and what comes before the words when the place is not known. */
    @Test
    fun eachStartAsksWithTheWordsOfItsPlace() {
        fun words(start: UploadStart, target: UploadTarget) = consentWords(DeviceConfigDialog.UploadConsent(start, target))
        val unknown = hostedTarget.copy(hostName = null)
        assertEquals(ConsentWords(Res.string.upload_test, Res.string.upload_test_hosted_confirm, Res.string.upload_test_hosted_button, binds = Res.string.upload_store_test_binds, place = HostedPlace.PRODUCTION), words(UploadStart.TEST, hostedTarget))
        assertEquals(
            ConsentWords(Res.string.upload_test, Res.string.upload_test_unknown_confirm, Res.string.upload_test_hosted_button, before = Res.string.upload_unknown_place),
            words(UploadStart.TEST, ownStore.copy(hostName = null)),
        )
        assertEquals(Res.string.upload_test_hosted_confirm, words(UploadStart.TEST, unknown).body, "its endpoint still tells")
        for ((start, title) in listOf(UploadStart.ON to Res.string.upload_on_button, UploadStart.RETRY to Res.string.upload_retry)) {
            assertEquals(ConsentWords(title, Res.string.upload_on_consent_hosted, Res.string.upload_on_button, moving = Res.string.upload_on_consent_moving_asked, binds = Res.string.upload_store_file_binds, place = HostedPlace.PRODUCTION), words(start, hostedTarget))
            assertEquals(ConsentWords(title, Res.string.upload_on_consent, Res.string.upload_on_button), words(start, ownStore))
            assertEquals(ConsentWords(title, Res.string.upload_on_consent, Res.string.upload_on_button, before = Res.string.upload_unknown_place), words(start, ownStore.copy(endpoint = null)))
        }
    }

    /** The board starts a waiting test at the target it holds then, so a save there would move the test. */
    @Test
    fun aSaveToWalkthruEarthWaitsForATestOnTheBoard() = runTest {
        val running = UploadStatus(state = UploadState.UPLOADING, test = UploadTest(state = UploadTestState.RUNNING))
        val cases = listOf(running to DeviceUploadResult.TEST_WAITS, running.copy(test = UploadTest()) to DeviceUploadResult.TEST_UNKNOWN, null to DeviceUploadResult.TEST_UNKNOWN)
        for ((page11, result) in cases) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            c.openUploadForm()
            c.chooseUploadPreset(UploadPreset.HOSTED)
            // It started after the last read of the card.
            if (page11 == null) source.statusFails = true else source.status = page11
            c.saveUpload(hostedSecret)
            advanceTimeBy(60_000)
            val upload = c.state.value.upload
            assertTrue(source.sent.isEmpty(), "$result")
            assertEquals(result, upload.result)
            assertEquals(UploadPreset.HOSTED, upload.form?.preset)
            assertEquals(0, upload.plansSent, "the card keeps the typed secret")
            assertFalse(upload.working)

            source.statusFails = false
            source.status = UploadStatus(state = UploadState.OFF, test = UploadTest(state = UploadTestState.DONE))
            c.saveUpload(hostedSecret)
            assertEquals(HOST_ENDPOINT, source.target?.endpoint)
            assertEquals(1, c.state.value.upload.plansSent)
        }
        val own = hostedSource().apply { target = ownStore }
        val c = controller(own)
        c.openUploadForm()
        c.editUpload(UploadField.PREFIX, "prod")
        own.status = running
        c.saveUpload(UploadSecrets.NONE)
        assertEquals("prod", own.target?.prefix, "the owner's own storage needs no wait")
    }

    /** A value the app cannot read, or a kind of a later firmware, could be a place of Walkthru.Earth. */
    @Test
    fun aPlaceTheAppCannotRecogniseAsksFirst() = runTest {
        val s3 = checkNotNull(ownStore.s3)
        val coop = UploadTarget(kind = UploadKind.SOURCE_COOP, complete = true, gen = 1, sourceCoop = SourceCoopTarget(product = "x"), hostName = "", hostUrl = "")
        val unknown = listOf(
            ownStore.copy(endpoint = null),
            ownStore.copy(hostName = null),
            ownStore.copy(hostUrl = null),
            ownStore.copy(s3 = s3.copy(bucket = null)),
            ownStore.copy(s3 = s3.copy(flavor = null)),
            coop,
            ownStore.copy(kind = null, kindText = "later", s3 = null),
        )
        for (target in unknown) {
            for (start in listOf(UploadStart.TEST, UploadStart.RETRY)) {
                val source = hostedSource().apply { this.target = target }
                val c = controller(source)
                c.start(start)
                assertTrue(source.sent.isEmpty(), "$start $target")
                assertEquals(consent(start, source), c.dialog.value, "$start")
                c.confirm()
                assertEquals(1, source.sent.size, "$start $target")
            }
            val source = hostedSource().apply { this.target = target }
            controller(source).turnOffUploadCreateOnly()
            assertTrue(source.sent.isEmpty(), "a commit would write what the app cannot read")
        }
        val known = listOf(
            ownStore.copy(publicEndpoint = null),
            ownStore.copy(endpoint = null, s3 = s3.copy(flavor = S3Flavor.AWS)),
            coop.copy(sourceCoop = SourceCoopTarget(account = "example")),
        )
        for (target in known) {
            val source = hostedSource().apply { this.target = target }
            val c = controller(source)
            c.testUpload()
            assertNull(c.dialog.value, "$target")
            assertEquals(1, source.sent.size, "$target")
        }
    }

    @Test
    fun aKindTheAppDoesNotKnowIsAnotherTargetAfterAnyCommit() {
        val later = UploadTarget(on = false, kindText = "later", gen = 1)
        assertTrue(later.sameAs(later.copy(on = true)))
        assertFalse(later.sameAs(later.copy(gen = 2)), "the app cannot read what changed")
        assertFalse(later.sameAs(later.copy(kindText = "other")))
        assertTrue(ownStore.sameAs(ownStore.copy(gen = 9)), "the values the app can read decide")
    }

    @Test
    fun aTargetThatIsNotCompleteStartsNothing() = runTest {
        for (start in UploadStart.entries) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            source.target = ownStore.copy(complete = false)
            c.start(start)
            assertNull(c.dialog.value, "$start")
            assertTrue(source.sent.isEmpty(), "$start")
        }
    }

    /** On a poor link the answer for the count is lost once, and the second read has it. */
    @Test
    fun oneLostAnswerForTheCountDoesNotEndAStart() = runTest {
        for (start in UploadStart.entries) {
            val source = hostedSource().apply { target = hostedTarget }
            val c = controller(source)
            c.start(start)
            source.genFailures = 1
            c.confirm()
            assertEquals(1, source.sent.size, "$start")
        }
    }

    /** A board that does not say its count gets nothing for a place of Walkthru.Earth. */
    @Test
    fun aHostedPlaceWithoutACountGetsNothing() = runTest {
        for (start in UploadStart.entries) {
            val source = hostedSource().apply { target = hostedTarget.copy(gen = null) }
            val c = controller(source)
            c.start(start)
            c.confirm()
            assertTrue(source.sent.isEmpty(), "$start")
            assertEquals(DeviceUploadResult.READ_FAILED, c.state.value.upload.result, "$start")
        }
    }

    /** The phone still marks the link busy right after the app's own read. */
    @Test
    fun theBusySignOfTheOwnReadDoesNotStopAStart() = runTest {
        for (start in UploadStart.entries) {
            val source = hostedSource().apply { target = hostedTarget }
            val c = controller(source)
            c.start(start)
            source.busyAfterRead = true
            c.confirm()
            assertEquals(1, source.sent.size, "$start")
        }
    }

    /** Lets another phone move the sensor to [hostedTarget] after the last count, just before `up.on=1` arrives. */
    private fun UploadSource.moveBeforeTheTurnOn() {
        var picks = 0
        afterPick = { if (++picks == 3) target = hostedTarget.copy(gen = 2) }
    }

    /** The gap the protocol leaves. The read back finds it. */
    @Test
    fun aTurnOnThatReachedAnotherTargetIsTurnedOffAgain() = runTest {
        for (lost in listOf(false, true)) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            c.setUploadOn(true)
            source.moveBeforeTheTurnOn()
            if (lost) source.silentOn = ConfigFields.UP_ON
            c.confirm()
            advanceTimeBy(60_000)
            val upload = c.state.value.upload
            assertEquals(listOf("1", "0"), source.sent.map { it[ConfigFields.UP_ON] }, "$lost")
            assertEquals(false, source.target?.on, "$lost")
            assertEquals(DeviceUploadResult.OFF_AGAIN, upload.result, "$lost")
            assertEquals(source.target, upload.stored, "$lost")
            assertFalse(upload.stale || upload.working, "$lost")
        }
    }

    /** The turn off fails as well. The card says so, its switch still turns off, and the next read tries again. */
    @Test
    fun aTurnOffThatFailsIsSaidAndTriedAgainWithTheNextRead() = runTest {
        for (tap in listOf(false, true)) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            c.setUploadOn(true)
            source.moveBeforeTheTurnOn()
            source.offFails = true
            c.confirm()
            advanceTimeBy(60_000)
            var upload = c.state.value.upload
            assertEquals(true, source.target?.on)
            assertEquals(DeviceUploadResult.MAY_BE_ON, upload.result)
            assertTrue(upload.stale && upload.switchOn)
            assertFalse(upload.working)

            c.retryUploadRead()
            advanceTimeBy(60_000)
            assertEquals(DeviceUploadResult.MAY_BE_ON, c.state.value.upload.result, "still not off")

            source.offFails = false
            if (tap) c.setUploadOn(false) else c.retryUploadRead()
            upload = c.state.value.upload
            assertEquals(false, source.target?.on)
            assertEquals(if (tap) DeviceUploadResult.TURNED_OFF else DeviceUploadResult.OFF_AGAIN, upload.result)
            assertFalse(upload.stale || upload.switchOn)

            // Settled, so a turn on of another phone is not touched.
            source.target = hostedTarget.copy(on = true)
            c.retryUploadRead()
            assertEquals(true, source.target?.on)
        }
    }

    /** The next read finds it off already, so what another phone turns on later is not touched. */
    @Test
    fun aTurnOffByAnotherPhoneSettlesItToo() = runTest {
        val source = hostedSource().apply { target = ownStore }
        val c = controller(source)
        c.setUploadOn(true)
        source.moveBeforeTheTurnOn()
        source.offFails = true
        c.confirm()
        advanceTimeBy(60_000)
        source.offFails = false
        source.target = hostedTarget
        c.retryUploadRead()
        assertNull(c.state.value.upload.result)
        source.target = hostedTarget.copy(on = true)
        c.retryUploadRead()
        assertEquals(true, source.target?.on)
    }

    /** The link dropped before the read back. The next link settles it, for the same sensor only. */
    @Test
    fun aLinkLostBeforeTheReadBackIsSettledOnTheNextOne() = runTest {
        val another = "11111111-6a7d-4e58-9b1c-2d4f6a8e0c13"
        val cases = listOf(Triple(hostedTarget, THING, false), Triple(ownStore, THING, true), Triple(hostedTarget, another, true))
        for ((now, thing, staysOn) in cases) {
            val source = hostedSource().apply { target = ownStore }
            val c = controller(source)
            c.setUploadOn(true)
            val open = source.snapshot.value
            source.afterWrite = {
                source.afterWrite = null
                source.targetError = IllegalStateException("closed")
                source.snapshot.value = open.copy(connection = ConnectionState.Disconnected)
            }
            c.confirm()
            assertEquals(true, source.target?.on)
            source.targetError = null
            source.target = now.copy(on = true, gen = 2)
            source.snapshot.value = open.copy(info = open.info?.copy(thing = thing))
            advanceTimeBy(60_000)
            assertEquals(staysOn, source.target?.on, "$now $thing")
            assertEquals(if (staysOn) null else DeviceUploadResult.OFF_AGAIN, c.state.value.upload.result, "$now $thing")
        }
    }

    /** The switch is on, and so turns off, whenever upload is on or nobody knows. */
    @Test
    fun theSwitchTurnsOffWhateverTheCardKnows() = runTest {
        val upload = DeviceUploadState(supported = true, stored = ownStore, status = UploadStatus(state = UploadState.OFF))
        assertFalse(upload.switchOn)
        assertFalse(upload.copy(stale = true).switchOn, "the last answer was off")
        assertTrue(upload.copy(stored = ownStore.copy(on = null)).switchOn)
        assertTrue(upload.copy(status = UploadStatus(state = UploadState.IDLE), stale = true).switchOn, "page 11 said on")
        assertFalse(upload.copy(status = UploadStatus(state = UploadState.UPLOADING)).switchOn, "page 11 is late after a turn off")
        for (on in listOf(true, null)) assertTrue(upload.copy(stored = ownStore.copy(on = on), stale = true).switchOn, "$on")

        val source = hostedSource().apply { target = hostedTarget.copy(on = true) }
        val c = controller(source)
        source.targetError = IllegalStateException("no answer")
        c.testUpload()
        advanceTimeBy(60_000)
        assertTrue(c.state.value.upload.stale && c.state.value.upload.switchOn)
        c.setUploadOn(false)
        assertEquals(listOf(mapOf(ConfigFields.UP_ON to "0")), source.sent)
        assertEquals(DeviceUploadResult.TURNED_OFF, c.state.value.upload.result)
        assertFalse(c.state.value.upload.switchOn, "the board took it")
    }

    /** One lost answer, a test that runs, or a first read that failed do not keep upload on. */
    @Test
    fun offGoesOutOnAPoorLinkDuringATestAndBeforeTheFirstRead() = runTest {
        val poor = hostedSource().apply { target = ownStore.copy(on = true) }
        controller(poor).also { poor.failOn = ConfigFields.UP_ON to IllegalStateException("no answer") }.setUploadOn(false)
        advanceTimeBy(60_000)
        assertEquals(false, poor.target?.on)

        val busy = hostedSource().apply { target = ownStore.copy(on = true) }
        val testing = controller(busy)
        testing.testUpload()
        assertTrue(testing.state.value.upload.testing)
        testing.setUploadOn(false)
        assertEquals(false, busy.target?.on)
        assertTrue(testing.state.value.upload.testing, "the test goes on")

        val unread = hostedSource().apply {
            target = ownStore.copy(on = true)
            targetError = IllegalStateException("no answer")
        }
        val c = controller(unread)
        advanceTimeBy(60_000)
        assertTrue(c.state.value.upload.shown && c.state.value.upload.supported == null)
        c.setUploadOn(false)
        advanceTimeBy(60_000)
        assertEquals(false, unread.target?.on)
        assertTrue(c.state.value.upload.shown)
        assertEquals(DeviceUploadResult.TURNED_OFF, c.state.value.upload.result)
    }

    @Test
    fun aSaveOfTheOwnersStorageKeepsUploadAsItWas() = runTest {
        val source = hostedSource().apply { target = ownStore.copy(on = true) }
        val c = controller(source)
        c.openUploadForm()
        c.editUpload(UploadField.PREFIX, "prod")
        assertTrue(c.saveUpload(UploadSecrets.NONE))
        assertTrue(source.sent.none { ConfigFields.UP_ON in it })
        assertEquals(true, c.state.value.upload.stored?.on)
    }

    /** The consent for a public place also covers values the owner typed by hand. */
    @Test
    fun aPlaceOfWalkthruEarthIsKnownByItsGatewayItsAccountOrItsHostName() {
        assertTrue(UploadPreset.atWalkthru(hostedTarget))
        for (port in listOf("", ":443")) assertTrue(UploadPreset.atWalkthru(ownStore.copy(endpoint = HOST_ENDPOINT + port)))
        val product = UploadTarget(kind = UploadKind.SOURCE_COOP, sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "opensensor-space"))
        assertTrue(UploadPreset.atWalkthru(product))
        assertFalse(UploadPreset.atGateway(product), "it takes a moving sensor")
        assertFalse(UploadPreset.atWalkthru(product.copy(sourceCoop = SourceCoopTarget(account = "example"))))
        assertTrue(UploadPreset.atWalkthru(ownStore.copy(hostName = " walkthru.earth ")))
        assertTrue(UploadPreset.atWalkthru(ownStore.copy(hostUrl = "https://walkthru.earth/air")))
        // An owner with an account of their own there names the same host, so only the page in our account tells the place.
        val named = ownStore.copy(hostName = "Source Cooperative")
        for (page in listOf("https://source.coop/walkthru-earth/opensensor-space", "https://source.coop/walkthru-earth", "https://SOURCE.coop/walkthru-earth/")) assertTrue(UploadPreset.atWalkthru(named.copy(hostUrl = page)), page)
        for (page in listOf("", "https://source.coop", "https://source.coop/example/air", "https://source.coop/walkthru-earth-2/air", "https://example.org/walkthru-earth/air")) assertFalse(UploadPreset.atWalkthru(named.copy(hostUrl = page)), page)
        assertFalse(UploadPreset.atWalkthru(product.copy(sourceCoop = SourceCoopTarget(account = "example"), hostName = "Source Cooperative", hostUrl = "https://source.coop/example/air")))
        assertTrue(UploadPreset.atWalkthru(hostedTarget.copy(hostName = "Walkthru.Earth", hostUrl = "https://walkthru.earth")), "an older target")
        val typed = ownStore.copy(s3 = ownStore.s3?.copy(bucket = "walkthru-earth"), publicEndpoint = "https://data.source.coop")
        assertTrue(UploadPreset.atGateway(typed.copy(endpoint = "https://gateway.example.org")), "a name the app does not know")
        assertTrue(UploadPreset.atWalkthru(typed.copy(endpoint = "https://data.source.coop", publicEndpoint = "")))
        assertFalse(UploadPreset.atGateway(typed.copy(endpoint = "https://data.source.coop")))
        assertFalse(UploadPreset.atGateway(typed.copy(endpoint = "https://data.source.coop", publicEndpoint = "")))
        for (other in listOf("https://notwalkthru.earth", "https://walkthru.earth.example.org")) assertFalse(UploadPreset.atWalkthru(ownStore.copy(endpoint = other)), other)
        assertFalse(UploadPreset.atWalkthru(ownStore))
        assertFalse(UploadPreset.atWalkthru(null as UploadTarget?))
    }

    @Test
    fun onlyTheHostedValuesReadAsHosted() {
        assertEquals(UploadPreset.HOSTED, UploadPreset.of(hostedTarget, THING))
        assertEquals(UploadPreset.HOSTED, UploadPreset.of(hostedTarget.copy(createOnly = CreateOnly.OFF, caSet = true), THING), "Save sets both right")
        val s3 = checkNotNull(hostedTarget.s3)
        listOf(
            hostedTarget.copy(s3 = s3.copy(bucket = "example")),
            hostedTarget.copy(s3 = s3.copy(region = null)),
            hostedTarget.copy(s3 = s3.copy(style = S3Style.VIRTUAL)),
            hostedTarget.copy(endpoint = "https://gateway.example.org"),
            hostedTarget.copy(publicEndpoint = ""),
            hostedTarget.copy(publicEndpoint = null),
            hostedTarget.copy(prefix = "dev"),
            hostedTarget.copy(prefix = null),
            hostedTarget.copy(hostName = ""),
            hostedTarget.copy(hostUrl = "https://example.org"),
            hostedTarget.copy(sourceUrl = null),
            hostedTarget.copy(sourceUrl = "https://registry.opensensor.space/#${THING.replace('3', '4')}"),
            ownStore,
        ).forEach { assertEquals(UploadPreset.CUSTOM, UploadPreset.of(it, THING), "$it") }
        assertEquals(UploadPreset.CUSTOM, UploadPreset.of(hostedTarget, null))
    }

    @Test
    fun withoutTheThingUuidTheHostedPlaceIsNotOffered() = runTest {
        assertEquals(UploadPreset.entries.toList(), UploadPreset.offered(THING))
        for (thing in listOf(null, "", "fixture", THING.uppercase(), "$THING-1")) {
            assertEquals(UploadPreset.entries - UploadPreset.HOSTED, UploadPreset.offered(thing), "$thing")
            val c = controller(hostedSource(thing))
            c.openUploadForm()
            c.chooseUploadPreset(UploadPreset.HOSTED)
            assertNull(c.state.value.upload.form?.preset, "$thing")
            assertNull(c.state.value.upload.form?.draft, "$thing")
        }
    }

    @Test
    fun theHostedValuesFitTheLimitsOfTheBoard() {
        val board = UploadTarget(publicEndpoint = "")
        for (page in listOf(null, "https://example.org/" + "a".repeat(76))) {
            val draft = checkNotNull(UploadPreset.hostedDraft(THING, page))
            assertEquals(page ?: registryRow, draft.sourceUrl)
            val plan = UploadRequests.plan(draft.copy(keyId = THING, secret = SECRET), board, ownerProvider = "Osu school", nowEpochS = NOW_S)
            assertTrue(plan is UploadPlan.Ready, "$plan")
            plan.requests.forEach { assertTrue(it.encode().encodeToByteArray().size <= UploadRequests.BODY_MAX) }
        }
        assertEquals(registryRow, UploadPreset.hostedDraft(THING, "http://example.org")?.sourceUrl, "a link the board refuses")
    }

    @Test
    fun theHostedValuesAreFixedAndLeaveWithTheirPreset() = runTest {
        val c = controller(hostedSource())
        val draft = { c.state.value.upload.form?.draft }
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        c.editUpload(UploadField.PREFIX, "dev")
        c.editUpload(UploadField.CREATE_ONLY, "off")
        c.editUploadCa(CaChange.Replace("x"))
        assertEquals(UploadPreset.hostedDraft(THING), draft())
        c.chooseUploadPreset(UploadPreset.CUSTOM)
        assertEquals("", draft()?.endpoint)
        assertEquals("", draft()?.publicEndpoint)
        assertEquals("", draft()?.bucket)
        assertEquals("", draft()?.hostName, "Simple does not show this field, so it must not stay")
        assertEquals("", draft()?.sourceUrl)
    }

    /** The board keeps it between two generic targets, and would then trust no other server. */
    @Test
    fun aCertificateOfTheStoreBeforeIsClearedForTheHostedPlace() = runTest {
        val source = hostedSource().apply { target = ownStore.copy(caSet = true) }
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.HOSTED)
        assertTrue(c.saveUpload(hostedSecret))
        assertTrue(source.sent.any { it[ConfigFields.UP_CA] == "" })
        assertEquals(DeviceUploadResult.SAVED, c.state.value.upload.result)
    }

    /** A hosted key opens the folder of one Thing, so no key goes from one place to the other. */
    @Test
    fun betweenTheHostedPlaceAndAnotherStoreTheKeysAreEnteredAgain() = runTest {
        // The third holds a key at the gateway, but nobody can tell of which Thing.
        val byHand = hostedTarget.copy(hostName = "", hostUrl = "", sourceUrl = "")
        for ((stored, own) in listOf(ownStore to UploadPreset.CUSTOM, hostedTarget to UploadPreset.HOSTED, byHand to UploadPreset.CUSTOM)) {
            val source = hostedSource().apply { target = stored }
            val c = controller(source)
            c.openUploadForm()
            val before = c.state.value.upload.form
            assertEquals(own, before?.preset)
            assertTrue(c.state.value.upload.secretStored(UploadField.SECRET))
            c.chooseUploadPreset(if (own == UploadPreset.HOSTED) UploadPreset.CUSTOM else UploadPreset.HOSTED)
            assertFalse(c.state.value.upload.secretStored(UploadField.SECRET))
            assertFalse(c.saveUpload(UploadSecrets.NONE))
            assertEquals(UploadProblem.REQUIRED, c.state.value.upload.problems(UploadSecrets.NONE)[UploadField.SECRET])
            assertTrue(source.sent.isEmpty())
        }
    }

    @Test
    fun leavingTheHostedPlaceForAnotherBucketAtItsAddressAsksForTheKey() = runTest {
        val source = hostedSource().apply { target = hostedTarget }
        val c = controller(source)
        c.openUploadForm()
        c.chooseUploadPreset(UploadPreset.CUSTOM)
        c.editUpload(UploadField.ENDPOINT, HOST_ENDPOINT)
        c.editUpload(UploadField.BUCKET, "another-bucket")
        assertFalse(c.state.value.upload.secretStored(UploadField.SECRET))
    }

    /** The gateway of Walkthru.Earth says more than the class of the error. Another store may use the same word. */
    @Test
    fun eachCodeOfTheGatewayHasItsOwnWords() {
        val codes = listOf("MovingThing", "LicenseNotAllowed", "PublicEndpointWrong", "InvalidItem", "InvalidCollection", "InvalidAccessKeyId", "SignatureDoesNotMatch", "DateInFuture")
        assertEquals(codes.size, codes.map { errorText(UploadError.REJECTED, it, gateway = true) }.toSet().size)
        for (code in codes) {
            assertTrue(errorText(UploadError.REJECTED, code, gateway = true) != errorText(UploadError.REJECTED), code)
            assertEquals(errorText(UploadError.REJECTED), errorText(UploadError.REJECTED, code, gateway = false), code)
        }
        for (code in listOf(null, "", "AccessDenied")) assertEquals(errorText(UploadError.AUTH), errorText(UploadError.AUTH, code, gateway = true))
        // Any store may say it, with the status 400 and in this spelling only.
        for (gateway in listOf(true, false)) {
            assertEquals(Res.string.upload_err_not_accepted, errorText(UploadError.REJECTED, "ObjectNotAccepted", gateway, http = 400))
            for ((code, http) in listOf("ObjectNotAccepted" to 403, "ObjectNotAccepted" to null, "objectNotAccepted" to 400)) assertEquals(errorText(UploadError.REJECTED), errorText(UploadError.REJECTED, code, gateway, http))
        }
    }

    @Test
    fun eachPresetLinksItsGuide() {
        assertEquals("https://github.com/walkthru-earth/opensensor-registry/blob/main/docs/hosting.md", UploadPreset.HOSTED.guideUrl)
        assertEquals("${UploadPreset.GUIDE}#sourcecoop", UploadPreset.SOURCE_COOP.guideUrl)
    }
}
