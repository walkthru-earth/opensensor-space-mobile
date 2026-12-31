package space.opensensor.device

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performScrollTo
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.BleConfig
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.SourceCoopTarget
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadState
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.settings.DetailLevel
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotNull

/** The form of [UploadPreset.HOSTED] shows the values it fills in and takes typing for the secret only. */
@OptIn(ExperimentalTestApi::class)
class HostedUploadCardTest {
    /** A sensor on paired Bluetooth, where the key field takes typing. */
    private val snapshot = DeviceConfigSnapshot(
        connection = ConnectionState.Ready(247),
        transport = TransportKind.BLE,
        info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v4"),
        config = ConfigSnapshot(DeviceConfig(ble = BleConfig(pair = "random", pinSet = 1, pinDefault = 0, bonds = 1, display = 1)), rebootRequired = false, rawJson = "", atEpochMs = 1),
    )
    private val thing = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"

    @BeforeTest
    fun installNoFamilies() = Metrics.install(emptyList())

    @Test
    fun theOwnerTypesTheSecretOnly() = runComposeUiTest {
        setContent { MaterialTheme { CloudUploadCard(state(ThingMobility.FIXED, UploadForm(UploadPreset.HOSTED, UploadPreset.hostedDraft(thing))), onAction = {}) } }
        onNode(hasSetTextAction()).assert(hasTestTag("upload-${UploadField.SECRET.wire}"))
        val values = listOf(
            UploadPreset.HOST_ENDPOINT, "https://data.source.coop", "us-west-2", "walkthru-earth", UploadPreset.HOST_PREFIX, thing,
            "Source Cooperative", "https://source.coop/walkthru-earth/opensensor-space", "https://registry.opensensor.space/#$thing",
        )
        for (value in values) onNodeWithText(value, useUnmergedTree = true).assertExists(value)
        onNodeWithText("Save").assertIsEnabled()
    }

    private fun state(mobility: ThingMobility, form: UploadForm, publicEndpoint: String? = "") = DeviceConfigUiState(
        snapshot,
        level = DetailLevel.DEVELOPER,
        location = DeviceLocationState(supported = true, mobility = mobility),
        upload = DeviceUploadState(supported = true, thing = thing, stored = UploadTarget(publicEndpoint = publicEndpoint), form = form),
    )

    /** The list keeps the place, off and with the reason, for old firmware and for a moving sensor with no GPS. */
    @Test
    fun aSensorThatCannotTakeThePlaceIsToldWhy() {
        val old = "This sensor needs a software update first"
        val moving = "This sensor is set to Moving and has no GPS"
        for ((mobility, known, reason) in listOf(Triple(ThingMobility.FIXED, null, old), Triple(ThingMobility.MOVING, "", moving), Triple(ThingMobility.FIXED, "", null))) {
            runComposeUiTest {
                setContent { MaterialTheme { CloudUploadCard(state(mobility, UploadForm(null, null), known), onAction = {}) } }
                onNodeWithText("Choose a provider").performClick()
                val item = onNodeWithText("Hosted by source.coop via Walkthru.Earth", substring = true)
                if (reason == null) item.assertIsEnabled() else item.assertIsNotEnabled()
                for (each in listOf(old, moving)) assertEquals(if (each == reason) 1 else 0, onAllNodesWithText(each, substring = true).fetchSemanticsNodes().size, "$mobility $known $each")
            }
        }
    }

    /** The logo of source.coop stands at the place it hosts, in the form and once it is stored, and at no other store. */
    @Test
    fun theLogoOfTheHostStandsAtItsPlaceOnly() {
        val draft = assertNotNull(UploadPreset.hostedDraft(thing))
        val stored = UploadTarget(
            on = false,
            complete = true,
            kind = UploadKind.S3,
            s3 = S3Target(S3Flavor.GENERIC, region = draft.region, bucket = draft.bucket, style = draft.style),
            endpoint = draft.endpoint,
            publicEndpoint = draft.publicEndpoint,
            prefix = draft.prefix,
            hostName = draft.hostName,
            hostUrl = draft.hostUrl,
            sourceUrl = draft.sourceUrl,
        )
        val form = state(ThingMobility.FIXED, UploadForm(UploadPreset.HOSTED, draft))
        val custom = state(ThingMobility.FIXED, UploadForm(UploadPreset.CUSTOM, UploadDraft(UploadKind.S3)))
        val card = form.copy(upload = form.upload.copy(stored = stored, form = null))
        val other = card.copy(upload = card.upload.copy(stored = stored.copy(endpoint = "https://s3.example.org", hostName = "", hostUrl = "")))
        for ((state, shown) in listOf(form to 1, card to 1, card.copy(upload = card.upload.copy(form = form.upload.form)) to 1, custom to 0, other to 0)) {
            runComposeUiTest {
                setContent { MaterialTheme { CloudUploadCard(state, onAction = {}) } }
                assertEquals(shown, onAllNodesWithContentDescription("source.coop").fetchSemanticsNodes().size, "${state.upload.form?.preset} ${state.upload.stored}")
            }
        }
    }

