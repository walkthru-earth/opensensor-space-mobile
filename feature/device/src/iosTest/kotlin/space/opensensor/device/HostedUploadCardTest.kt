package space.opensensor.device

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assert
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasTestTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.v2.runComposeUiTest
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.protocol.BleConfig
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.UploadField
import space.opensensor.settings.DetailLevel
import kotlin.test.Test

/** The form of [UploadPreset.HOSTED] shows the values it fills in and takes typing for the key only. */
@OptIn(ExperimentalTestApi::class)
class HostedUploadCardTest {
    /** A sensor on paired Bluetooth, where the key field takes typing. */
    private val snapshot = DeviceConfigSnapshot(
        connection = ConnectionState.Ready(247),
        transport = TransportKind.BLE,
        info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v4"),
        config = ConfigSnapshot(DeviceConfig(ble = BleConfig(pair = "random", pinSet = 1, pinDefault = 0, bonds = 1, display = 1)), rebootRequired = false, rawJson = "", atEpochMs = 1),
    )
    private val thing = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"

    @Test
    fun theOwnerTypesTheKeyOnly() = runComposeUiTest {
        val upload = DeviceUploadState(supported = true, thing = thing, form = UploadForm(UploadPreset.HOSTED, UploadPreset.hostedDraft(thing)))
        setContent { MaterialTheme { CloudUploadCard(DeviceConfigUiState(snapshot, level = DetailLevel.DETAILED, upload = upload), onAction = {}) } }
        onNode(hasSetTextAction()).assert(hasTestTag("upload-${UploadField.SC_KEY.wire}"))
        val source = "https://source.coop/walkthru-earth/$thing"
        for (value in listOf("walkthru-earth", thing, "walkthru-earth--$thing", "Walkthru.Earth", "https://walkthru.earth", source)) {
            onNodeWithText(value, useUnmergedTree = true).assertExists()
        }
    }
}
