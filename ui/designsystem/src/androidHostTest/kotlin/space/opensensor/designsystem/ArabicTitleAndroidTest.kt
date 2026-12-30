package space.opensensor.designsystem

import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Typography
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getAllSemanticsNodes
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import androidx.compose.ui.text.TextStyle
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import java.time.Duration
import kotlin.test.assertEquals

/**
 * Android's own text layout of Arabic labels in every style. Android measures a joined Arabic word with
 * tracking narrower than it draws it, and then cuts its end off with room to spare ("My devices").
 */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "ar-w411dp-h2000dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class ArabicTitleAndroidTest {
    private val words = listOf("أجهزتي", "الإعدادات", "السجل", "غير متاح")

    private fun Typography.styles(): Map<String, TextStyle> = mapOf(
        "displayLarge" to displayLarge, "displayMedium" to displayMedium, "displaySmall" to displaySmall,
        "headlineLarge" to headlineLarge, "headlineMedium" to headlineMedium, "headlineSmall" to headlineSmall,
        "titleLarge" to titleLarge, "titleMedium" to titleMedium, "titleSmall" to titleSmall,
        "bodyLarge" to bodyLarge, "bodyMedium" to bodyMedium, "bodySmall" to bodySmall,
        "labelLarge" to labelLarge, "labelMedium" to labelMedium, "labelSmall" to labelSmall,
    )

    private fun root(view: View): RootForTest? =
        view as? RootForTest ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    @Test
    fun anArabicLabelWithRoomIsNeverCutInAnyStyle() {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        for (word in words) {
            var names = emptyList<String>()
            activity.setContent {
                OpenSensorTheme(darkTheme = false, typography = rememberBrandTypography(arabicScript = true), reduceMotion = true) {
                    val styles = MaterialTheme.typography.styles()
                    names = styles.keys.toList()
                    Column { styles.values.forEach { FitText(word, style = it) } }
                }
            }
            shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
            val layouts = checkNotNull(root(activity.window.decorView)).semanticsOwner.getAllSemanticsNodes(mergingEnabled = false).mapNotNull { node ->
                val out = mutableListOf<TextLayoutResult>()
                node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(out)
                out.singleOrNull()
            }
            assertEquals(names.size, layouts.size)
            assertEquals(emptyList(), names.filterIndexed { i, _ -> layouts[i].isLineEllipsized(0) }, "$word is cut in")
        }
    }
}