    @Test
    fun aHostedFormOfAMovingSensorWithoutAReceiverHasNoSave() = runComposeUiTest {
        setContent { MaterialTheme { CloudUploadCard(state(ThingMobility.MOVING, UploadForm(UploadPreset.HOSTED, UploadPreset.hostedDraft(thing))), onAction = {}) } }
        onNodeWithText("This sensor is set to Moving and has no GPS", substring = true).assertExists()
        onNodeWithText("Save").assertIsNotEnabled()
    }

    /** The custom form offers the public address only to firmware that knows it. */
    @Test
    fun theCustomFormTakesAPublicAddress() {
        for (known in listOf("", null)) {
            runComposeUiTest {
                val form = UploadForm(UploadPreset.CUSTOM, UploadDraft(UploadKind.S3))
                setContent { MaterialTheme { CloudUploadCard(state(ThingMobility.FIXED, form, known).copy(level = DetailLevel.SIMPLE), onAction = {}) } }
                val field = onAllNodes(hasTestTag("upload-${UploadField.PUBLIC_ENDPOINT.wire}")).fetchSemanticsNodes()
                assertEquals(if (known == null) 0 else 1, field.size)
            }
        }
    }

    /** After a failed read the card may show an old target, so nothing starts from it. */
    @Test
    fun nothingStartsWhileTheCardMayBeOld() {
        val stored = UploadTarget(kind = UploadKind.S3, complete = true, s3 = S3Target(S3Flavor.GENERIC, bucket = "things"), endpoint = "https://s3.example.org", publicEndpoint = "")
        for (stale in listOf(false, true)) {
            runComposeUiTest {
                val upload = DeviceUploadState(supported = true, thing = thing, stored = stored, status = UploadStatus(state = UploadState.STOPPED), stale = stale)
                setContent { MaterialTheme { CloudUploadCard(DeviceConfigUiState(snapshot, upload = upload), onAction = {}) } }
                for (label in listOf("Test upload", "Try again now")) onNodeWithText(label).run { if (stale) assertIsNotEnabled() else assertIsEnabled() }
            }
        }
    }

