package space.opensensor.device

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.runTest
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.BleConfig
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Style
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.SourceCoopTarget
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.publish_no_host_url
import space.opensensor.device.resources.publish_no_provider
import space.opensensor.device.resources.publish_no_source_url
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import space.opensensor.stac.CollectionPreview
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertNotEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val THING = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"

private val SITE = ThingSite(title = "Osu roof air", provider = "Osu school", url = "https://example.org/osu", description = "Air on the school roof.")

private val TARGET = UploadTarget(
    on = true,
    kind = UploadKind.S3,
    kindText = "s3",
    complete = true,
    gen = 1,
    s3 = S3Target(flavor = S3Flavor.AWS, region = "eu-central-1", bucket = "osu-air", style = S3Style.VIRTUAL, keyIdSet = true, secretSet = true),
    endpoint = "",
    prefix = "dev",
    hostName = "",
    hostUrl = "",
    sourceUrl = "",
)

private val INFO = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", thing = THING)

/**
 * The publish preview of the Cloud upload card (#266) follows the saved site and target the card read,
 * names the page 11 reason when the board refuses, and never reads the form or its keys.
 */
@OptIn(ExperimentalCoroutinesApi::class)
class PublishPreviewTest {
    init {
        Metrics.install(emptyList())
    }

    private fun state(site: ThingSite? = SITE, target: UploadTarget? = TARGET, mobility: ThingMobility? = ThingMobility.FIXED) = DeviceConfigUiState(
        snapshot = DeviceConfigSnapshot(address = "AA", connection = ConnectionState.Ready(247), transport = TransportKind.BLE, info = INFO),
        site = if (site == null) DeviceSiteState() else DeviceSiteState(supported = true, stored = site, draft = site),
        location = DeviceLocationState(mobility = mobility),
        upload = DeviceUploadState(supported = true, stored = target),
    )

    @Test
    fun eachInputThatChangesThePreviewChangesTheRememberKey() {
        val base = state()
        val changes = mapOf(
            "site name" to base.copy(site = base.site.copy(stored = SITE.copy(title = "Osu yard air"))),
            "organisation" to base.copy(site = base.site.copy(stored = SITE.copy(provider = ""))),
            "site keys" to base.copy(site = DeviceSiteState(supported = false)),
            "site stale" to base.copy(site = base.site.copy(stale = true)),
            "target bucket" to base.copy(upload = base.upload.copy(stored = TARGET.copy(s3 = TARGET.s3?.copy(bucket = "osu-yard")))),
            "target incomplete" to base.copy(upload = base.upload.copy(stored = TARGET.copy(complete = false))),
            "target stale" to base.copy(upload = base.upload.copy(stale = true)),
            "thing id" to base.copy(snapshot = base.snapshot.copy(info = INFO.copy(thing = null))),
            "mobility" to base.copy(location = base.location.copy(mobility = ThingMobility.MOVING)),
        )
        for ((name, changed) in changes) {
            assertNotEquals(base.publishPreview, changed.publishPreview, "$name does not change the preview")
            assertNotEquals(base.publishPreviewInputs, changed.publishPreviewInputs, "$name is not a remember key")
        }
        val typing = base.copy(site = base.site.copy(draft = SITE.copy(title = "typed")))
        assertEquals(base.publishPreviewInputs, typing.publishPreviewInputs, "a draft must not rebuild the preview")
    }

