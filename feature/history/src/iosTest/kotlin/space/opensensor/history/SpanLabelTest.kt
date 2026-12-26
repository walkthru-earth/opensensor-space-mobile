package space.opensensor.history

import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.datetime.TimeZone
import platform.Foundation.NSArgumentDomain
import platform.Foundation.NSUserDefaults
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistoryWindow
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals

/** The visible span reads from its first day to its last in both reading directions, so no arrow stands between them. */
@OptIn(ExperimentalTestApi::class)
class SpanLabelTest {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val before = defaults.volatileDomainForName(NSArgumentDomain)

    @AfterTest
    fun tearDown() = defaults.setVolatileDomain(before, NSArgumentDomain)

    private fun label(language: String, range: HistoryRange): String {
        defaults.setVolatileDomain(before + mapOf("AppleLanguages" to listOf(language), "AppleLocale" to language), NSArgumentDomain)
        var shown = ""
        // 2026-12-20T00:00Z, seven days.
        val window = HistoryWindow(1_797_724_800L, 1_797_724_800L + 7 * 86_400, TimeZone.UTC)
        runComposeUiTest {
            setContent { shown = spanLabel(range, window) }
            waitUntil("the words load", 30_000L) { shown.isNotEmpty() && "to|إلى".toRegex().containsMatchIn(shown) }
        }
        return shown.replace('\u00A0', ' ').replace("\u2068", "").replace("\u2069", "")
    }

    @Test
    fun aWeekIsNamedByItsFirstAndLastDay() {
        // The month names follow the phone, so the words between the days are what is compared.
        val first = formatEpoch(1_797_724_800L, TimeZone.UTC, "d MMM")
        val last = formatEpoch(1_797_724_800L + 6 * 86_400, TimeZone.UTC, "d MMM")
        assertEquals("$first to $last", label("en", HistoryRange.WEEK))
        assertEquals("$first إلى $last", label("ar", HistoryRange.WEEK))
    }
}
