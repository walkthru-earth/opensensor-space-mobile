package space.opensensor.device

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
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
import kotlin.test.assertEquals
import kotlin.test.assertFalse

/** The three answers of the question before upload each have their own place in Android's dialog, on a 360 dp phone. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CollectionGapButtonsTest {
    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun buttonsStandApart() {
        for (scale in listOf(1f, 1.5f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            activity.get().setContent { OpenSensorTheme { CollectionGapDialog(CollectionGap.NO_PROVIDER, onFix = {}, onUploadAnyway = {}, onDismiss = {}) } }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            val dialog = checkNotNull(root(checkNotNull(ShadowDialog.getLatestDialog().window).decorView))
            val bounds = dialog.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true).filter { it.config.contains(SemanticsActions.OnClick) }.map { it.boundsInRoot }
            assertEquals(3, bounds.size, "answers at $scale")
            for (a in bounds.indices) for (b in 0 until a) assertFalse(bounds[a].overlaps(bounds[b]), "$b lies over $a at $scale, $bounds")
            activity.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h760dp-xhdpi")
    fun inEnglish() = buttonsStandApart()

    @Test
    @Config(qualifiers = "ar-rEG-w360dp-h760dp-xhdpi")
    fun inArabic() = buttonsStandApart()
}
