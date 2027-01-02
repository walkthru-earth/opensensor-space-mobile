package space.opensensor.device

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.fillMaxWidth
import androidx.compose.runtime.Composable
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.testTag
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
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
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LocationConfig
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

private const val CELL = "883e628e25fffff"
private const val OTHER_CELL = "883e628e27fffff"

/** What the area map and the card that opens it say of an area, before and after it is on the sensor. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h760dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class AreaMapTest {
    init {
        Metrics.install(emptyList())
    }

    private fun state(stored: String, drafted: String, level: DetailLevel = DetailLevel.SIMPLE) = DeviceConfigUiState(
        DeviceConfigSnapshot(connection = ConnectionState.Ready(247), transport = TransportKind.BLE, info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5")),
        level = level,
        location = DeviceLocationState().withPage(DeviceConfig(location = LocationConfig(cell = stored, resolution = 8, country = "")))
            .copy(draft = DeviceLocationDraft(cell = drafted)),
    )

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun <T> page(content: @Composable () -> Unit, read: (List<SemanticsNode>) -> T): T {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        activity.get().setContent { OpenSensorTheme { content() } }
        settle()
        return read(checkNotNull(root(activity.get().window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)).also {
            activity.pause().stop().destroy()
            settle()
        }
    }

    private fun List<SemanticsNode>.texts() = flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    /** The line of the card under the choice of Fixed and Moving. */
    private fun cardLine(stored: String, drafted: String): String =
        page({ DeviceLocationForm(state(stored, drafted), {}) }) { nodes -> nodes.texts().first { it != "Choose area" } }

    @Test
    fun theCardDoesNotCallAnAreaSetThatOnlyThePhoneKnows() {
        assertEquals("Not set", cardLine(stored = "", drafted = ""))
        assertEquals("Chosen, not saved yet", cardLine(stored = "", drafted = CELL))
        assertEquals("Chosen, not saved yet", cardLine(stored = CELL, drafted = OTHER_CELL))
        assertEquals("Area set", cardLine(stored = CELL, drafted = CELL))
    }

    private val actions = mutableListOf<DeviceConfigAction>()
    private var closed = 0

    /** The page around the map, with an empty box for the map itself, which needs its native library. */
    private fun <T> map(state: DeviceConfigUiState, read: (List<SemanticsNode>) -> T): T = page({
        LocationPickerPage(state, { actions += it }, onLocate = {}, onUseGnss = {}, onClose = { closed++ }) { modifier, controls ->
            Column(modifier.fillMaxWidth().testTag("map")) { controls() }
        }
    }, read)

    private fun List<SemanticsNode>.button(words: String) = singleOrNull { node -> node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } }

    private val SemanticsNode.enabled get() = !config.contains(SemanticsProperties.Disabled)

    @Test
    fun theLastThingOnTheMapPageIsTheSaveOfTheChosenArea() {
        map(state(stored = "", drafted = CELL)) { nodes ->
            assertTrue("Chosen, not saved yet" in nodes.texts())
            val save = checkNotNull(nodes.button("Save this area"))
            assertTrue(save.enabled)
            val others = nodes.filter { it.id != save.id && it.config.contains(SemanticsActions.OnClick) }
            assertTrue(others.all { it.boundsInRoot.bottom <= save.boundsInRoot.top }, "no other button is below Save")
            assertTrue(save.boundsInRoot.width > nodes.first().boundsInRoot.width * 0.8f, "Save is as wide as the page")
            save.config[SemanticsActions.OnClick].action?.invoke()
        }
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.SaveLocation), actions)
        assertEquals(1, closed)
    }

    @Test
    fun withNoAreaThePhoneLocationIsAButtonWithWordsAndSaveWaits() {
        map(state(stored = "", drafted = "")) { nodes ->
            assertTrue("Tap the area where the sensor stands" in nodes.texts())
            assertTrue(checkNotNull(nodes.button("Use phone location")).enabled)
            assertFalse(checkNotNull(nodes.button("Save this area")).enabled)
            assertNull(nodes.button("Clear location"))
        }
    }

    @Test
    fun aClearedAreaSaysThatTheSensorStillHasIt() {
        map(state(stored = CELL, drafted = "")) { nodes ->
            assertTrue("Removed here, still saved on the sensor" in nodes.texts())
            assertNull(nodes.button("Save this area"))
            assertTrue(checkNotNull(nodes.button("Save on device")).enabled)
        }
    }

    /** The most words that can stand below the map, a new area on a board with a receiver at Detailed. */
    private fun fullPage() = state(stored = CELL, drafted = OTHER_CELL, level = DetailLevel.DETAILED).let { it.copy(location = it.location.copy(gnssReceiver = true, gnssCell = CELL)) }

    /** The words of the area in the page language, and "Use phone location". Nothing scrolls out of sight and no word breaks. */
    private fun assertPhoneLocationIsWhole(words: String) = map(state(stored = "", drafted = "")) { nodes ->
        val button = checkNotNull(nodes.button(words))
        assertTrue(button.size.height >= 96 && button.boundsInRoot.height >= button.size.height - 1, "$words shows ${button.boundsInRoot.height} of ${button.size.height}")
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h568dp-xhdpi", fontScale = 2f)
    fun theLargestTextDoesNotHideThePhoneLocation() = assertPhoneLocationIsWhole("Use phone location")

    @Test
    @Config(qualifiers = "ar-rEG-w320dp-h568dp-xhdpi", fontScale = 2f)
    fun norDoesItInArabic() = assertPhoneLocationIsWhole("استخدام موقع الهاتف")

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h568dp-xhdpi", fontScale = 2f)
    fun noWordOfTheAreaBreaksBesideClear() = map(state(stored = "", drafted = CELL)) { nodes ->
        val node = nodes.single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Chosen, not saved yet" } }
        val layouts = mutableListOf<TextLayoutResult>()
        node.config[SemanticsActions.GetTextLayoutResult].action?.invoke(layouts)
        val layout = layouts.single()
        val text = layout.layoutInput.text.text
        for (line in 0 until layout.lineCount - 1) {
            val end = layout.getLineEnd(line)
            assertTrue(text[end - 1] == ' ' || text[end] == ' ', "a word breaks after \"${text.substring(0, end)}\"")
        }
    }

    @Test
    fun fixedOrMovingIsAskedOnlyWhereItCanMatter() {
        fun asked(mobility: ThingMobility?, receiver: Boolean, level: DetailLevel = DetailLevel.SIMPLE) = page({
            val at = state(stored = CELL, drafted = CELL).copy(level = level)
            DeviceLocationForm(at.copy(location = at.location.copy(mobility = mobility, gnssReceiver = receiver)), {})
        }) { nodes -> "Moving" in nodes.texts() }
        assertTrue(asked(ThingMobility.FIXED, receiver = true))
        assertTrue(asked(ThingMobility.MOVING, receiver = true))
        // It can be set back to Fixed.
        assertTrue(asked(ThingMobility.MOVING, receiver = false))
        assertFalse(asked(ThingMobility.FIXED, receiver = false))
        assertTrue(asked(ThingMobility.FIXED, receiver = false, level = DetailLevel.DETAILED), "somebody may carry it")
        assertFalse(asked(null, receiver = true))
        assertFalse(asked(null, receiver = false, level = DetailLevel.DETAILED), "older firmware refuses the key")
    }

    @Test
    fun setupHasAWayOnForASensorThatIsCarried() {
        val sent = mutableListOf<DeviceConfigAction>()
        fun lines(mobility: ThingMobility?, level: DetailLevel = DetailLevel.SIMPLE, inSetup: Boolean = true, tap: Boolean = false) = page({
            val at = state(stored = "", drafted = "").copy(level = level)
            DeviceLocationForm(at.copy(location = at.location.copy(mobility = mobility, gnssReceiver = false)), { if (it !is DeviceConfigAction.GpsShown) sent += it }, inSetup = inSetup)
        }) { nodes ->
            val line = nodes.filter { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "I carry this sensor with me" } }
            if (tap) nodes.single { it.config.contains(SemanticsActions.OnClick) && it in line }.config[SemanticsActions.OnClick].action?.invoke()
            line.isNotEmpty()
        }
        assertTrue(lines(ThingMobility.FIXED, tap = true))
        assertEquals(listOf<DeviceConfigAction>(DeviceConfigAction.SetMobility(ThingMobility.MOVING)), sent)
        assertFalse(lines(ThingMobility.MOVING), "the choice itself shows then")
        assertFalse(lines(ThingMobility.FIXED, level = DetailLevel.DETAILED))
        assertFalse(lines(null))
        assertFalse(lines(ThingMobility.FIXED, inSetup = false))
    }

    private fun assertSaveAndMapHaveRoom() {
        for (state in listOf(fullPage(), state(stored = "", drafted = ""), state(stored = "", drafted = CELL))) {
            map(state) { nodes ->
                val page = nodes.first().boundsInRoot
                val map = nodes.single { it.config.getOrNull(SemanticsProperties.TestTag) == "map" }.boundsInRoot
                assertTrue(map.height >= page.height * 0.25f, "the map keeps ${map.height} of ${page.height}")
                val save = nodes.last { it.config.contains(SemanticsActions.OnClick) }
                assertTrue(save.size.height >= 96 && save.boundsInRoot.height >= save.size.height - 1 && save.boundsInRoot.bottom <= page.bottom, "Save is whole, ${save.boundsInRoot} on $page")
            }
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h568dp-xhdpi", fontScale = 2f)
    fun aSmallPhoneWithTheLargestTextShowsTheMapAndSave() = assertSaveAndMapHaveRoom()

    @Test
    @Config(qualifiers = "ar-rEG-w320dp-h568dp-xhdpi", fontScale = 2f)
    fun soDoesOneInArabic() = assertSaveAndMapHaveRoom()

    @Test
    @Config(qualifiers = "en-rUS-w800dp-h360dp-xhdpi")
    fun soDoesAPhoneOnItsSide() = assertSaveAndMapHaveRoom()

    @Test
    @Config(qualifiers = "ar-rEG-w1000dp-h700dp-xhdpi")
    fun soDoesATablet() = assertSaveAndMapHaveRoom()
}
