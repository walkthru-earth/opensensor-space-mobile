package space.opensensor.device

import androidx.activity.ComponentActivity
import androidx.compose.foundation.layout.Column
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalUriHandler
import androidx.compose.ui.platform.UriHandler
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.ble.TransportKind
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadDraft
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import kotlin.test.assertEquals

/** Each message that a sensor needs newer firmware has the link that says how to update, and no other one has it. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h2400dp-xhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OldFirmwareLinkTest {
    init {
        Metrics.install(emptyList())
    }

    private val thing = "3f2b9c1e-6a7d-4e58-9b1c-2d4f6a8e0c13"
    private val opened = mutableListOf<String>()

    private fun state(publicEndpoint: String?, form: UploadForm? = null, location: Boolean = true) = DeviceConfigUiState(
        DeviceConfigSnapshot(connection = ConnectionState.Ready(247), transport = TransportKind.BLE, info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5", thing = thing)),
        level = DetailLevel.SIMPLE,
        location = DeviceLocationState(supported = location, mobility = ThingMobility.FIXED),
        upload = DeviceUploadState(supported = true, thing = thing, stored = UploadTarget(on = false, complete = false, gen = 0, publicEndpoint = publicEndpoint), form = form),
        stores = StoreChoice(thing, loaded = true),
    )

    /** How many links [content] draws. The first one is tapped. */
    private fun links(content: @Composable () -> Unit): Int {
        val browser = object : UriHandler {
            override fun openUri(uri: String) {
                opened += uri
            }
        }
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().showWithOwnFrames { CompositionLocalProvider(LocalUriHandler provides browser) { OpenSensorTheme { Column { content() } } } }
        settleFrames()
        val found = checkNotNull(composeRoot(activity.get().window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).filter(::isLink)
        found.firstOrNull()?.config?.get(SemanticsActions.OnClick)?.action?.invoke()
        activity.pause().stop().destroy()
        settleFrames()
        return found.size
    }

    private fun isLink(node: SemanticsNode) = node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "How to update on a computer" }

    @Test
    fun aPlaceThatNeedsNewerFirmwareHasTheLink() {
        val hosted = UploadForm(UploadPreset.HOSTED, HostedPlace.PRODUCTION.draft(thing))
        assertEquals(1, links { CloudUploadCard(state(publicEndpoint = null, form = hosted), onAction = {}) })
        assertEquals(listOf(FIRMWARE_UPDATE_GUIDE), opened)
        assertEquals(0, links { CloudUploadCard(state(publicEndpoint = "", form = hosted), onAction = {}) })
    }

    @Test
    fun aValueThatNeedsNewerFirmwareHasTheLink() {
        val own = UploadForm(UploadPreset.CUSTOM, UploadDraft(UploadKind.S3, publicEndpoint = "https://data.example.org"), checked = true)
        assertEquals(1, links { CloudUploadCard(state(publicEndpoint = null, form = own), onAction = {}) })
        assertEquals(0, links { CloudUploadCard(state(publicEndpoint = "", form = own), onAction = {}) })
    }

    @Test
    fun theLocationCardHasTheLink() {
        assertEquals(1, links { DeviceLocationForm(state(publicEndpoint = "", location = false), onAction = {}) })
        assertEquals(0, links { DeviceLocationForm(state(publicEndpoint = ""), onAction = {}) })
    }
}
