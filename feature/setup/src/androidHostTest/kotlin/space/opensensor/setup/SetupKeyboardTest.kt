package space.opensensor.setup

import androidx.compose.runtime.remember
import androidx.compose.ui.semantics.SemanticsActions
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
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.LocationConfig
import space.opensensor.data.protocol.ThingConfig
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.device.DeviceConfigController
import space.opensensor.device.DeviceConfigNotice
import space.opensensor.device.DeviceConfigSnapshot
import space.opensensor.device.DeviceConfigSource
import space.opensensor.model.StepId
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SmallPhones
import kotlin.test.assertEquals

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
        ),
    )
    override val notices = MutableSharedFlow<DeviceConfigNotice>()
    override suspend fun readLocation(): DeviceConfig = DeviceConfig(location = LocationConfig(cell = Plans.CELL, resolution = 8, country = ""), thing = ThingConfig(setup = 1))
    override suspend fun writeLocation(patch: ConfigPatch): DeviceConfig? = null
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

/** The keyboard covers the lower half of a small phone. The field in use and the Next button below the page stay above it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SetupKeyboardTest {
    @Test
    fun theNameAndNextStayAboveTheKeyboard() {
        Metrics.install(emptyList())
        for (phone in SmallPhones) {
            val port = FakePort()
            val scope = CoroutineScope(Dispatchers.Unconfined)
            val controller = SetupController(scope, port)
            PhonePage(phone) {
                val config = remember {
                    DeviceConfigController(
                        scope,
                        ReadySource(),
                        MutableStateFlow(DetailLevel.SIMPLE),
                        templates = MutableStateFlow(emptyList()),
                        manifestOf = { _, _ -> Plans.manifest(Plans.step("name")) },
                    )
                }
                OpenSensorTheme {
                    SetupScreen(controller, config, bluetooth = null, onConfigAction = {}, onClose = {}, onOpenSensor = {})
                }
            }.use { page ->
                controller.find()
                controller.choose(port.nearby.value.first())
                page.settle()
                port.ready("AA")
                page.settle()
                assertEquals(SetupPage.Step(StepId.NAME), controller.state.value.page)
                page.assertFieldAboveKeyboard(page.nodes().single { it.config.contains(SemanticsActions.SetText) })
                page.assertAboveKeyboard(page.nodes(merged = true).last { it.config.contains(SemanticsActions.OnClick) && !it.config.contains(SemanticsActions.SetText) })
            }
        }
    }
}
