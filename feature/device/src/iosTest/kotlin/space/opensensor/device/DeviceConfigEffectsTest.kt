package space.opensensor.device

import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.SnackbarHost
import androidx.compose.material3.SnackbarHostState
import androidx.compose.runtime.remember
import androidx.compose.runtime.rememberCoroutineScope
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.runBlocking
import org.jetbrains.compose.resources.getString
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.protocol.ConfigPatch
import space.opensensor.device.resources.Res
import space.opensensor.device.resources.lan_reconnect_ble
import space.opensensor.settings.DetailLevel
import space.opensensor.strings.resources.msg_busy
import space.opensensor.strings.resources.msg_secret_needs_bluetooth
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue
import space.opensensor.strings.resources.Res as SharedRes

/**
 * A secret refused on LAN (#169) shows its snackbar with the Bluetooth reconnect, and the action
 * runs the reconnect. Other notices show their line alone. Rendered headless on the iOS simulator.
 */
@OptIn(ExperimentalTestApi::class)
class DeviceConfigEffectsTest {
    /** Only the notices matter here. Nothing in these tests sends a command. */
    private class NoticeSource : DeviceConfigSource {
        override val snapshot = MutableStateFlow(DeviceConfigSnapshot(address = "AA"))
        override val notices = MutableSharedFlow<DeviceConfigNotice>(extraBufferCapacity = 8)
        override fun refreshConfig() = Unit
        override fun applyConfig(patch: ConfigPatch, change: DeviceMessage.ConfigChange) = Unit
        override fun reboot() = Unit
        override fun scanWifi() = Unit
        override fun clearWifiScan() = Unit
        override fun fetchToken() = Unit
        override fun rotateToken() = Unit
        override fun clearBonds() = Unit
        override suspend fun applySensorConfig(patch: ConfigPatch): ConfigSnapshot = error("not sent here")
        override suspend fun recordSensor(serial: String, vendor: String, model: String, batch: String, source: String) = Unit
        override fun reconnect() = Unit
        override fun reconnectOverBluetooth() = Unit
    }

    private val source = NoticeSource()
    private var reconnects = 0

    private fun ComposeUiTest.showEffects() {
        // The first string read loads Compose resources in real time, about 5 s on the simulator.
        // Pay it here, untimed, so the timed wait in [show] does not race the cold load.
        runBlocking {
            getString(SharedRes.string.msg_secret_needs_bluetooth)
            getString(Res.string.lan_reconnect_ble)
            getString(SharedRes.string.msg_busy)
        }
        setContent {
            val scope = rememberCoroutineScope()
            val controller = remember { DeviceConfigController(scope, source, flowOf(DetailLevel.SIMPLE)) }
            val snackbar = remember { SnackbarHostState() }
            MaterialTheme {
                DeviceConfigEffects(controller, snackbar) { reconnects++ }
                SnackbarHost(snackbar)
            }
        }
        waitForIdle()
    }

    /**
     * Sends [notice] and waits until [text] shows. The snackbar text comes from Compose resources,
     * which load in real time, off the test clock. [showEffects] warms them, and this still waits
     * on the wall clock, up to [SHOW_TIMEOUT_MS], in case a load is slow on CI. A short snackbar
     * stays for 4 s of test clock, and the wait sees it one frame after it shows.
     */
    private fun ComposeUiTest.show(notice: DeviceConfigNotice, text: String) {
        // Guards the source to controller hop only. The source does not replay, so a send before the
        // controller collects would be lost. The controller to DeviceConfigEffects hop starts in
        // the same composition, and the waitForIdle in [showEffects] covers it.
        waitUntil("the controller collects notices", SHOW_TIMEOUT_MS) { source.notices.subscriptionCount.value > 0 }
        source.notices.tryEmit(notice)
        waitUntil("a snackbar reads \"$text\"", SHOW_TIMEOUT_MS) {
            onAllNodesWithText(text).fetchSemanticsNodes().isNotEmpty()
        }
    }

    @Test
    fun aRefusedSecretOffersTheBluetoothReconnect() = runComposeUiTest {
        showEffects()
        show(DeviceConfigNotice.Device(DeviceMessage.SecretNeedsBluetooth), "Passwords and PINs go over Bluetooth only.")
        assertEquals(0, reconnects)

        onNodeWithText("Reconnect over Bluetooth").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        assertEquals(1, reconnects)
    }

    @Test
    fun anotherNoticeShowsItsLineAlone() = runComposeUiTest {
        showEffects()
        show(DeviceConfigNotice.Device(DeviceMessage.Busy), "Wait for the current sensor task to finish.")
        assertTrue(onAllNodesWithText("Reconnect over Bluetooth").fetchSemanticsNodes().isEmpty())
        assertEquals(0, reconnects)
    }

    private companion object {
        /**
         * Wall clock time for one wait. A cold resource load took about 5 s locally and 6.4 s on CI.
         * With the strings warm the snackbar shows within a few frames. A passing test never waits
         * the full budget, so this is a wide safety net.
         */
        const val SHOW_TIMEOUT_MS = 30_000L
    }
}