    @Test
    fun theRegistryHintComesAfterTheFirstUploadToAnOwnStore() {
        val sent = UploadStatus(state = UploadState.IDLE, collection = CollectionState.OK, lastOk = 1_790_000_000)
        val base = state().let { it.copy(upload = it.upload.copy(status = sent)) }
        assertEquals("https://osu-air.s3.eu-central-1.amazonaws.com/dev/thing=$THING/collection.json", base.registryAddress)
        for ((name, other) in mapOf(
            "nothing uploaded" to base.copy(upload = base.upload.copy(status = sent.copy(lastOk = null))),
            "no Collection" to base.copy(upload = base.upload.copy(status = sent.copy(collection = CollectionState.NO_PROVIDER))),
            "no status" to base.copy(upload = base.upload.copy(status = null)),
            "an old read" to base.copy(upload = base.upload.copy(stale = true)),
            "no target" to base.copy(upload = base.upload.copy(stored = null)),
            // A place of Walkthru.Earth has its own way to the list.
            "a hosted place" to base.copy(
                upload = base.upload.copy(
                    stored = TARGET.copy(kind = UploadKind.SOURCE_COOP, kindText = "sourcecoop", s3 = null, sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "opensensor-space")),
                ),
            ),
            // The app does not propose to lead everybody to the trips of a person.
            "moving" to base.copy(location = base.location.copy(mobility = ThingMobility.MOVING)),
            "mobility not known" to base.copy(location = base.location.copy(mobility = null)),
            "no Thing" to base.copy(snapshot = base.snapshot.copy(info = null)),
        )) {
            assertNull(other.registryAddress, name)
        }
    }

    @Test
    fun noStoredTargetShowsNoPreview() {
        assertNull(state(target = null).publishPreview)
        assertNull(state(target = UploadTarget(on = false, complete = false, gen = 0)).publishPreview)
        assertNull(state(target = TARGET.copy(complete = false)).publishPreview)
    }

    @Test
    fun aStaleTargetShowsNoPreview() {
        val base = state()
        assertIs<CollectionPreview.Ready>(base.publishPreview)
        assertNull(base.copy(upload = base.upload.copy(stale = true)).publishPreview)
    }

    @Test
    fun anUnreadSiteShowsNoPreview() {
        assertNull(state(site = null).publishPreview)
    }

    @Test
    fun aBoardWithoutSiteKeysShowsNoPreview() {
        val base = state()
        assertNull(base.copy(site = DeviceSiteState(supported = false)).publishPreview)
    }

    @Test
    fun aMissingOrganisationShowsTheNoProviderReason() {
        val preview = assertIs<CollectionPreview.Refused>(state(site = SITE.copy(provider = "")).publishPreview)
        assertEquals(CollectionState.NO_PROVIDER, preview.reason)
        assertEquals(Res.string.publish_no_provider, preview.words())
    }

    @Test
    fun eachRefusalHasItsOwnWords() {
        val noHost = assertIs<CollectionPreview.Refused>(state(site = SITE.copy(url = "")).publishPreview)
        assertEquals(Res.string.publish_no_host_url, noHost.words())
        val noSource = assertIs<CollectionPreview.Refused>(state(target = TARGET.copy(hostName = "Walkthru.Earth", hostUrl = "https://walkthru.earth")).publishPreview)
        assertEquals(Res.string.publish_no_source_url, noSource.words())
    }

    @Test
    fun aCompleteOwnerShowsTheCollection() {
        val ready = assertIs<CollectionPreview.Ready>(state().publishPreview)
        assertEquals("Osu roof air", ready.title)
        assertEquals("Osu school", ready.host.name)
        assertEquals("s3://osu-air/dev/", ready.location)
        assertTrue("\"id\": \"$THING\"" in ready.text, ready.text)
        assertTrue("\"opensensor:mobility\": \"fixed\"" in ready.text, ready.text)
        assertTrue("s3://osu-air/dev/thing=$THING/" in ready.text, ready.text)
    }

    @Test
    fun theSavedValuesDecideNotTheDrafts() {
        val base = state()
        val drafted = base.copy(
            site = base.site.copy(draft = SITE.copy(title = "Draft title")),
            upload = base.upload.copy(form = UploadForm(UploadPreset.AWS, null)),
        )
        assertEquals(base.publishPreview, drafted.publishPreview)
    }

    @Test
    fun aSavedSiteEditUpdatesThePreview() = runTest {
        val source = PreviewSource()
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()))
        assertEquals("Osu roof air", assertIs<CollectionPreview.Ready>(c.state.value.publishPreview).title)

        c.editSite(SiteField.TITLE, "Osu yard air")
        assertEquals("Osu roof air", assertIs<CollectionPreview.Ready>(c.state.value.publishPreview).title, "a draft is not what the board publishes")

        c.saveSite()
        val after = assertIs<CollectionPreview.Ready>(c.state.value.publishPreview)
        assertEquals("Osu yard air", after.title)
        assertTrue("\"title\": \"Osu yard air\"" in after.text, after.text)

        c.editSite(SiteField.PROVIDER, "")
        c.saveSite()
        assertEquals(CollectionPreview.Refused(CollectionState.NO_PROVIDER), c.state.value.publishPreview)
    }

    @Test
    fun anUnreadOrFailedSiteSaveHidesThePreviewUntilASaveIsConfirmed() = runTest {
        val source = PreviewSource()
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()))
        c.editSite(SiteField.TITLE, "Osu yard air")

        source.write = PreviewSource.Write.NO_READBACK
        c.saveSite()
        assertEquals(DeviceSiteResult.NOT_CONFIRMED, c.state.value.site.result)
        assertNull(c.state.value.publishPreview, "no readback says what the board holds")

        source.write = PreviewSource.Write.THROW
        c.saveSite()
        assertEquals(DeviceSiteResult.FAILED, c.state.value.site.result)
        assertNull(c.state.value.publishPreview, "the board may hold the new title")

        source.write = PreviewSource.Write.KEEP
        c.saveSite()
        assertEquals("Osu yard air", assertIs<CollectionPreview.Ready>(c.state.value.publishPreview).title)
    }

    @Test
    fun anUnconfirmedSaveWithAReadbackShowsTheBoardSite() = runTest {
        val source = PreviewSource()
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        val c = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()))
        c.editSite(SiteField.TITLE, "Osu yard air")
        source.write = PreviewSource.Write.THROW
        c.saveSite()
        assertNull(c.state.value.publishPreview)
        source.write = PreviewSource.Write.IGNORE
        c.saveSite()
        assertEquals(DeviceSiteResult.NOT_CONFIRMED, c.state.value.site.result)
        assertEquals("Osu roof air", assertIs<CollectionPreview.Ready>(c.state.value.publishPreview).title, "the readback is the board's site")
    }

    @Test
    fun theFileNeverHoldsAKey() {
        val ready = assertIs<CollectionPreview.Ready>(state().publishPreview)
        val typed = UploadSecrets(keyId = "EXAMPLEKEYID", secret = "example-secret-placeholder")
        val withForm = state().let { it.copy(upload = it.upload.copy(form = UploadForm(UploadPreset.AWS, typed.applyTo(UploadDraft(UploadKind.S3, S3Flavor.AWS))))) }
        val again = assertIs<CollectionPreview.Ready>(withForm.publishPreview)
        for (text in listOf(ready.text, again.text)) {
            assertFalse("EXAMPLEKEYID" in text, text)
            assertFalse("example-secret" in text, text)
            assertFalse("key_id" in text || "secret" in text, text)
        }
        assertFalse(UploadField.KEY_ID.name in ready.text)
    }
}

