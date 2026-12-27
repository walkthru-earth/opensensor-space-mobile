package space.opensensor.designsystem

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.unit.LayoutDirection
import androidx.compose.ui.unit.dp
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Where Android's own text layout puts each part of a code set with [mono] on a page read from right to left. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class CodeDirectionAndroidTest {
    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    private fun layout(text: String): TextLayoutResult {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            MaterialTheme {
                CompositionLocalProvider(LocalLayoutDirection provides LayoutDirection.Rtl) {
                    Text(text, Modifier.width(400.dp), style = MaterialTheme.typography.bodySmall.mono())
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val out = mutableListOf<TextLayoutResult>()
        checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false)
            .forEach { it.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out) }
        return out.single()
    }

    /** The characters in the order they stand on the screen, from the left. */
    private fun TextLayoutResult.drawn(text: String) = text.indices.sortedBy { getBoundingBox(it).left }.map { text[it] }.joinToString("")

    @Test
    fun aCodeKeepsItsOrderAtTheStartOfAnArabicLine() {
        for (code in listOf("12:AB:34:CD:56:EF", "2026-10-12 05:00:00Z", "01 LIST · 07 STATUS", "123-ab/data_1115.parquet", "{\"a\": 1}")) {
            val layout = layout(code)
            assertEquals(code, layout.drawn(code))
            assertTrue(layout.getLineRight(0) >= layout.size.width - 1f, "$code stands at the right, where the page starts")
        }
    }
}
