package space.opensensor.debug

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.Composable
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.layout.positionInRoot
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.designsystem.OpenSensorTheme
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** A block of code and a line that scrolls start at the left on an Arabic page, with their indents. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "ar-rEG-w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodeBlockTest {
    /** The test activity has Arabic words but not their direction, which the app sets from its manifest. */
    @Composable
    private fun ArabicPage(content: @Composable () -> Unit) =
        OpenSensorTheme { CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl, content = content) }

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    /** The layout of every text of [content] on an Arabic phone. */
    private fun layouts(content: @Composable () -> Unit): List<TextLayoutResult> {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { ArabicPage { content() } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val out = mutableListOf<TextLayoutResult>()
        checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .forEach { it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out) }
        return out
    }

    private val TextLayoutResult.text get() = layoutInput.text.text

    @Test
    fun aBlockKeepsItsIndents() {
        val json = "{\n    \"wifi\": {\n        \"on\": 1\n    }\n}"
        val layout = layouts { MonoBox(json, maxHeight = 320) }.single { it.text == json }
        val starts = listOf("{", "\"wifi", "\"on").map { layout.getBoundingBox(json.indexOf(it)).left }
        assertEquals(0f, starts[0])
        assertTrue(starts[0] < starts[1] && starts[1] < starts[2], "$starts")
    }

    @Test
    fun aLongLineOpensAtItsStart() {
        val line = "08 GET_CONFIG " + "00 ff ".repeat(60)
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent { ArabicPage { MonoLine(line) } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val text = checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .single { it.config.contains(SemanticsActions.GetTextLayoutResult) }.layoutInfo.coordinates
        assertTrue(text.size.width > activity.window.decorView.width, "the line is longer than the page")
        assertEquals(0f, text.positionInRoot().x, "the page shows the start of the line")
    }
}
