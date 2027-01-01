package space.opensensor.device

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.material3.SnackbarHostState
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.cancel
import kotlinx.coroutines.flow.MutableStateFlow
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import space.opensensor.data.history.Metrics
import space.opensensor.data.protocol.S3Flavor
import space.opensensor.data.protocol.S3Target
import space.opensensor.data.protocol.ThingMobility
import space.opensensor.data.protocol.UploadKind
import space.opensensor.data.protocol.UploadTarget
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The screen hands over the dialog it drew. So two fast taps on one button are one yes, also when the first opens the next question. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SecondTapTest {
    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h760dp-xhdpi")
    fun aDoubleTapOnTheConsentDoesNotAnswerTheNotice() {
        Metrics.install(emptyList())
        val source = UploadSource().apply {
            mobility = ThingMobility.MOVING
            receiver = true
            target = UploadTarget(on = false, kind = UploadKind.S3, complete = true, gen = 1, s3 = S3Target(S3Flavor.GENERIC, bucket = "walkthru-earth"), endpoint = UploadPreset.HOST_ENDPOINT, hostName = "", hostUrl = "")
        }
        val scope = CoroutineScope(Dispatchers.Unconfined)
        val controller = DeviceConfigController(scope, source, MutableStateFlow(DetailLevel.DETAILED), templates = MutableStateFlow(emptyList()))
        controller.setUploadOn(true)
        assertTrue(controller.dialog.value is DeviceConfigDialog.UploadConsent)

        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent { OpenSensorTheme { DeviceConfigEffects(controller, SnackbarHostState()) } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val dialog = checkNotNull(root(checkNotNull(ShadowDialog.getLatestDialog().window).decorView))
        val yes = dialog.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            .single { node -> node.config.contains(SemanticsActions.OnClick) && node.config.getOrNull(SemanticsProperties.Text).orEmpty().any { it.text == "Start uploading" } }
        // Both before the screen draws again.
        repeat(2) { yes.config[SemanticsActions.OnClick].action?.invoke() }

        assertEquals(DeviceConfigDialog.PublishTrips(source.target, UploadStart.ON), controller.dialog.value)
        assertTrue(source.sent.isEmpty())
        activity.pause().stop().destroy()
        shadowOf(Looper.getMainLooper()).idle()
        scope.cancel()
    }
}
