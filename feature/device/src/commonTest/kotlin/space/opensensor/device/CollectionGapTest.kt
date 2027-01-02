package space.opensensor.device

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.UnconfinedTestDispatcher
import kotlinx.coroutines.test.advanceTimeBy
import kotlinx.coroutines.test.runTest
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.CollectionState
import space.opensensor.data.protocol.ConfigFields
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.data.sync.SetupPlan
import space.opensensor.model.BoardTemplate
import space.opensensor.model.SetupManifest
import space.opensensor.model.SiteField
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertIs
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

private val STORED = UploadTarget(
    on = false,
    kind = UploadKind.S3,
    complete = true,
    gen = 1,
    s3 = S3Target(flavor = S3Flavor.AWS, region = "eu-central-1", bucket = "things", keyIdSet = true, secretSet = true),
    endpoint = "",
    prefix = "dev",
)

/** The question before upload turns on with no Collection, and the hint while it is on. */
@OptIn(ExperimentalCoroutinesApi::class)
class CollectionGapTest {
    init {
        Metrics.install(emptyList())
    }

    private fun TestScope.controller(source: UploadSource, manifestOf: (DeviceInfo?, List<BoardTemplate>) -> SetupManifest = SetupPlan::manifestOf): DeviceConfigController {
        val scope = CoroutineScope(backgroundScope.coroutineContext + UnconfinedTestDispatcher(testScheduler))
        return DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()), manifestOf = manifestOf)
    }

    /** A board with a stored target whose page 11 says [collection], a wire word or nothing. */
    private fun board(collection: String?, on: Boolean = false) = UploadSource().apply {
        target = STORED.copy(on = on)
        status = UploadStatus.parse(if (collection == null) """{"up":{"state":"off"}}""" else """{"up":{"state":"off","collection":"$collection"}}""")
        site = ThingSite(title = "Osu roof air")
    }

    private fun consent(source: UploadSource) = DeviceConfigDialog.UploadConsent(UploadStart.ON, checkNotNull(source.target))

    /** Each word of the contract but `ok`, a word of a later firmware, and none at all. */
    private val words = mapOf(
        "no_target" to CollectionGap.NO_TARGET,
        "no_provider" to CollectionGap.NO_PROVIDER,
        "no_host_url" to CollectionGap.NO_HOST_URL,
        "no_source_url" to CollectionGap.NO_SOURCE_URL,
        "no_such_word" to CollectionGap.UNKNOWN,
        null to CollectionGap.UNKNOWN,
    )

    @Test
    fun everyContractWordHasACase() {
        assertEquals(CollectionState.entries.map { it.wire }.toSet() - "ok", words.keys.filterNotNull().toSet() - "no_such_word")
        assertEquals(CollectionGap.entries.toSet(), words.values.toSet())
        assertEquals(CollectionGap.entries.size, CollectionGap.entries.map { it.words }.toSet().size, "two reasons share their words")
    }

    @Test
    fun okGoesStraightToTheConsent() = runTest {
        val source = board("ok")
        val c = controller(source)
        c.setUploadOn(true)
        assertEquals(consent(source), c.dialog.value)
        assertTrue(source.sent.isEmpty())
    }

    @Test
    fun eachReasonAsksBeforeUploadTurnsOn() = runTest {
        for ((word, gap) in words) {
            val source = board(word)
            val c = controller(source)
            c.setUploadOn(true)
            assertEquals(DeviceConfigDialog.UploadGap(gap, checkNotNull(source.target)), c.dialog.value, "$word")
            assertTrue(source.sent.isEmpty(), "$word sent before the owner chose")
        }
    }

    @Test
    fun uploadAnywayGoesOnToTheConsentForEachReason() = runTest {
        for (word in words.keys) {
            val source = board(word)
            val c = controller(source)
            c.setUploadOn(true)
            c.uploadAnyway()
            assertEquals(consent(source), c.dialog.value, "$word")
            assertTrue(source.sent.isEmpty(), "$word sent before the consent")
            c.confirm()
            assertEquals(listOf(mapOf(ConfigFields.UP_ON to "1")), source.sent, "$word")
            assertEquals(true, c.state.value.upload.stored?.on, "$word")
        }
    }

    @Test
    fun theMainChoiceLeadsToTheMissingDetailAndSendsNothing() = runTest {
        for ((word, gap) in words) {
            val source = board(word)
            val c = controller(source)
            c.setUploadOn(true)
            c.confirm()
            assertNull(c.dialog.value, "$word")
            assertTrue(source.sent.isEmpty(), "$word")
            val state = c.state.value
            val field = gap.siteField
            if (field != null) {
                assertEquals(DeviceConfigPointer.Site(field), state.pointer, "$word")
                assertNull(state.upload.form, "$word")
            } else {
                assertNotNull(state.upload.form, "$word")
                assertEquals(if (gap == CollectionGap.NO_SOURCE_URL) DeviceConfigPointer.Upload(UploadField.SOURCE_URL) else null, state.pointer, "$word")
            }
        }
        assertEquals(SiteField.PROVIDER, CollectionGap.NO_PROVIDER.siteField)
        assertEquals(SiteField.URL, CollectionGap.NO_HOST_URL.siteField)
    }

    @Test
    fun cancelSendsNothingAndLeadsNowhere() = runTest {
        val source = board("no_provider")
        val c = controller(source)
        c.setUploadOn(true)
        c.dismiss()
        c.uploadAnyway()
        assertNull(c.dialog.value)
        assertNull(c.state.value.pointer)
        assertTrue(source.sent.isEmpty())
    }

    @Test
    fun theSwitchReadsPage11AgainAndNeverTrustsTheOldAnswer() = runTest {
        val source = board("ok")
        val c = controller(source)
        source.status = source.status.copy(collection = CollectionState.NO_PROVIDER)
        c.setUploadOn(true)
        assertEquals(DeviceConfigDialog.UploadGap(CollectionGap.NO_PROVIDER, checkNotNull(source.target)), c.dialog.value)
        c.dismiss()
        source.status = source.status.copy(collection = CollectionState.OK)
        c.setUploadOn(true)
        assertEquals(consent(source), c.dialog.value)
        c.dismiss()
        source.statusFails = true
        c.setUploadOn(true)
        advanceTimeBy(600_000)
        assertEquals(DeviceConfigDialog.UploadGap(CollectionGap.UNKNOWN, checkNotNull(source.target)), c.dialog.value)
        assertEquals(false, c.state.value.upload.working)
    }

    @Test
    fun turningOffNeverAsks() = runTest {
        val source = board("no_provider", on = true)
        val c = controller(source)
        c.setUploadOn(false)
        assertNull(c.dialog.value)
        assertEquals(listOf(mapOf(ConfigFields.UP_ON to "0")), source.sent)
    }

    @Test
    fun uploadAlreadyOnStaysOnAndShowsEachReason() = runTest {
        for ((word, gap) in words) {
            val source = board(word, on = true)
            val c = controller(source)
            assertEquals(gap, c.state.value.upload.gapWhileOn, "$word")
            assertTrue(source.sent.isEmpty(), "$word changed the board")
            assertEquals(true, c.state.value.upload.stored?.on, "$word")
            assertNull(c.dialog.value, "$word")
        }
        assertNull(controller(board("ok", on = true)).state.value.upload.gapWhileOn)
        assertNull(controller(board("no_provider")).state.value.upload.gapWhileOn, "the hint is for upload that is on")
    }

    @Test
    fun theHintRestsWhileTheCardIsStaleOrAlreadyNamesTheDroppedKeys() {
        val on = DeviceUploadState(supported = true, stored = STORED.copy(on = true), status = UploadStatus(state = UploadState.IDLE, collection = CollectionState.NO_PROVIDER))
        assertEquals(CollectionGap.NO_PROVIDER, on.gapWhileOn)
        assertNull(on.copy(stale = true).gapWhileOn)
        val dropped = STORED.copy(on = true, complete = false, s3 = STORED.s3?.copy(keyIdSet = false, secretSet = false))
        val noTarget = on.copy(stored = dropped, status = UploadStatus(collection = CollectionState.NO_TARGET))
        assertTrue(noTarget.keysDropped)
        assertNull(noTarget.gapWhileOn)
    }

    @Test
    fun aSavedOrganisationClearsTheHint() = runTest {
        val source = board("no_provider", on = true)
        val c = controller(source)
        c.fixCollection(CollectionGap.NO_PROVIDER)
        c.editSite(SiteField.PROVIDER, "Osu school")
        c.saveSite()
        assertEquals(DeviceSiteResult.SAVED, c.state.value.site.result)
        assertNull(c.state.value.upload.gapWhileOn)
    }

    @Test
    fun aFailedReadAfterTheSiteSaveNeverKeepsTheOldReason() = runTest {
        val source = board("no_provider", on = true)
        val c = controller(source)
        c.editSite(SiteField.PROVIDER, "Osu school")
        source.statusFails = true
        c.saveSite()
        advanceTimeBy(600_000)
        assertEquals(CollectionGap.UNKNOWN, c.state.value.upload.gapWhileOn)
    }

    @Test
    fun thePointerWaitsForTheListThenEndsWithTheFocus() = runTest {
        val c = controller(board("no_host_url", on = true))
        c.fixCollection(CollectionGap.NO_HOST_URL)
        assertEquals(DeviceConfigPointer.Site(SiteField.URL), c.state.value.pointer)
        c.pointerReached()
        assertEquals(DeviceConfigPointer.Site(SiteField.URL, reached = true), c.state.value.pointer)
        c.pointerDone()
        assertNull(c.state.value.pointer)
    }

    @Test
    fun closingTheStorageFormDropsItsPointer() = runTest {
        val c = controller(board("no_source_url", on = true))
        c.fixCollection(CollectionGap.NO_SOURCE_URL)
        assertIs<DeviceConfigPointer.Upload>(c.state.value.pointer)
        c.closeUploadForm()
        assertNull(c.state.value.pointer)
    }

    @Test
    fun theSiteCardShowsWithoutATemplateOnceStorageIsSetUp() = runTest {
        // Without a template nothing declares the card the main choice leads to.
        val state = controller(board("no_provider")) { _, _ -> SetupManifest.NONE }.state.value
        assertEquals(listOf(DeviceSection.Location, DeviceSection.Upload), state.sections)
        val keys = deviceSettingsKeys(state)
        assertEquals(listOf(LOCATION_CARD_KEY, UPLOAD_CARD_KEY), keys.take(2))
        assertEquals(3, cardIndex(totalItems = 3 + keys.size, keys = keys))
        assertNull(cardIndex(totalItems = 5, keys = listOf(UPLOAD_CARD_KEY)))
        val none = UploadSource().apply { site = ThingSite() }
        assertEquals(listOf<DeviceSection>(DeviceSection.Upload), controller(none) { _, _ -> SetupManifest.NONE }.state.value.sections)
    }

    /** The link of [source] drops and comes back, as after a reboot or out of range. */
    private fun reconnect(source: UploadSource) {
        val open = source.snapshot.value
        source.snapshot.value = open.copy(connection = ConnectionState.Disconnected)
        source.snapshot.value = open
    }

    @Test
    fun aNewLinkClosesTheQuestion() = runTest {
        val source = board("no_provider")
        val c = controller(source)
        c.setUploadOn(true)
        assertIs<DeviceConfigDialog.UploadGap>(c.dialog.value)
        reconnect(source)
        assertNull(c.dialog.value)
        c.uploadAnyway()
        c.confirm()
        assertTrue(source.sent.isEmpty())
    }

    @Test
    fun aNewLinkClosesTheConsentSoUploadAsksAgain() = runTest {
        val source = board("ok")
        val c = controller(source)
        c.setUploadOn(true)
        assertEquals(consent(source), c.dialog.value)
        source.status = source.status.copy(collection = CollectionState.NO_PROVIDER)
        reconnect(source)
        assertNull(c.dialog.value, "the consent stands for the answer of the old link")
        c.confirm()
        assertTrue(source.sent.isEmpty())
        c.setUploadOn(true)
        assertEquals(DeviceConfigDialog.UploadGap(CollectionGap.NO_PROVIDER, checkNotNull(source.target)), c.dialog.value)
    }

    @Test
    fun aLateAnswerNeverReplacesAnOpenDialog() = runTest {
        for (word in listOf("ok", "no_provider")) {
            val source = board(word)
            val c = controller(source)
            val gate = CompletableDeferred<Unit>()
            source.statusGate = gate
            c.setUploadOn(true)
            c.requestReboot()
            assertEquals(DeviceConfigDialog.Reboot, c.dialog.value)
            gate.complete(Unit)
            assertEquals(DeviceConfigDialog.Reboot, c.dialog.value, word)
            assertEquals(false, c.state.value.upload.working, word)
            c.confirm()
            assertTrue(source.sent.isEmpty(), "$word turned upload on from the restart dialog")
        }
    }

    @Test
    fun aSecondTapWhileTheAnswerIsAwaitedReadsNothing() = runTest {
        val source = board("ok")
        val c = controller(source)
        val gate = CompletableDeferred<Unit>()
        source.statusGate = gate
        val before = source.statusCalls
        c.setUploadOn(true)
        c.setUploadOn(true)
        assertEquals(1, source.statusCalls - before)
        gate.complete(Unit)
        assertEquals(consent(source), c.dialog.value)
        assertEquals(1, source.statusCalls - before)
    }

    @Test
    fun aFailedCheckNeverKeepsTheOldOkOnceUploadIsOn() = runTest {
        val source = board("ok")
        val c = controller(source)
        source.statusFails = true
        c.setUploadOn(true)
        advanceTimeBy(600_000)
        assertEquals(DeviceConfigDialog.UploadGap(CollectionGap.UNKNOWN, checkNotNull(source.target)), c.dialog.value)
        assertNull(c.state.value.upload.status?.collection)
        c.uploadAnyway()
        c.confirm()
        advanceTimeBy(600_000)
        assertEquals(true, c.state.value.upload.stored?.on)
        assertEquals(CollectionGap.UNKNOWN, c.state.value.upload.gapWhileOn)
    }

    @Test
    fun aFailedReadAfterAnUploadActionNeverKeepsTheOldReason() = runTest {
        val source = board("ok")
        val c = controller(source)
        c.setUploadOn(true)
        source.statusFails = true
        c.confirm()
        advanceTimeBy(600_000)
        assertEquals(true, c.state.value.upload.stored?.on)
        assertEquals(CollectionGap.UNKNOWN, c.state.value.upload.gapWhileOn)
    }
}
