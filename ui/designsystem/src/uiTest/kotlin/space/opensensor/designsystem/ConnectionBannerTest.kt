package space.opensensor.designsystem

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import org.jetbrains.compose.resources.stringResource
import space.opensensor.data.DeviceContinuityPolicy
import space.opensensor.data.DeviceMessage
import space.opensensor.data.ble.ConnectionState
import space.opensensor.designsystem.resources.Res
import space.opensensor.designsystem.resources.conn_bluetooth_settings
import space.opensensor.strings.resources.conn_failed
import space.opensensor.strings.resources.conn_pairing_repair
import space.opensensor.strings.resources.msg_identity_thing_ble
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

    /** "Move closer" is no help for a refused identity, so the banner says what happened at every level. */
    @Test
    fun aFailureWithItsOwnWordsShowsThem() {
        for (technical in listOf(false, true)) {
            runComposeUiTest {
                var words = ""
                var general = ""
                setContent {
                    OpenSensorTheme {
                        words = stringResource(SharedRes.string.msg_identity_thing_ble)
                        general = stringResource(SharedRes.string.conn_failed)
                        ConnectionBanner(
                            state = ConnectionState.Failed("identity", message = DeviceMessage.IdentityRejected(DeviceContinuityPolicy.Reason.HARDWARE_CHANGE_REQUIRES_BLE)),
                            reconnecting = null,
                            technical = technical,
                            pairingRepair = false,
                            onOpenBluetoothSettings = {},
                        )
                    }
                }
                awaitContent()
                onNodeWithText(words).assertExists()
                onAllNodesWithText(general).assertCountEquals(0)
            }
        }
    }
}
