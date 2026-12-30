package space.opensensor.device

import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsNodeInteraction
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.onNodeWithTag
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performSemanticsAction
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.LayoutDirection
import space.opensensor.data.WifiScanState
import space.opensensor.data.ble.ConfigSnapshot
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.protocol.Applies
import space.opensensor.data.protocol.BleConfig
import space.opensensor.data.protocol.ConfigField
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.FieldType
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadField
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.sync.PlanField
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * A number typed or pasted with Arabic-Indic or Persian digits reads as the same number. A
 * passphrase, a key and a free text keep the digits their owner typed.
 */
@OptIn(ExperimentalTestApi::class)
class TypedDigitsTest {
    private val state = DeviceConfigUiState(
        DeviceConfigSnapshot(
            address = "AA",
            connection = ConnectionState.Ready(247),
            transport = TransportKind.BLE,
            info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v4"),
            wifiScan = WifiScanState.Done(listOf(Frame.WifiAp(rssi = -50, auth = 3, channel = 6, ssid = "home")), atEpochMs = 1),
            config = ConfigSnapshot(
                config = DeviceConfig(ble = BleConfig(pair = "random", pinSet = 1, pinDefault = 0, bonds = 1, display = 1)),
                rebootRequired = false,
                rawJson = "",
                atEpochMs = 1,
            ),
        ),
    )

    private fun SemanticsNodeInteraction.shownText(): String = fetchSemanticsNode().config.getOrNull(SemanticsProperties.EditableText)?.text.orEmpty()

    /** What the field holds behind its mask. */
    private fun SemanticsNodeInteraction.heldText(): String = fetchSemanticsNode().config.getOrNull(SemanticsProperties.InputText)?.text.orEmpty()

    @Test
    fun aPinTypedInEitherSetIsTheSamePin() {
        for (typed in listOf(ARABIC_PIN, PERSIAN_PIN)) {
            runComposeUiTest {
                setContent { MaterialTheme { PairingCard(state, onSave = {}, onReboot = {}) } }
                onNodeWithText("Fixed PIN").performSemanticsAction(SemanticsActions.OnClick)
                waitForIdle()
                onNode(hasSetTextAction()).performTextInput(typed)
                onNodeWithContentDescription("Show PIN").performSemanticsAction(SemanticsActions.OnClick)
                assertTrue(onNode(hasSetTextAction()).shownText() == LATIN_PIN, "the PIN field holds Latin digits")
            }
        }
    }

    private fun typedOnBoard(type: FieldType, typed: String): String {
        var value by mutableStateOf("")
        val field = PlanField(ConfigField("acme.key", type, Applies.IMMEDIATELY), label = null)
        runComposeUiTest {
            setContent {
                MaterialTheme {
                    GenericFieldsForm(state.copy(board = DeviceBoardState(supported = true, draft = mapOf("acme.key" to value))), listOf(field)) {
                        value = (it as DeviceConfigAction.BoardValue).value
                    }
                }
            }
            onNode(hasSetTextAction()).performTextInput(typed)
            waitForIdle()
        }
        return value
    }

    @Test
    fun aBoardNumberIsDraftedInLatinDigits() {
        val number = FieldType.IntBetween(-100, 5000)
        assertEquals("1250", typedOnBoard(number, "١٢٥٠"))
        assertEquals("-46", typedOnBoard(number, "-۴۶"))
    }

    /** In Arabic a limit or a choice below zero is marked for drawing, and read without the marks. */
    @Test
    fun aBoardLimitBelowZeroKeepsItsSignInArabic() = runComposeUiTest {
        val fields = listOf(FieldType.IntBetween(-10, 50), FieldType.Choice(listOf("-10", "auto")))
            .mapIndexed { i, type -> PlanField(ConfigField("acme.key$i", type, Applies.IMMEDIATELY), label = null) }
        var range = ""
        setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    range = allowedRange(FieldType.IntBetween(-10, 50))
                    GenericFieldsForm(state.copy(board = DeviceBoardState(supported = true)), fields) {}
                }
            }
        }
        waitForIdle()
        assertEquals("\u2068-10\u2069 to 50", range)
        onNodeWithText("-10 to 50", useUnmergedTree = true).assertExists()
        onNodeWithText("-10", useUnmergedTree = true).assertExists()
    }

    @Test
    fun aBoardTextKeepsItsDigits() {
        assertEquals("غرفة ٢", typedOnBoard(FieldType.Text(0, 40), "غرفة ٢"))
    }

    @Test
    fun theStickerCodeIsReadInLatinDigits() = runComposeUiTest {
        setContent { MaterialTheme { SensorIdentityCard(state, scan = null, onScan = null, onSave = { _, _ -> }) } }
        onNode(hasSetTextAction()).performTextInput("PMS5003T-٢٠٢٦٠٤٠٨۱۳۳۲")
        assertEquals(STICKER_EXAMPLE.take(9) + "202604081332", onNode(hasSetTextAction()).shownText())
    }

    @Test
    fun theWifiPassphraseKeepsItsDigits() = runComposeUiTest {
        setContent { MaterialTheme { WifiCard(state, onToggleWifi = {}, onScan = {}, onClearScan = {}, onJoin = {}) } }
        onNodeWithText("home").performSemanticsAction(SemanticsActions.OnClick)
        waitForIdle()
        onNode(hasSetTextAction()).performTextInput(MIXED_TEXT)
        assertTrue(onNode(hasSetTextAction()).heldText() == MIXED_TEXT, "the passphrase is unchanged")
    }

    @Test
    fun anUploadKeyKeepsItsDigits() = runComposeUiTest {
        val form = UploadForm(UploadPreset.AWS, UploadDraft(UploadKind.S3, S3Flavor.AWS))
        setContent { MaterialTheme { CloudUploadCard(state.copy(upload = DeviceUploadState(supported = true, form = form)), onAction = {}) } }
        val key = onNodeWithTag("upload-${UploadField.SECRET.wire}")
        key.performTextInput(MIXED_TEXT)
        assertTrue(key.heldText() == MIXED_TEXT, "the key is unchanged")
    }

    private companion object {
        // Invented values.
        const val LATIN_PIN = "730264"
        const val ARABIC_PIN = "٧٣٠٢٦٤"
        const val PERSIAN_PIN = "۷۳۰۲۶۴"
        const val MIXED_TEXT = "invented ٤٢ ۴۲"
    }
}
