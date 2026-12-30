package space.opensensor.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextInput
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The date range picker keeps Latin digits where the region has its own. */
@OptIn(ExperimentalTestApi::class)
class LatinDatePickerTest {
    @Test
    fun everyDateInThePickerIsLatinInEgypt() = renderTests {
        inLanguage("ar-EG") {
            render {
                setContent { MaterialTheme { OldFilesDates(OldFilesRange(20_446, 20_450), days = null, onDismiss = {}, onChoose = {}) } }
                awaitContent()
                val any = SemanticsMatcher("any node") { true }
                val shown = onAllNodes(any, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
                    node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
                }
                assertTrue(shown.any { "2025" in it && it.any { c -> c in 'ء'..'ي' } }, "an Arabic month or date shows in $shown")
                assertEquals(emptyList(), shown.filter { text -> text.any { it > '9' && it.isDigit() } })
            }
        }
    }

    @Test
    fun datesTypedInEitherSetAreTheSameDates() = renderTests {
        inLanguage("ar-EG") {
            for ((start, end) in listOf("٢٤١٢٢٠٢٥" to "٢٥/١٢/٢٠٢٥", "۲۴۱۲۲۰۲۵" to "25122025")) {
                render {
                    val picked = mutableListOf<OldFilesChoice>()
                    setContent { MaterialTheme { OldFilesDates(range = null, days = 20_400L..20_500L, onDismiss = {}, onChoose = { picked += it }) } }
                    awaitContent()
                    typeDates()
                    onAllNodes(hasSetTextAction())[0].performTextInput(start)
                    onAllNodes(hasSetTextAction())[1].performTextInput(end)
                    awaitContent()
                    assertEquals(listOf("24/12/2025", "25/12/2025"), onAllNodes(hasSetTextAction()).fetchSemanticsNodes().map { it.config[SemanticsProperties.EditableText].text })
                    apply().performClick()
                    assertEquals(listOf<OldFilesChoice>(OldFilesChoice.Days(OldFilesRange(20_446, 20_447))), picked)
                }
            }
        }
    }

    /** Material's pencil opens the typed dates. Its words are Material's own Arabic. */
    private suspend fun ComposeUiTest.typeDates() {
        onNode(hasContentDescription("إدخال", substring = true)).performClick()
        awaitContent()
    }

    private fun ComposeUiTest.apply() = onNode(hasText("تطبيق") and hasClickAction())
}
