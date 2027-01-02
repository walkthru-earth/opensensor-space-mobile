package space.opensensor.device

import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import kotlin.test.assertEquals

/** The settings of the iPhone always say where the link stands, and offer either Reconnect or Disconnect. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SettingsLinkTest {
    private val need = "Connect to change place, Wi-Fi and cloud."
    private val connecting = "Connecting\u2026"

    private fun List<SemanticsNode>.count(text: String) =
        count { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == text } || text in node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty() }

    @Test
    fun thePageSaysWhereTheLinkStands() {
        Metrics.install(emptyList())
        val source = UploadSource()
        fun link(connection: ConnectionState, held: Boolean = false) {
            source.snapshot.value = source.snapshot.value.copy(connection = connection, heldInBackground = held)
        }
        link(ConnectionState.Disconnected)
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.SIMPLE), templates = MutableStateFlow(emptyList()))
        PhonePage(Phone()) {
            OpenSensorTheme { DeviceConfigScreen(controller, LanAccess(granted = true, requestable = true), onBack = {}, onPlatformAction = {}, onDisconnect = {}) }
        }.use { page ->
            fun shows() = page.settle().let { listOf(need, "Reconnect", connecting, "Disconnect").map { page.nodes().count(it) } }
            assertEquals(listOf(1, 1, 0, 0), shows(), "away")
            link(ConnectionState.Connecting)
            assertEquals(listOf(0, 0, 1, 1), shows(), "it connects, and that can be stopped")
            link(ConnectionState.Ready(0))
            assertEquals(listOf(0, 0, 0, 1), shows(), "ready")
            link(ConnectionState.Disconnected, held = true)
            assertEquals(listOf(0, 0, 0, 1), shows(), "another work of this phone holds it")
            link(ConnectionState.Failed("gone"))
            assertEquals(listOf(1, 1, 0, 0), shows(), "failed")
            assertEquals(1, page.nodes().count("Could not connect. Move closer and try again"))
        }
        scope.cancel()
    }
}
