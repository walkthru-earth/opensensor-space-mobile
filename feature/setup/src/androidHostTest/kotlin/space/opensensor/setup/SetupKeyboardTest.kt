package space.opensensor.setup

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.DeviceMessage
import space.opensensor.data.WifiScanState
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.LocationConfig
import space.opensensor.data.protocol.SetupAck
import space.opensensor.data.protocol.ThingConfig
import space.opensensor.data.protocol.WifiConfig
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.device.DeviceConfigController
import space.opensensor.device.DeviceConfigNotice
import space.opensensor.device.DeviceConfigSnapshot
import space.opensensor.device.DeviceConfigSource
import space.opensensor.model.StepId
import space.opensensor.model.ThingSite
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A ready board that has its area and asks for setup, so the wizard goes on to the steps of its template. */
private class ReadySource : DeviceConfigSource {
    override val snapshot = MutableStateFlow(
        DeviceConfigSnapshot(
            address = "AA",
            connection = ConnectionState.Ready(247),
            info = DeviceInfo(
                proto = 3,
                schema = "waveshare-sim7670g-telemetry-v5",
                dict = "50a53393e940be182ded0b1119de6ac6d9521e7d28dfd244a24666ccf2a616c7",
            ),
            wifiScan = WifiScanState.Done(listOf(Frame.WifiAp(-50, 3, 6, NETWORK), Frame.WifiAp(-60, 3, 6, "next door")), 1),
            config = ConfigSnapshot(DeviceConfig(wifi = WifiConfig(on = 1, ssid = "", state = "off")), rebootRequired = false, rawJson = "", atEpochMs = 1),
        ),
    )
    override val notices = MutableSharedFlow<DeviceConfigNotice>()
    override suspend fun readSite(): ThingSite = ThingSite(title = "Roof")
    override suspend fun readLocation(): DeviceConfig = DeviceConfig(location = LocationConfig(cell = Plans.CELL, resolution = 8, country = ""), thing = ThingConfig(setup = 1))

    /** The board keeps the step that is done and needs no setup any more. */
    override suspend fun writeLocation(patch: ConfigPatch): DeviceConfig =
        readLocation().copy(thing = ThingConfig(setup = 0, setupV = SetupAck.version(listOf("wifi")), setupAck = 1))

    override fun refreshConfig() = Unit
    override fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange) = Unit
    override fun reboot() = Unit
    override fun scanWifi() = Unit
    override fun clearWifiScan() = Unit
    override fun fetchToken() = Unit
    override fun rotateToken() = Unit
    override fun clearBonds() = Unit
    override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot = error("not used")
    override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) = Unit
    override fun reconnect() = Unit
    override fun reconnectOverBluetooth() = Unit
}

private const val NETWORK = "home"