/** A board that reports [SITE] and [TARGET] and keeps each site save. */
private class PreviewSource : DeviceConfigSource {
    override val snapshot = MutableStateFlow(
        DeviceConfigSnapshot(
            address = "AA",
            connection = ConnectionState.Ready(247),
            transport = TransportKind.BLE,
            info = INFO,
            config = ConfigSnapshot(
                config = DeviceConfig(ble = BleConfig(pair = "random", pinSet = 1, pinDefault = 0, bonds = 1, display = 1)),
                rebootRequired = false,
                rawJson = "{}",
                atEpochMs = 1L,
            ),
        ),
    )
    override val notices = MutableSharedFlow<DeviceConfigNotice>()
    private var site = SITE

    /** How the next site writes end, kept by the board and read back unless said otherwise. */
    enum class Write { KEEP, THROW, NO_READBACK, IGNORE }

    var write = Write.KEEP

    override suspend fun readSite(): ThingSite = site

    override suspend fun writeSite(patch: ConfigPatch): ThingSite? {
        when (write) {
            Write.THROW -> error("the link dropped")
            Write.IGNORE -> return site
            Write.KEEP, Write.NO_READBACK -> Unit
        }
        patch.encode().lines().filter { it.isNotEmpty() }.forEach { line ->
            val value = line.substringAfter('=')
            site = when (line.substringBefore('=')) {
                "owner.title" -> site.copy(title = value)
                "owner.provider" -> site.copy(provider = value)
                "owner.url" -> site.copy(url = value)
                "owner.description" -> site.copy(description = value)
                else -> site
            }
        }
        return if (write == Write.NO_READBACK) null else site
    }

    override suspend fun readUploadTarget(): UploadTarget = TARGET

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