    /** Off needs no read, so the card offers it on an old read, during a test and before the first good read. */
    @Test
    fun uploadCanAlwaysBeTurnedOff() {
        val on = UploadTarget(on = true, kind = UploadKind.S3, complete = true, s3 = S3Target(S3Flavor.GENERIC, bucket = "things"), endpoint = "https://s3.example.org")
        val read = DeviceUploadState(supported = true, thing = thing, stored = on)
        val cases = listOf(
            read to "Upload files",
            read.copy(stale = true) to "Upload files",
            read.copy(testing = true) to "Upload files",
            // The sensor did not say, so the switch shows on and a tap turns upload off.
            read.copy(stored = on.copy(on = null)) to "Upload files",
            DeviceUploadState(result = DeviceUploadResult.READ_FAILED) to "Turn upload off",
        )
        for ((upload, label) in cases) {
            val taps = mutableListOf<DeviceConfigAction>()
            runComposeUiTest {
                setContent { MaterialTheme { CloudUploadCard(DeviceConfigUiState(snapshot, upload = upload), onAction = { taps += it }) } }
                onNodeWithText(label).assertIsEnabled().performClick()
            }
            assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.UploadOn(false)), taps, "$upload")
        }
    }

    /** The first read failed and so did the turn off. Without its result line the tap looks lost. */
    @Test
    fun aTurnOffBeforeTheFirstReadShowsItsResult() = runComposeUiTest {
        setContent { MaterialTheme { CloudUploadCard(DeviceConfigUiState(snapshot, upload = DeviceUploadState(result = DeviceUploadResult.FAILED)), onAction = {}) } }
        onNodeWithText("Turn upload off").assertExists()
        onNodeWithText("Could not send to the sensor", substring = true).assertExists()
    }

    /** The words of a test at the hosted place, and at one the app cannot recognise. */
    @Test
    fun theQuestionOfATestNamesThePlace() {
        val hosted = UploadTarget(kind = UploadKind.S3, s3 = S3Target(S3Flavor.GENERIC, bucket = "walkthru-earth"), endpoint = UploadPreset.HOST_ENDPOINT, hostName = "Walkthru.Earth", hostUrl = "")
        val unknown = hosted.copy(endpoint = "https://s3.example.org", hostName = null)
        for ((target, words) in listOf(hosted to "two small files to the place of Walkthru.Earth at source.coop", unknown to "cannot tell where this sensor sends its files")) {
            runComposeUiTest {
                setContent { MaterialTheme { DeviceConfigDialogs(DeviceConfigDialog.UploadConsent(UploadStart.TEST, target), stored = null, onConfirm = {}, onUploadAnyway = {}, onDismiss = {}) } }
                waitUntil("the text loads", 30_000) { onAllNodesWithText(words, substring = true).fetchSemanticsNodes().isNotEmpty() }
                onNodeWithText("two small files", substring = true).assertExists()
                onNodeWithText("CC BY 4.0", substring = true).assertExists()
            }
        }
    }

    /** The confirmation says who hosts, who runs the place and that the files are public only for a place of Walkthru.Earth, and which of them takes a moving sensor only after a yes. */
    @Test
    fun theConfirmationNamesTheHostAndSaysPublic() {
        val words = listOf("hosted by source.coop, in a place that Walkthru.Earth runs there", "will be public under the license CC BY 4.0", "cannot be called back", "can show when people are home")
        val own = UploadTarget(kind = UploadKind.S3, s3 = S3Target(S3Flavor.GENERIC), endpoint = "https://s3.example.org")
        val product = UploadTarget(kind = UploadKind.SOURCE_COOP, sourceCoop = SourceCoopTarget(account = "walkthru-earth", product = "example"))
        for ((target, hosted, gateway) in listOf(Triple(own.copy(endpoint = UploadPreset.HOST_ENDPOINT), true, true), Triple(product, true, false), Triple(own, false, false))) {
            runComposeUiTest {
                setContent { MaterialTheme { DeviceConfigDialogs(DeviceConfigDialog.UploadConsent(UploadStart.ON, target), stored = null, onConfirm = {}, onUploadAnyway = {}, onDismiss = {}) } }
                waitUntil("the text loads", 30_000) { onAllNodesWithText("CC BY 4.0", substring = true).fetchSemanticsNodes().isNotEmpty() }
                val count = { text: String -> onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size }
                for (each in words) assertEquals(if (hosted) 1 else 0, count(each), "$target $each")
                assertEquals(if (gateway) 1 else 0, count("takes them only after you asked for that and it said yes"), "$target")
                assertEquals(if (gateway) 0 else 1, count("They can show where a person was and when"), "$target")
            }
        }
    }

    /** *Keep private* works at once, publishing only after the tick, and a new question starts without it. */
    @Test
    fun theTripNoticePublishesOnlyAfterTheTick() = runComposeUiTest {
        val calls = mutableListOf<String>()
        var question by mutableStateOf(DeviceConfigDialog.PublishTrips())
        setContent { MaterialTheme { DeviceConfigDialogs(question, stored = null, onConfirm = { calls += "publish" }, onUploadAnyway = {}, onDismiss = { calls += "private" }) } }
        waitUntil("the text loads", 30_000) { onAllNodesWithText("Publish its trips").fetchSemanticsNodes().isNotEmpty() }
        onNodeWithText("Publish its trips").assertIsNotEnabled()
        onNodeWithText("Keep private").performClick()
        onNodeWithText("I understand that this can show where I live", substring = true).performScrollTo().performClick()
        onNodeWithText("Publish its trips").assertIsEnabled().performClick()
        assertEquals(listOf("private", "publish"), calls)
        question = DeviceConfigDialog.PublishTrips(DeviceConfigDialog.UploadConsent(UploadStart.ON, UploadTarget(), trips = true))
        waitForIdle()
        onNodeWithText("Publish its trips").assertIsNotEnabled()
    }
}
