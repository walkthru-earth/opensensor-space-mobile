package space.opensensor.device

import android.os.Looper
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.platform.ComposeView
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowChoreographer
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.designsystem.OpenSensorTheme
import java.time.Duration
import kotlin.test.assertEquals

/** A page behind the Cloud upload card says when it is on the screen, and page 11 is followed only then. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "en-rUS-w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class FollowUploadTest {
    @Test
    fun theCardIsShownOnlyWhileThePageIs() {
        Metrics.install(emptyList())
        val told = mutableListOf<Boolean>()
        val state = DeviceConfigUiState(
            DeviceConfigSnapshot(connection = ConnectionState.Ready(247), info = DeviceInfo(proto = 3, schema = "waveshare-sim7670g-telemetry-v5")),
            upload = DeviceUploadState(supported = true),
            uploadPage = UploadPage.STORAGE,
        )
        // Frames come with the time that [settle] lets pass. Else a page with a bar that moves never rests.
        ShadowChoreographer.setPaused(true)
        ShadowChoreographer.setFrameDelay(Duration.ofMillis(16))
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent {
            OpenSensorTheme {
                UploadPageScreen(state, { if (it is DeviceConfigAction.UploadShown) told += it.shown }, onReconnect = {})
            }
        }
        fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        settle()
        assertEquals(listOf(true), told)
        activity.pause().stop()
        settle()
        assertEquals(listOf(true, false), told, "the app left the screen")
        activity.restart().start().resume()
        settle()
        assertEquals(listOf(true, false, true), told)
        (activity.get().findViewById<ViewGroup>(android.R.id.content).getChildAt(0) as ComposeView).disposeComposition()
        assertEquals(listOf(true, false, true, false), told, "the page went away")
        // An activity left open can stop the recompositions of the next test in this JVM.
        activity.pause().stop().destroy()
        settle()
    }
}