/** With the keyboard open, each field of setup is whole above the bar with Back and Next, and the bar is above the keyboard. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupKeyboardTest {
    /** The small phones, and one of a common size, where a long page ends lower than the keyboard starts. */
    private val phones = SmallPhones.map { it to 260 } + (Phone(width = 411, height = 840) to 320)

    /** The settings of the board on the page now. */
    private lateinit var config: DeviceConfigController

    /** Each phone at the page Air of a board whose first step is [id], through the real screen. */
    private fun step(id: StepId, arrive: PhonePage.(SetupController) -> Unit = {}, check: PhonePage.(Int) -> Unit) {
        Metrics.install(emptyList())
        for ((phone, keyboard) in phones) {
            val port = FakePort()
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val controller = SetupController(scope, port, pick = SetupCandidate("AA", "OS-1"))
            config = DeviceConfigController(
                scope,
                ReadySource(),
                MutableStateFlow(DetailLevel.SIMPLE),
                templates = MutableStateFlow(emptyList()),
                manifestOf = { _, _ -> Plans.manifest(Plans.step(id.id)) },
            )
            PhonePage(phone) {
                OpenSensorTheme {
                    SetupScreen(controller, config, bluetooth = null, onConfigAction = {}, onClose = {}, onOpenSensor = {})
                }
            }.use { page ->
                page.settle()
                port.ready("AA")
                page.settle()
                assertEquals(SetupPage.Air, controller.state.value.page)
                assertEquals(emptyList(), page.cutTexts(), "$phone")
                val buttons = page.nodes(merged = true).filter { it.config.contains(SemanticsActions.OnClick) }
                assertEquals(3, buttons.size, "the arrow, Do it later and Go on")
                buttons.forEach { page.assertSeen(it) }
                controller.goOn()
                page.settle()
                assertEquals(SetupPage.Step(id), controller.state.value.page)
                page.arrive(controller)
                page.check(keyboard)
            }
        }
    }

    private fun PhonePage.fields(): List<SemanticsNode> = nodes().filter { it.config.contains(SemanticsActions.SetText) }

    /** Next, the last control of the page. */
    private fun PhonePage.next(): SemanticsNode = nodes(merged = true).last { it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsActions.SetText) }

    /** Scrolls field [index] up to where a finger reaches it, taps it and looks for it above the bar. */
    private fun PhonePage.type(index: Int, keyboard: Int) {
        fun reached() = fields().getOrNull(index)?.let { it.boundsInRoot.height >= it.size.height / 2 && it.boundsInRoot.center.y < next().boundsInRoot.top } == true
        while (!reached()) assertTrue(scroll(40f), "field $index is not on the page")
        assertFieldAboveKeyboard(fields()[index], keyboard, end = { next().boundsInRoot.top })
        assertSeen(next())
    }

    @Test
    fun theNameOnTheLastPage() = step(
        StepId.WIFI,
        arrive = { controller ->
            controller.skip { SetupForms() }
            settle()
            assertEquals(SetupPage.Done, controller.state.value.page)
        },
    ) { keyboard -> type(0, keyboard) }

    private fun PhonePage.says(vararg words: String) =
        nodes().any { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text in words } }

    /** Whether the last page says that the sensor saves. Its title and its sentence always agree. */
    private fun PhonePage.saysThatItSaves(): Boolean {
        val saves = says("Your sensor saves what it measures from now on.", "من دلوقتي الحساس بيحفظ اللي بيقيسه.")
        assertEquals(saves, says("All set", "كل حاجة جاهزة"), "the title")
        assertEquals(!saves, says("Not saving yet", "لسه مش بيحفظ"), "the other title")
        assertEquals(!saves, says("To go on, open the sensor and tap Finish setup.", "عشان الإعداد يكمل، لازم فتح الحساس والضغط على «إكمال الإعداد»."), "the way on")
        assertEquals(emptyList(), cutTexts())
        return saves
    }

    @Test
    fun theLastPageSaysThatTheSensorSavesOnceTheSensorSaysSo() = step(
        StepId.WIFI,
        arrive = { controller ->
            controller.skip(ack = config::ackSetup) { SetupForms() }
            settle()
            assertEquals(SetupPage.Done, controller.state.value.page)
        },
    ) { assertTrue(saysThatItSaves()) }

    /** As with a board whose template the phone could not get. No setup record goes out, so the board still asks for setup. */
    @Test
    fun theLastPageSaysHowToGoOnWhenTheSensorStillAsksForSetup() = step(
        StepId.WIFI,
        arrive = { controller ->
            controller.skip { SetupForms() }
            settle()
            assertEquals(SetupPage.Done, controller.state.value.page)
        },
    ) { assertTrue(!saysThatItSaves()) }

    /**
     * The password stands in a sheet of its own, which `WifiJoinSheetTest` of the Wi-Fi card holds above the keyboard. Here
     * "Go on without Wi-Fi" is the longest word of the bar, and Next keeps its own beside it or below it.
     */
    @Test
    fun theBarOfTheWifiPageShowsEachWordWhole() = step(StepId("wifi")) {
        for (words in listOf(setOf("Back", "رجوع"), setOf("Go on without Wi-Fi", "نكمّل من غير Wi-Fi"), setOf("Next", "التالي"))) {
            val text = nodes().single { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text in words } }
            assertSeen(text)
            assertEquals(emptyList(), cutTexts().filter { cut -> words.any { "'$it'" in cut } })
        }
        assertSeen(next())
    }
}
