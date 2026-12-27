package space.opensensor.designsystem

import androidx.compose.ui.test.ExperimentalTestApi
import space.opensensor.strings.rememberAgoFormatter
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** "N d ago" with the real resources, so each count shows the plural form of its language, held together on a wrap. */
@OptIn(ExperimentalTestApi::class)
class AgoDaysTest {
    private val counts = listOf(1L, 2, 3, 26, 100)

    private fun assertDays(language: String, vararg expected: String) = renderTests {
        inLanguage(language) {
            render {
                var shown = emptyList<String>()
                setContent {
                    val ago = rememberAgoFormatter()
                    shown = counts.map { ago(it * 86_400_000L) }
                }
                awaitContent()
                assertEquals(expected.map { it.replace(' ', '\u00A0') }, shown)
            }
        }
    }

    @Test
    fun englishKeepsOneForm() = assertDays("en", "1 d ago", "2 d ago", "3 d ago", "26 d ago", "100 d ago")

    @Test
    fun arabicTakesTheFormOfTheCount() = assertDays("ar", "قبل 1 يوم", "قبل يومين", "قبل 3 أيام", "قبل 26 يومًا", "قبل 100 يوم")
}
