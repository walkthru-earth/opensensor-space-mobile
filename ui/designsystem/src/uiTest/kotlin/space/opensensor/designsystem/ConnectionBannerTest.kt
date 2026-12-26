package space.opensensor.designsystem

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.ble.ConnectionState
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.conn_bluetooth_settings
import space.opensensor.strings.resources.conn_pairing_repair
import space.opensensor.uitest.awaitContent
import kotlin.test.Test
import space.opensensor.strings.resources.Res as SharedRes

/** iOS has no public link to its Bluetooth settings, so a lost pairing names the steps without a button. */
@OptIn(ExperimentalTestApi::class)
class ConnectionBannerTest {
    @Test
    fun aLostPairingOffersNoBluetoothSettingsButton() = runComposeUiTest {
        var repair = ""
        var button = ""
        setContent {
            OpenSensorTheme {
                repair = stringResource(SharedRes.string.conn_pairing_repair)
                button = stringResource(Res.string.conn_bluetooth_settings)
                ConnectionBanner(
                    state = ConnectionState.Failed("BOND_MISSING"),
                    reconnecting = null,
                    technical = false,
                    pairingRepair = true,
                    onOpenBluetoothSettings = {},
                )
            }
        }
        awaitContent()
        onNodeWithText(repair).assertExists()
        onAllNodesWithText(button).assertCountEquals(0)
    }
}
