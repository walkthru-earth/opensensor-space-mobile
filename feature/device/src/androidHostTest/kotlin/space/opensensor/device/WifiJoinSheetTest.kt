package space.opensensor.device

import android.view.View
import android.view.WindowInsets
import android.view.WindowManager
import android.view.inspector.WindowInspector
import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Box
import androidx.compose.foundation.rememberScrollState
import androidx.compose.foundation.verticalScroll
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.AnnotatedString
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.android.controller.ActivityController
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.WifiScanState
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.WifiConfig
import space.opensensor.designsystem.OpenSensorTheme
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
import kotlin.test.assertNull
import kotlin.test.assertTrue

// Invented values.
private const val PSK = "correct horse"
private const val KEYBOARD_DP = 260

/** Joining a network from the list, in a sheet that stands above the keyboard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w360dp-h640dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class WifiJoinSheetTest {
    init {
        Metrics.install(emptyList())
    }

    private val joins = mutableListOf<WifiJoin>()

    private fun state(scan: WifiScanState = WifiScanState.Done(listOf(Frame.WifiAp(-50, 3, 6, "home"), Frame.WifiAp(-60, 0, 1, "cafe")), atEpochMs = 1)) = DeviceConfigUiState(
        DeviceConfigSnapshot(
            address = "AA",
            connection = ConnectionState.Ready(247),
            transport = TransportKind.BLE,
            info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5"),
            wifiScan = scan,
        ),
    )

    private fun settle() = settleFrames(800)

    private inner class Page(val activity: ActivityController<ComponentActivity>) {
        /** The window of the sheet, which is a dialog of its own on Android. */
        val sheet: View? get() = WindowInspector.getGlobalWindowViews().firstOrNull { it !== activity.get().window.decorView && it.isAttachedToWindow }

        fun nodes(view: View = activity.get().window.decorView): List<SemanticsNode> = checkNotNull(composeRoot(view)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)

        fun tap(words: String, view: View = activity.get().window.decorView) {
            nodes(view).button(words).config[SemanticsActions.OnClick].action?.invoke()
            settle()
        }

        fun type(field: Int, words: String) {
            nodes(checkNotNull(sheet)).fields()[field].config[SemanticsActions.SetText].action?.invoke(AnnotatedString(words))
            settle()
        }
    }

    private fun List<SemanticsNode>.texts() = flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }

    private fun List<SemanticsNode>.button(words: String) =
        single { node -> node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == words } }

    private fun List<SemanticsNode>.fields() = filter { it.config.contains(SemanticsActions.SetText) }

    private val SemanticsNode.enabled get() = !config.contains(SemanticsProperties.Disabled)

    private fun page(state: DeviceConfigUiState = state(), check: Page.() -> Unit) {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().showWithOwnFrames {
            OpenSensorTheme {
                Box(Modifier.verticalScroll(rememberScrollState())) {
                    WifiCard(state, onToggleWifi = {}, onScan = {}, onClearScan = {}, onJoin = { joins += it })
                }
            }
        }
        settle()
        try {
            Page(activity).check()
        } finally {
            activity.pause().stop().destroy()
            settle()
        }
    }

    @Test
    fun aTapOnANetworkOpensTheSheetWithTheFieldReadyToType() = page {
        assertNull(sheet)
        tap("home")
        val nodes = nodes(assertNotNull(sheet))
        assertTrue(nodes.texts().any { "home" in it })
        assertEquals(true, nodes.fields().single().config.getOrNull(SemanticsProperties.Focused))
        assertFalse(nodes.button("Save and connect").enabled)
        type(0, PSK)
        tap("Save and connect", checkNotNull(sheet))
        assertEquals(listOf(WifiJoin("home", PSK, open = false)), joins)
        assertNull(sheet, "the sheet goes with the tap")
    }

    @Test
    fun anOpenNetworkAsksForNothing() = page {
        tap("cafe")
        assertEquals(0, nodes(checkNotNull(sheet)).fields().size)
        tap("Save and connect", checkNotNull(sheet))
        assertEquals(listOf(WifiJoin("cafe", "", open = true)), joins)
    }

    @Test
    fun aNetworkThatHidesItsNameIsTyped() = page {
        tap("Another network")
        assertFalse(nodes(checkNotNull(sheet)).button("Save and connect").enabled)
        type(0, "attic")
        // Without a passphrase it is an open network, with one it is not.
        assertTrue(nodes(checkNotNull(sheet)).button("Save and connect").enabled)
        type(1, "short")
        assertFalse(nodes(checkNotNull(sheet)).button("Save and connect").enabled)
        type(1, PSK)
        tap("Save and connect", checkNotNull(sheet))
        tap("Another network")
        type(0, "attic")
        tap("Save and connect", checkNotNull(sheet))
        assertEquals(listOf(WifiJoin("attic", PSK, open = false), WifiJoin("attic", "", open = true)), joins)
    }

    @Test
    fun aNameThatIsTooLongSaysSo() = page {
        tap("Another network")
        type(0, "ش".repeat(17))
        val nodes = nodes(checkNotNull(sheet))
        assertTrue("Too long for the name of a network" in nodes.texts())
        assertFalse(nodes.button("Save and connect").enabled)
    }

    @Test
    fun anotherNetworkIsThereWhenTheSearchFindsNothingOrFails() {
        page(state(WifiScanState.Done(emptyList(), atEpochMs = 1))) { nodes().button("Another network") }
        page(state(WifiScanState.Failed("", unavailable = false))) { nodes().button("Another network") }
    }

    @Test
    fun theSheetWithThePassphraseStaysOutOfCaptures() = page {
        fun View.secure() = (layoutParams as WindowManager.LayoutParams).flags and WindowManager.LayoutParams.FLAG_SECURE != 0
        tap("home")
        assertTrue(checkNotNull(sheet).secure(), "the window of the sheet")
        assertTrue(activity.get().window.decorView.secure(), "the window of the page")
        tap("Cancel", checkNotNull(sheet))
        assertNull(sheet)
        assertFalse(activity.get().window.decorView.secure())
    }

    /** How often a card that [finds] by itself asked for networks when it opened. */
    private fun searches(finds: Boolean, wifi: String?, scan: WifiScanState = WifiScanState.Idle): Int {
        var scans = 0
        val state = state(scan).let { s ->
            val config = wifi?.let { ConfigSnapshot(DeviceConfig(wifi = WifiConfig(on = 1, ssid = "home", state = it)), rebootRequired = false, rawJson = "", atEpochMs = 1) }
            s.copy(snapshot = s.snapshot.copy(config = config))
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().showWithOwnFrames {
            OpenSensorTheme { WifiCard(state, onToggleWifi = {}, onScan = { scans++ }, onClearScan = {}, onJoin = {}, findsByItself = finds) }
        }
        settle()
        activity.pause().stop().destroy()
        settle()
        return scans
    }

    @Test
    fun setupLooksForNetworksByItselfOnceAndOnlyWhenThereIsAReason() {
        assertEquals(1, searches(finds = true, wifi = "off"))
        assertEquals(1, searches(finds = true, wifi = "failed"))
        assertEquals(0, searches(finds = true, wifi = "connected"))
        assertEquals(0, searches(finds = true, wifi = null), "the sensor was not read yet")
        assertEquals(0, searches(finds = true, wifi = "off", scan = WifiScanState.Done(emptyList(), atEpochMs = 1)))
        assertEquals(0, searches(finds = false, wifi = "off"), "Device settings waits for the tap")
    }

    /** The field and the button that sends it are both whole between the top of the screen and the keyboard. */
    private fun assertAboveTheKeyboard(row: String) = page {
        tap(row)
        val window = checkNotNull(sheet)
        val density = window.resources.displayMetrics.density
        val keyboard = (KEYBOARD_DP * density).toInt()
        window.dispatchApplyWindowInsets(
            WindowInsets.Builder().setInsets(WindowInsets.Type.ime(), android.graphics.Insets.of(0, 0, 0, keyboard)).setVisible(WindowInsets.Type.ime(), true).build(),
        )
        settle()
        val nodes = nodes(window)
        val limit = window.height - keyboard
        val parts = nodes.fields() + nodes.button(checkNotNull(nodes.texts().firstOrNull { it == "Save and connect" || it == "حفظ واتصال" }) { "${nodes.texts()}" })
        parts.forEach { node ->
            val box = node.boundsInWindow
            assertTrue(box.height >= node.size.height - 1 && box.bottom <= limit && box.top >= 0f, "$box of ${node.size} above $limit")
        }
    }

    @Test
    fun theFieldAndItsButtonStandAboveTheKeyboard() {
        assertAboveTheKeyboard("home")
        assertAboveTheKeyboard("Another network")
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h568dp-xhdpi")
    fun alsoOnASmallPhone() = assertAboveTheKeyboard("home")
}
