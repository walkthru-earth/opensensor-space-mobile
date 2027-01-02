package space.opensensor.device

import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.ComposeView
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceConfig
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.data.sync.GpsSight
import space.opensensor.designsystem.OpenSensorTheme
import java.time.Duration
import kotlin.test.assertEquals

/** The location form says when it is on the screen, and shows the GPS line of a board with a receiver. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FollowGpsTest {
    private val searching = GpsSight.next(null, DeviceConfig.parse("""{"location":{"gnss_cell":""}}"""), 1_000, null)

    /** The GPS lines the form draws for [state], and what it says of the screen until it goes away. */
    private fun form(state: DeviceConfigUiState): Pair<List<String>, List<Boolean>> {
        Metrics.install(emptyList())
        val told = mutableListOf<Boolean>()
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent { OpenSensorTheme { DeviceLocationForm(state, { if (it is DeviceConfigAction.GpsShown) told += it.shown }) } }
        fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        settle()
        val view = activity.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ComposeView
        val texts = (view.getChildAt(0) as RootForTest).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .flatMap { node -> node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } }
        activity.pause().stop()
        settle()
        activity.restart().start().resume()
        settle()
        view.disposeComposition()
        activity.pause().stop().destroy()
        settle()
        return texts.filter { "GPS" in it } to told
    }

    private fun state(connection: ConnectionState, gps: GpsSight?) =
        DeviceConfigUiState(DeviceConfigSnapshot(connection = connection, info = DeviceInfo(proto = 3)), gps = gps)

    @Test
    fun theLineShowsOnAReadyLinkAndIsFollowedOnlyWhileThePageIsOnTheScreen() {
        assertEquals(listOf("GPS searching") to listOf(true, false, true, false), form(state(ConnectionState.Ready(247), searching)))
        assertEquals(emptyList(), form(state(ConnectionState.Disconnected, searching)).first)
        // Without a receiver there is no line, but the first read that finds one needs the form to say it is there.
        assertEquals(emptyList<String>() to listOf(true, false, true, false), form(state(ConnectionState.Ready(247), null)))
    }
}
