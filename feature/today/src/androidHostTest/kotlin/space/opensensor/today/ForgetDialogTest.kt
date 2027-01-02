package space.opensensor.today

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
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
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Forget says that the sensor itself goes on, and on a small phone with large text every line of it can be read. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ForgetDialogTest {
    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private val SemanticsNode.words: String get() = config.getOrNull(SemanticsProperties.Text).orEmpty().joinToString { it.text }

    private fun settle() = shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))

    private fun saysThatTheSensorGoesOn(says: String) {
        for (scale in listOf(1f, 2f)) {
            RuntimeEnvironment.setFontScale(scale)
            val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
            activity.get().setContent { OpenSensorTheme { TodayDialogs(TodayDialog.Forget, onConfirm = {}, onDismiss = {}, name = "Kitchen", explainSystemBond = true) } }
            settle()
            val dialog = checkNotNull(root(checkNotNull(ShadowDialog.getLatestDialog().window).decorView))
            fun nodes() = dialog.semanticsOwner.getAllSemanticsNodes(mergingEnabled = true)
            val buttons = nodes().filter { it.config.contains(SemanticsActions.OnClick) }
            assertEquals(2, buttons.size, "buttons at $scale")
            assertTrue(buttons.all { it.boundsInRoot.height >= it.size.height - 1 }, "a button is cut at $scale")
            val line = nodes().single { says in it.words }
            val end = buttons.minOf { it.boundsInRoot.top }
            nodes().firstOrNull { it.config.contains(SemanticsActions.ScrollBy) }?.config?.get(SemanticsActions.ScrollBy)?.action?.invoke(0f, 10_000f)
            settle()
            val last = nodes().filter { it.words.isNotBlank() && it.boundsInRoot.top < end && it !in buttons }.maxBy { it.positionInRoot.y }
            assertTrue(line.size.height > 0 && last.positionInRoot.y + last.size.height <= end + 1, "the text ends under the buttons at $scale")
            activity.pause().stop().destroy()
        }
    }

    @Test
    @Config(qualifiers = "en-rUS-w320dp-h568dp-xhdpi")
    fun inEnglish() = saysThatTheSensorGoesOn("it goes on uploading")

    @Test
    @Config(qualifiers = "ar-rEG-w320dp-h568dp-xhdpi")
    fun inArabic() = saysThatTheSensorGoesOn("هيكمل رفع")
}
