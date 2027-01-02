package space.opensensor.history

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertIsDisplayed
import androidx.compose.ui.test.onNodeWithText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.data.history.MetricCatalog
import space.opensensor.family.air.AirFamily
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import kotlin.test.Test
import kotlin.test.assertEquals

/** An empty Day chart never says that a day has no readings while Week, Month and Year show its averages. */
@OptIn(ExperimentalTestApi::class)
class EmptyDayTest {
    init {
        AirFamily.install()
    }

    @Test
    fun aDayOfWhichOnlyAveragesAreLeftSaysWhereTheyAre() = renderTests {
        val metric = MetricCatalog.shared.union.value.first()
        for ((averagesOnly, said) in listOf(true to AVERAGES, false to NONE)) {
            val series = HistorySeries(metric, HistoryRange.DAY, 0, 86_400, emptyList(), 0, 0, null, null, binned = false, averagesOnly = averagesOnly)
            render {
                setContent { MaterialTheme { EmptySpan(HistoryUiState(metric = metric, thing = "a", toS = 86_400, series = series)) } }
                awaitContent()
                onNodeWithText(said).assertIsDisplayed()
                onNodeWithText(if (averagesOnly) NONE else AVERAGES).assertDoesNotExist()
            }
        }
    }

    @Test
    fun theDayOfTheLatestReadingsIsAButton() = renderTests {
        val metric = MetricCatalog.shared.union.value.first()
        val day = 86_400L
        val series = HistorySeries(metric, HistoryRange.DAY, 9 * day, 10 * day, emptyList(), 0, 0, null, null, binned = false)
        var taps = 0
        render {
            setContent {
                MaterialTheme { EmptySpan(HistoryUiState(metric = metric, thing = "a", zone = TimeZone.UTC, toS = 10 * day, series = series, days = DaySpan(1, 2 * day, 2 * day)), onLatest = { taps++ }) }
            }
            awaitContent()
            onNodeWithText("Latest readings are from", substring = true).performClick()
        }
        assertEquals(1, taps)
    }

    private companion object {
        const val NONE = "No timed readings in this window."
        const val AVERAGES = "This app cannot show the single readings of this day. Week, Month and Year show its averages."
    }
}
