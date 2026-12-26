package space.opensensor.settings

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.geometry.Rect
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.SemanticsNode
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.RuntimeEnvironment
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import org.robolectric.shadows.ShadowDialog
import space.opensensor.designsystem.OpenSensorTheme
import java.time.Duration
import kotlin.test.assertFalse
import kotlin.test.assertTrue

/**
 * Apply, All dates and Cancel each have their own place on a 360 dp phone. Android's date picker dialog
 * lays the content of one button slot on top of each other, which iOS does not, so this runs on Android.
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class OldFilesDatesButtonsTest {
    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun SemanticsNode.label() = config.getOrNull(SemanticsProperties.Text)?.joinToString { it.text }

    private fun buttonsStandApart(labels: List<String>) {
        for (scale in listOf(1f, 1.5f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            activity.get().setContent { OpenSensorTheme { OldFilesDates(null, 20_400L..20_500L, onDismiss = {}, onChoose = {}) } }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            val dialog = checkNotNull(root(checkNotNull(ShadowDialog.getLatestDialog().window).decorView))
            val buttons = dialog.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).filter { it.config.contains(SemanticsActions.OnClick) }
            val bounds: List<Rect> = labels.map { label -> buttons.single { it.label() == label }.boundsInRoot }
            for (a in bounds.indices) {
                assertTrue(bounds[a].width > 0f && bounds[a].height > 0f, "${labels[a]} shows at $scale")
                for (b in 0 until a) assertFalse(bounds[a].overlaps(bounds[b]), "${labels[a]} lies over ${labels[b]} at $scale, $bounds")
            }
            activity.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h760dp-xhdpi")
    fun inEnglish() = buttonsStandApart(listOf("Apply", "All dates", "Cancel"))

    @Test
    @Config(qualifiers = "ar-rEG-w360dp-h760dp-xhdpi")
    fun inArabic() = buttonsStandApart(listOf("تطبيق", "كل التواريخ", "إلغاء"))
}
