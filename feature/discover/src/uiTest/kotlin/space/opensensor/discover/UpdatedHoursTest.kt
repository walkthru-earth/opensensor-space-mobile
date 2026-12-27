package space.opensensor.discover

import androidx.compose.ui.test.ExperimentalTestApi
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** "Updated N h ago" with the real resources, its number and unit held together on a wrap. */
@OptIn(ExperimentalTestApi::class)
class UpdatedHoursTest {
    private fun assertHours(language: String, vararg expected: String) = renderTests {
        inLanguage(language) {
            render {
                var shown = emptyList<String>()
                setContent {
                    val strings = discoverStrings()
                    shown = listOf(1, 2, 3, 23, 100).map { strings.updatedHoursAgo(it) }
                }
                awaitContent()
                assertEquals(expected.toList(), shown)
            }
        }
    }

    @Test
    fun englishKeepsTheAgeTogether() =
        assertHours("en", *listOf(1, 2, 3, 23, 100).map { "Updated $it\u00A0h\u00A0ago" }.toTypedArray())

    @Test
    fun arabicKeepsTheAgeTogether() = assertHours(
        "ar",
        *listOf("1\u00A0ساعة", "2\u00A0ساعتين", "3\u00A0ساعات", "23\u00A0ساعة", "100\u00A0ساعة").map { "حُدّثت قبل\u00A0$it" }.toTypedArray(),
    )
}
