package space.opensensor.today

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsOwner
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.ble.ConnectionState
import space.opensensor.data.protocol.DeviceInfo
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import java.time.Duration
import kotlin.test.assertEquals

/** The codes of the device card keep their order on an Arabic page. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "ar-rEG-w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArabicDeviceCardTest {
    /** The test activity has Arabic words but not their direction, which the app sets from its manifest. */
    @Composable
    private fun ArabicPage(content: @Composable () -> Unit) =
        OpenSensorTheme { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content) }

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    /**
     * How often a text with [code] in it stands on the page with marks that keep its order (`UnitDirectionTest`). Such a
     * text reads plain, which hides its layout, and a text without marks shows its layout.
     */
    private fun SemanticsOwner.marked(code: String): Int = getAllSemanticsNodes(mergingEnabled = false).count { node ->
        node.config.getOrNull(SemanticsProperties.Text)?.any { code in it.text } == true && !node.config.contains(SemanticsActions.GetTextLayoutResult)
    }

    @Test
    fun firmwareAndShortCodesKeepTheirOrder() {
        val info = DeviceInfo(fw = "6.47-dev (demo)", boot = "0123456789abcdef0123", dict = "abcdef0123456789")
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            ArabicPage { DeviceInfoCard(name = null, info = info, connection = ConnectionState.Disconnected, transport = null, level = DetailLevel.DEVELOPER) }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val page = checkNotNull(root(activity.window.decorView)).semanticsOwner
        for (code in listOf("6.47-dev (demo)", "0123456789abcdef…", "abcdef012345…")) assertEquals(1, page.marked(code), code)
    }
}
