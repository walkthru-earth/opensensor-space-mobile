package space.opensensor.history

import androidx.compose.ui.test.ExperimentalTestApi
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistoryWindow
import space.opensensor.uitest.awaitUntil
import space.opensensor.uitest.inLanguage
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** The visible span reads from its first day to its last in both reading directions, so no arrow stands between them. */
@OptIn(ExperimentalTestApi::class)
class SpanLabelTest {
    /** The label and the two days in it, all read in [language]. The month names follow it, so only the word between is fixed. */
    private suspend fun assertSpan(language: String, word: String) = inLanguage(language) {
        var shown = ""
        // 2026-12-20T00:00Z, seven days.
        val window = HistoryWindow(1_797_724_800L, 1_797_724_800L + 7 * 86_400, TimeZone.UTC)
        render {
            setContent { shown = spanLabel(HistoryRange.WEEK, window) }
            awaitUntil { word in shown }
        }
        val first = formatEpoch(1_797_724_800L, TimeZone.UTC, "d MMM")
        val last = formatEpoch(1_797_724_800L + 6 * 86_400, TimeZone.UTC, "d MMM")
        assertEquals("$first $word $last", shown.replace('\u00A0', ' ').replace("\u2068", "").replace("\u2069", ""))
    }

    @Test
    fun aWeekIsNamedByItsFirstAndLastDay() = renderTests {
        assertSpan("en", "to")
        assertSpan("ar", "إلى")
    }
}
