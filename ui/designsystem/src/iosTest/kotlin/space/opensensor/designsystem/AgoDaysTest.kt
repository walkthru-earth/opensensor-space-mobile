package space.opensensor.designsystem

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import platform.Foundation.NSArgumentDomain
import platform.Foundation.NSUserDefaults
import space.opensensor.strings.rememberAgoFormatter
import kotlin.test.Test
import kotlin.test.assertEquals

/** "N d ago" with the real resources, so each count shows the plural form of its language. */
@OptIn(ExperimentalTestApi::class)
class AgoDaysTest {
    private val counts = listOf(1L, 2, 3, 26, 100)

    private fun days(language: String): List<String> {
        // The argument domain lives in this process only, a stored default would stay on the simulator.
        val defaults = NSUserDefaults.standardUserDefaults
        val before = defaults.volatileDomainForName(NSArgumentDomain)
        defaults.removeVolatileDomainForName(NSArgumentDomain)
        defaults.setVolatileDomain(before + mapOf("AppleLanguages" to listOf(language)), NSArgumentDomain)
        try {
            var shown = emptyList<String>()
            runComposeUiTest {
                setContent {
                    val ago = rememberAgoFormatter()
                    shown = counts.map { ago(it * 86_400_000L) }
                }
                waitForIdle()
            }
            return shown
        } finally {
            defaults.removeVolatileDomainForName(NSArgumentDomain)
            defaults.setVolatileDomain(before, NSArgumentDomain)
        }
    }

    @Test
    fun englishKeepsOneForm() = assertEquals(listOf("1 d ago", "2 d ago", "3 d ago", "26 d ago", "100 d ago"), days("en"))

    @Test
    fun arabicTakesTheFormOfTheCount() = assertEquals(listOf("قبل 1 يوم", "قبل يومين", "قبل 3 أيام", "قبل 26 يومًا", "قبل 100 يوم"), days("ar"))
}
