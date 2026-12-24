package space.opensensor.settings

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.semantics.getOrNull
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.SemanticsMatcher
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
}
