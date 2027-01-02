package space.opensensor.today

import androidx.compose.ui.semantics.SemanticsActions
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.text.TextLayoutResult
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.RobolectricTestRunner
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.designsystem.OpenSensorTheme
import space.opensensor.settings.DetailLevel
import space.opensensor.uitest.Phone
import space.opensensor.uitest.PhonePage
import space.opensensor.uitest.SidePhones
import space.opensensor.uitest.SmallPhones
import space.opensensor.units.UnitFormatter
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** Station of a sensor with no link, on a small phone at normal and at the largest text. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class SmallPhoneTest {
    init {
        installAir()
    }

    private fun page(phone: Phone) = PhonePage(phone) {
        OpenSensorTheme { TodayContent(KitchenFixture.state("""{"p1":8.5,"p":148.2,"p10":181.0,"t":22.5,"rh":45.0,"w":1}""", DetailLevel.SIMPLE), UnitFormatter.Metric, {}, {}) }
    }

    /** The sensor name too, which has to share its bar with the way to connect again. */
    @Test
    fun noTextRunsOverAnEdge() {
        for (phone in SmallPhones + SidePhones) page(phone).use { assertEquals(emptySet(), it.cutTextsOfThePage(), "$phone") }
    }

    /** Seven words in English and six in Arabic, which stood one under the other beside the mood. */
    @Test
    fun theWordsForTheMoodHaveRoom() {
        for (phone in SmallPhones) {
            page(phone).use { page ->
                val start = if (phone.arabic) "مثل غرفة" else "Like a room"
                var lines: Int? = null
                do {
                    lines = page.nodes().firstNotNullOfOrNull { node ->
                        val layouts = mutableListOf<TextLayoutResult>()
                        node.config.getOrNull(SemanticsActions.GetTextLayoutResult)?.action?.invoke(layouts)
                        layouts.firstOrNull()?.takeIf { it.layoutInput.text.startsWith(start) }?.lineCount
                    }
                } while (lines == null && page.scroll(200f))
                assertTrue(checkNotNull(lines) { "$phone does not say it" } <= 3, "$phone breaks the words into $lines lines")
            }
        }
    }
}
