package space.opensensor.history

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.data.ble.TransportKind
import space.opensensor.designsystem.labelText
import space.opensensor.uitest.awaitContent
import kotlin.test.Test

/** The History top bar carries the transport chip the platform hands it, and none without a link. */
@OptIn(ExperimentalTestApi::class)
class HistoryTopBarTest {
    private fun chips(transport: TransportKind?) = runComposeUiTest {
        var ble = ""
        var lan = ""
        setContent {
            MaterialTheme {
                ble = TransportKind.BLE.labelText()
                lan = TransportKind.LAN.labelText()
                HistoryTopBar(onBack = {}, transport = transport)
            }
        }
        awaitContent()
        onAllNodesWithText(ble).assertCountEquals(if (transport == TransportKind.BLE) 1 else 0)
        onAllNodesWithText(lan).assertCountEquals(if (transport == TransportKind.LAN) 1 else 0)
    }

    @Test fun aBluetoothLinkShowsTheBluetoothChip() = chips(TransportKind.BLE)

    @Test fun aWifiLinkShowsTheWifiChip() = chips(TransportKind.LAN)

    @Test fun noLinkShowsNoChip() = chips(null)

    @Test
    fun theBarSaysWhoseHistoryItIs() = runComposeUiTest {
        setContent { MaterialTheme { HistoryTopBar(onBack = {}, transport = null, sensor = "Bedroom") } }
        awaitContent()
        onAllNodesWithText("Bedroom").assertCountEquals(1)
    }
}
