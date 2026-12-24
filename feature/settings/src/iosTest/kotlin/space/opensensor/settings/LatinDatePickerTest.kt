package space.opensensor.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ComposeUiTest
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
import androidx.compose.ui.test.assertIsEnabled
import androidx.compose.ui.test.assertIsNotEnabled
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasContentDescription
import androidx.compose.ui.test.hasSetTextAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.performTextClearance
import androidx.compose.ui.test.performTextInput
import androidx.compose.ui.test.v2.runComposeUiTest
import platform.Foundation.NSArgumentDomain
import platform.Foundation.NSUserDefaults
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The date range picker keeps Latin digits where the region has its own. */
@OptIn(ExperimentalTestApi::class)
class LatinDatePickerTest {
    /** Runs [block] on a phone set to Arabic in Egypt. The argument domain lives in this process only. */
    private fun <T> inEgypt(block: () -> T): T {
        val defaults = NSUserDefaults.standardUserDefaults
        val before = defaults.volatileDomainForName(NSArgumentDomain)
        defaults.removeVolatileDomainForName(NSArgumentDomain)
        defaults.setVolatileDomain(before + mapOf("AppleLanguages" to listOf("ar-EG"), "AppleLocale" to "ar_EG"), NSArgumentDomain)
        try {
            return block()
        } finally {
            defaults.removeVolatileDomainForName(NSArgumentDomain)
            defaults.setVolatileDomain(before, NSArgumentDomain)
        }
    }

    @Test
    fun everyDateInThePickerIsLatinInEgypt() = inEgypt {
        runComposeUiTest {
            setContent { MaterialTheme { OldFilesDates(OldFilesRange(20_446, 20_450), days = null, onDismiss = {}, onPick = {}) } }
            waitForIdle()
            val any = SemanticsMatcher("any node") { true }
            val shown = onAllNodes(any, useUnmergedTree = true).fetchSemanticsNodes().flatMap { node ->
                node.config.getOrNull(SemanticsProperties.Text).orEmpty().map { it.text } + node.config.getOrNull(SemanticsProperties.ContentDescription).orEmpty()
            }
            assertTrue(shown.any { "2025" in it && it.any { c -> c in 'ء'..'ي' } }, "an Arabic month or date shows in $shown")
            assertEquals(emptyList(), shown.filter { text -> text.any { it > '9' && it.isDigit() } })
        }
    }

    @Test
    fun datesTypedInEitherSetAreTheSameDates() = inEgypt {
        for ((start, end) in listOf("٢٤١٢٢٠٢٥" to "٢٥/١٢/٢٠٢٥", "۲۴۱۲۲۰۲۵" to "25122025")) {
            runComposeUiTest {
                val picked = mutableListOf<OldFilesRange?>()
                setContent { MaterialTheme { OldFilesDates(range = null, days = 20_400L..20_500L, onDismiss = {}, onPick = { picked += it }) } }
                typeDates()
                onAllNodes(hasSetTextAction())[0].performTextInput(start)
                onAllNodes(hasSetTextAction())[1].performTextInput(end)
                waitForIdle()
                assertEquals(listOf("24/12/2025", "25/12/2025"), onAllNodes(hasSetTextAction()).fetchSemanticsNodes().map { it.config[SemanticsProperties.EditableText].text })
                apply().performClick()
                assertEquals(listOf<OldFilesRange?>(OldFilesRange(20_446, 20_447)), picked)
            }
        }
    }

    @Test
    fun halfATypedDateCannotBeApplied() = inEgypt {
        runComposeUiTest {
            setContent { MaterialTheme { OldFilesDates(range = null, days = null, onDismiss = {}, onPick = {}) } }
            typeDates()
            apply().assertIsEnabled()
            val start = onAllNodes(hasSetTextAction())[0]
            start.performTextInput("٢٤١٢")
            waitForIdle()
            apply().assertIsNotEnabled()
            start.performTextClearance()
            waitForIdle()
            apply().assertIsEnabled()
        }
    }

    /** Material's pencil opens the typed dates. Its words are Material's own Arabic. */
    private fun ComposeUiTest.typeDates() {
        onNode(hasContentDescription("إدخال", substring = true)).performClick()
        waitForIdle()
    }

    private fun ComposeUiTest.apply() = onNode(hasText("تطبيق") and hasClickAction())
}
