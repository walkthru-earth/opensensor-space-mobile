package space.opensensor.device

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Before
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.protocol.UploadStatus
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import java.io.File
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertIs
import kotlin.test.assertTrue

/** Every step of the way to a hosted place has its own words and a way on, in both languages. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class PlaceBlockTest {
    private val actions = mutableListOf<DeviceConfigAction>()

    private fun state(step: PlaceStep?, upload: DeviceUploadState = DeviceUploadState(supported = true, stored = UploadTarget(on = false, complete = false, gen = 0, publicEndpoint = ""), status = UploadStatus()), transport: TransportKind = TransportKind.BLE) =
        DeviceConfigUiState(DeviceConfigSnapshot(connection = ConnectionState.Ready(247), transport = transport), upload = upload, place = HostedPlaceState(step, "0c13"))

    /** The bar of a running step never ends, so without this each of its frames asks for the next at once. */
    @Before
    fun framesTakeTime() {
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
    }

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun List<SemanticsNode>.words() = flatMap { it.config.getOrNull(SemanticsProperties.Text).orEmpty() }.map { it.text }

    private fun <T> drawn(state: DeviceConfigUiState, picture: String? = null, use: (List<SemanticsNode>) -> T): T {
        val controller = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        val activity = controller.get()
        activity.setContent { OpenSensorTheme { Column { CloudUploadCard(state, onAction = { actions += it }) } } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val view = activity.window.decorView
        System.getenv("PLACE_PICTURES")?.takeIf { picture != null }?.let { folder ->
            val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888).also { view.draw(Canvas(it)) }
            File(folder, "$picture.png").outputStream().use { bitmap.compress(Bitmap.CompressFormat.PNG, 100, it) }
        }
        val answer = use(checkNotNull(root(view)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true))
        // An activity left open can stop the recompositions of the next test in this JVM.
        controller.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        return answer
    }

    private fun everyStepHasWords(language: String) {
        val plain = drawn(state(null)) { it.words() }
        val said = PlaceStep.entries.associateWith { step ->
            drawn(state(step), "$language-$step") { nodes ->
                val words = nodes.words() - plain.toSet()
                assertTrue(words.size >= 2, "$step says $words")
                assertFalse(words.any { '%' in it || "null" in it }, "$step says $words")
                words
            }
        }
        assertEquals(said.size, said.values.toSet().size, "no two steps look the same")
        for (step in listOf(PlaceStep.REFUSED, PlaceStep.FAULT, PlaceStep.ENDED, PlaceStep.NEEDS_NEW_KEY)) assertTrue(said.getValue(step).any { PLACE_EMAIL in it }, "$step")
        for (step in listOf(PlaceStep.OFFER, PlaceStep.PAGE, PlaceStep.REFUSED)) assertTrue(said.getValue(step).any { "0c13" in it }, "$step")
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun everyStepHasWordsInEnglish() = everyStepHasWords("en")

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h1400dp-xhdpi")
    fun everyStepHasWordsInArabic() = everyStepHasWords("ar")

    /** A step with no button ends by itself, or nobody here can change it. */
    @Test
    fun whatAPersonCanChangeHasAButton() {
        val none = PlaceStep.entries.filter { placeWords(it).taps.isEmpty() }.toSet()
        assertEquals(setOf(PlaceStep.FULL, PlaceStep.TESTS_CLOSED, PlaceStep.ASKING, PlaceStep.SLOW, PlaceStep.FAULT, PlaceStep.SENDING, PlaceStep.NOT_FOR_THIS, PlaceStep.PAGE_CLOSED, PlaceStep.ENDED, PlaceStep.NEEDS_NEW_KEY, PlaceStep.ON), none)
    }

    private fun tap(nodes: List<SemanticsNode>, words: String) {
        nodes.single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } && SemanticsActions.OnClick in node.config }.config[SemanticsActions.OnClick].action?.invoke()
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun theButtonsDoWhatTheySay() {
        drawn(state(PlaceStep.OFFER)) { tap(it, "Open the page") }
        assertEquals(PlaceLanguage.ENGLISH, assertIs<DeviceConfigAction.PlaceOpenPage>(actions.single()).language)
        actions.clear()
        drawn(state(PlaceStep.PAGE)) { tap(it, "I said yes, go on") }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.PlaceGoOn), actions)
        actions.clear()
        drawn(state(PlaceStep.NEEDS_BLUETOOTH, transport = TransportKind.LAN)) { tap(it, "Reconnect over Bluetooth") }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.ReconnectOverBluetooth), actions)
        drawn(state(PlaceStep.NEEDS_BLUETOOTH)) { assertFalse("Reconnect over Bluetooth" in it.words()) }
    }

    /** The hour of a visit can end while the card is open. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun afterAnHourTheCardSaysFromWhenOnThePageComesBack() {
        val nowS = System.currentTimeMillis() / 1000
        fun words(visitAt: Long, often: Boolean = false) = drawn(state(null).copy(place = HostedPlaceState(PlaceStep.PAGE, "0c13", visitAt = visitAt, often = often)), "en-LATER-$often".takeIf { visitAt < nowS }) { it.words() }
        assertTrue("Open the page again" in words(nowS))
        val later = words(nowS - 7_200)
        assertFalse("Open the page again" in later)
        val at = formatEpoch(nowS + 79_200, kotlinx.datetime.TimeZone.currentSystemDefault(), "EEE d MMM HH:mm")
        assertTrue(later.any { at in it }, "$later")
        assertFalse(later.any { PLACE_EMAIL in it })
        assertTrue(words(nowS - 7_200, often = true).any { PLACE_EMAIL in it })
    }

    /** With no answer the card names the time of the next page only while that is ahead. */
    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun noAnswerNamesNoTimeThatIsOver() {
        val nowS = System.currentTimeMillis() / 1000
        fun words(visitAt: Long) = drawn(state(null).copy(place = HostedPlaceState(PlaceStep.NO_ANSWER, "0c13", visitAt = visitAt))) { it.words() }
        assertTrue("Try again" in words(nowS) && "Open the page again" in words(nowS))
        assertTrue(words(nowS - 7_200).any { "Please try again from" in it })
        val over = words(nowS - 90_000)
        assertFalse(over.any { "Please try again from" in it } || "Open the page again" in over, "$over")
        assertTrue("Try again" in over)
    }

    @Test
    @Config(qualifiers = "ar-rEG-w411dp-h1400dp-xhdpi")
    fun theArabicAppOpensTheArabicPage() {
        drawn(state(PlaceStep.OFFER)) { tap(it, "فتح الصفحة") }
        assertEquals(PlaceLanguage.ARABIC, assertIs<DeviceConfigAction.PlaceOpenPage>(actions.single()).language)
    }

    @Test
    @Config(qualifiers = "en-rUS-w411dp-h1400dp-xhdpi")
    fun theFormOfOnesOwnStoreHidesItAndALostLinkDoesNot() {
        val title = "A place for your sensor"
        val open = state(PlaceStep.OFFER)
        drawn(open) { assertTrue(title in it.words()) }
        drawn(open.copy(upload = open.upload.copy(form = UploadForm(null, null)))) { assertFalse(title in it.words()) }
        drawn(state(PlaceStep.NEEDS_BLUETOOTH, upload = DeviceUploadState())) { assertTrue(title in it.words()) }
        assertTrue(DeviceSection.Upload in state(PlaceStep.NEEDS_BLUETOOTH, upload = DeviceUploadState()).sections)
        assertFalse(DeviceSection.Upload in state(null, upload = DeviceUploadState()).sections)
    }
}
