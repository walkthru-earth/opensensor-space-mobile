package space.opensensor.device

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadError
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.upload_err_dns
import space.opensensor.device.resources.upload_err_dns_tests
import space.opensensor.device.resources.upload_store_tests_note
import space.opensensor.settings.DetailLevel
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val THING = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
private const val NOTE = "This is the store for tests."

/** Who sees the choice between the two stores, and the words about it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class StorePickerTest {
    init {
        Metrics.install(emptyList())
    }

    private val actions = mutableListOf<DeviceConfigAction>()

    private fun stored(draft: UploadDraft) = UploadTarget(
        on = false, complete = true, gen = 3, kind = draft.kind, endpoint = draft.endpoint, publicEndpoint = draft.publicEndpoint, prefix = draft.prefix,
        s3 = S3Target(draft.flavor, region = draft.region, bucket = draft.bucket, style = draft.style, keyIdSet = true, secretSet = true),
        hostName = draft.hostName, hostUrl = draft.hostUrl, sourceUrl = draft.sourceUrl,
    )

    private val free = UploadTarget(on = false, complete = false, gen = 0, publicEndpoint = "")

    private fun state(level: DetailLevel, target: UploadTarget = free, form: UploadForm? = null, stores: StoreChoice = StoreChoice(THING, loaded = true), status: UploadStatus = UploadStatus()) = DeviceConfigUiState(
        DeviceConfigSnapshot(connection = ConnectionState.Ready(247), transport = TransportKind.BLE, info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", thing = THING)),
        level = level,
        location = DeviceLocationState(supported = true, mobility = ThingMobility.FIXED),
        upload = DeviceUploadState(supported = true, thing = THING, stored = target, form = form, status = status),
        stores = stores,
    )

    private fun hosted(place: HostedPlace) = UploadForm(UploadPreset.HOSTED, place.draft(THING))

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun List<SemanticsNode>.words() = flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun <T> drawn(content: @Composable () -> Unit, use: (List<SemanticsNode>) -> T): T {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent { OpenSensorTheme { Column { content() } } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val answer = use(checkNotNull(root(controller.get().window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true))
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        return answer
    }

    private fun card(state: DeviceConfigUiState) = drawn({ CloudUploadCard(state, onAction = { actions += it }) }) { it.words() }

    private fun picker(nodes: List<SemanticsNode>) = nodes.singleOrNull { it.config.getOrNull(SemanticsProperties.TestTag) == "upload-store" }

    private fun enabled(state: DeviceConfigUiState): Boolean? = drawn({ StorePicker(state, onAction = { actions += it }) }) { nodes -> picker(nodes)?.let { SemanticsProperties.Disabled !in it.config } }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
    fun onlyDeveloperChoosesAndEachLevelSeesTheStoreForTests() {
        for (level in DetailLevel.entries) {
            val developer = level == DetailLevel.DEVELOPER
            val public = card(state(level, form = hosted(HostedPlace.PRODUCTION)))
            assertEquals(developer, "Public network" in public, "$level")
            assertFalse(public.any { it.startsWith(NOTE) }, "$level")
            val tests = StoreChoice(THING, loaded = true, picked = HostedPlace.DEVELOPMENT)
            assertTrue(card(state(level, form = hosted(HostedPlace.DEVELOPMENT), stores = tests)).any { it.startsWith(NOTE) }, "$level")
            assertEquals(1, card(state(level, stored(HostedPlace.DEVELOPMENT.draft(THING)))).count { it.startsWith(NOTE) }, "$level")
            assertFalse(card(state(level, stored(HostedPlace.PRODUCTION.draft(THING)))).any { it.startsWith(NOTE) }, "$level")
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
    fun aSensorThatBelongsToAStoreSaysWhyAndTheWay() {
        assertEquals(true, enabled(state(DetailLevel.DEVELOPER)))
        assertNull(enabled(state(DetailLevel.DETAILED)))
        val leaves = state(DetailLevel.DEVELOPER, stored(HostedPlace.PRODUCTION.draft(THING)), hosted(HostedPlace.DEVELOPMENT), StoreChoice(THING, loaded = true, picked = HostedPlace.DEVELOPMENT))
        assertEquals(true, enabled(leaves))
        assertTrue(card(leaves).any { "set up for the store “Public network”" in it && "Save moves it" in it })
        val used = state(DetailLevel.DEVELOPER, form = hosted(HostedPlace.DEVELOPMENT), stores = StoreChoice(THING, loaded = true, used = HostedPlace.DEVELOPMENT))
        assertEquals(false, enabled(used))
        card(used).let { words -> assertTrue(words.any { "factory reset" in it && "“For tests”" in it } && "How to reset the sensor" in words) }
        // Values typed by hand, which each level can have.
        val typed = state(DetailLevel.SIMPLE, form = UploadForm(UploadPreset.CUSTOM, HostedPlace.PRODUCTION.draft(THING)), stores = used.stores)
        assertTrue(card(typed).any { "cannot be saved on this sensor" in it })
        assertEquals(true, drawn({ CloudUploadCard(typed, onAction = {}) }) { nodes -> nodes.single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Save" } && SemanticsActions.OnClick in node.config }.config.contains(SemanticsProperties.Disabled) })
    }

    private fun off(state: DeviceConfigUiState, label: String): Boolean = drawn({ CloudUploadCard(state, onAction = {}) }) { nodes ->
        nodes.first { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == label } && SemanticsActions.OnClick in node.config }.config.contains(SemanticsProperties.Disabled)
    }

    /** The sensor still sends to the store for tests while the form is for something else. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
    fun theNoteStaysWhileTheFormIsForAnotherProvider() {
        val tests = stored(HostedPlace.DEVELOPMENT.draft(THING))
        for (level in DetailLevel.entries) {
            assertEquals(1, card(state(level, tests, UploadForm(UploadPreset.CUSTOM, UploadDraft(UploadKind.S3)))).count { it.startsWith(NOTE) }, "$level")
            assertEquals(1, card(state(level, tests, hosted(HostedPlace.DEVELOPMENT))).count { it.startsWith(NOTE) }, "$level")
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
    fun belowDeveloperTheCardSaysHowToLeaveTheStoreForTests() {
        val way = "Tap Forget storage, then Set up storage"
        for (level in DetailLevel.entries) {
            assertEquals(level != DetailLevel.DEVELOPER, card(state(level, stored(HostedPlace.DEVELOPMENT.draft(THING)))).any { way in it }, "$level")
            assertFalse(card(state(level, stored(HostedPlace.PRODUCTION.draft(THING)))).any { way in it }, "$level")
            val used = StoreChoice(THING, loaded = true, used = HostedPlace.DEVELOPMENT)
            assertFalse(card(state(level, stored(HostedPlace.DEVELOPMENT.draft(THING)), stores = used)).any { way in it }, "$level")
        }
    }

    /** Another phone set up the store that this sensor does not belong to. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
    fun aTargetAtTheOtherStoreSaysWhyNothingStarts() {
        val used = StoreChoice(THING, loaded = true, used = HostedPlace.PRODUCTION)
        for (level in DetailLevel.entries) {
            val at = state(level, stored(HostedPlace.DEVELOPMENT.draft(THING)), stores = used)
            val words = card(at)
            assertTrue(words.any { "set up for the store “For tests”" in it && "belongs to the other one" in it }, "$level")
            assertEquals(1, words.count { "factory reset" in it && "“Public network”" in it }, "$level")
            assertTrue(off(at, "Test upload"), "$level")
            assertFalse(off(at, "Forget storage"), "$level")
            val home = state(level, stored(HostedPlace.PRODUCTION.draft(THING)), stores = used)
            assertFalse(card(home).any { "belongs to the other one" in it }, "$level")
            assertFalse(off(home, "Test upload"), "$level")
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
    fun aHostThatIsNotFoundHasClearWords() {
        assertEquals(Res.string.upload_err_dns_tests, errorText(UploadError.DNS, null, gateway = true, tests = true))
        assertEquals(Res.string.upload_err_dns, errorText(UploadError.DNS, null, gateway = true))
        assertTrue(card(state(DetailLevel.SIMPLE, stored(HostedPlace.DEVELOPMENT.draft(THING)), status = UploadStatus(err = UploadError.DNS))).any { it.startsWith("Could not find the store for tests") })
    }

    /** The yes to the store for tests knows that its files can go. */
    @Test
    fun theConsentSaysItToo() {
        for (start in UploadStart.entries) {
            for ((place, after) in listOf(HostedPlace.DEVELOPMENT to Res.string.upload_store_tests_note, HostedPlace.PRODUCTION to null)) {
                assertEquals(after, consentWords(DeviceConfigDialog.UploadConsent(start, stored(place.draft(THING)))).after, "$start $place")
            }
        }
    }

    private fun question(start: UploadStart, draft: UploadDraft): String {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        controller.get().setContent { OpenSensorTheme { DeviceConfigDialogs(DeviceConfigDialog.UploadConsent(start, stored(draft)), stored = null, onConfirm = {}, onUploadAnyway = {}, onDismiss = {}) } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val dialog = checkNotNull(org.robolectric.shadows.ShadowDialog.getLatestDialog()?.window?.decorView)
        val words = checkNotNull(root(dialog)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).words().joinToString("\n")
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        return words
    }

    /** A person who wants to try something has to know it before the tap, as only a factory reset leads back. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
    fun theQuestionSaysThatATestOrAFileBindsTheSensor() {
        for ((place, name) in listOf(HostedPlace.PRODUCTION to "Public network", HostedPlace.DEVELOPMENT to "For tests")) {
            val way = "this sensor belongs to the store “$name”. It can then move to the other one only after a factory reset."
            assertTrue("If the test goes well, $way" in question(UploadStart.TEST, place.draft(THING)))
            assertTrue("After its first file, $way" in question(UploadStart.ON, place.draft(THING)))
        }
        assertFalse("factory reset" in question(UploadStart.ON, HostedPlace.PRODUCTION.draft(THING).copy(endpoint = "https://s3.example.org", publicEndpoint = "", bucket = "mine")))
    }

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h2400dp-xhdpi")
    fun theQuestionSaysItInArabicToo() {
        for (start in UploadStart.entries) assertTrue("إعادة ضبط المصنع" in question(start, HostedPlace.DEVELOPMENT.draft(THING)), "$start")
    }

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h2400dp-xhdpi")
    fun theWordsAreThereInArabic() {
        val english = Regex("store|public|tests|reset")
        for (state in listOf(
            state(DetailLevel.DEVELOPER, stored(HostedPlace.DEVELOPMENT.draft(THING))),
            state(DetailLevel.DEVELOPER, stores = StoreChoice(THING, loaded = true, used = HostedPlace.PRODUCTION)),
            state(DetailLevel.DEVELOPER, stored(HostedPlace.DEVELOPMENT.draft(THING)), stores = StoreChoice(THING, loaded = true, used = HostedPlace.PRODUCTION)),
        )) {
            val words = drawn({
                StorePicker(state, onAction = {})
                StoredAtOtherStoreNote(state)
            }) { it.words() }
            assertTrue(words.size >= 3, "$words")
            assertFalse(words.any { '%' in it || english.containsMatchIn(it) }, "$words")
        }
    }
}
