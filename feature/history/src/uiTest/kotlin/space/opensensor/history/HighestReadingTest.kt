package space.opensensor.history

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.LocalDate
import kotlinx.datetime.TimeZone
import kotlinx.datetime.UtcOffset
import kotlinx.datetime.asTimeZone
import space.opensensor.data.history.Columns
import space.opensensor.data.history.HistoryPoint
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.data.history.startOfDay
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull
import kotlin.test.assertTrue

/** The highest reading says when it was, and a tap leads there. */
@OptIn(ExperimentalTestApi::class)
class HighestReadingTest {
    init {
        AirFamily.install()
    }

    private fun point(minute: Long, mean: Float, max: Float?) = HistoryPoint(minute * 60, minute * 60 + 60, mean, mean, max, 1f)

    private val points = listOf(point(60, 12f, 14f), point(18 * 60 + 42, 30f, 110f), point(20 * 60, 40f, 41f))

    private fun series(max: Float?) = HistorySeries(AirMetrics.PM25, HistoryRange.DAY, 0, 86_400, points, 3, 3, 27f, max, binned = true)

    @Test
    fun theTimeIsThatOfTheHighestReadingAndNotOfTheHighestAverage() = renderTests {
        var opened: HighestReading? = null
        render {
            setContent { MaterialTheme { Summary(series(110f), UnitFormatter.Metric, stepNamed = false, zone = TimeZone.UTC) { opened = it } } }
            awaitContent()
            onNode(hasText("18:42") and hasClickAction()).performClick()
        }
        assertEquals(points[1].startS, opened?.atS)
    }

    @Test
    fun aHighestReadingThatNoPointHoldsHasNoTime() {
        assertNull(highestReading(series(null)))
        assertNull(highestReading(series(200f)))
    }

    /** A full day is binned into minutes, and the bin of a measure that is no average does not hold its highest reading. */
    @Test
    fun theTimeThatTheReaderKeptWins() {
        assertEquals(HighestReading(4_711, 4_711), highestReading(series(200f).copy(maxAtS = 4_711)))
    }

    /** At 5 hours and 45 minutes ahead of UTC the hour from 18:00 UTC ends at 00:45, so the chart gives its peak to the next day. */
    @Test
    fun theDayIsTheOneThatTheChartGivesThePeakTo() {
        val zone = UtcOffset(hours = 5, minutes = 45).asTimeZone()
        for (hour in listOf(17L, 18L, 19L)) {
            val fromS = startOfDay(LocalDate(2026, 9, 1), zone)
            val at = startOfDay(LocalDate(2026, 9, 10), TimeZone.UTC) + hour * 3_600
            val s = HistorySeries(AirMetrics.PM25, HistoryRange.MONTH, fromS, startOfDay(LocalDate(2026, 10, 1), zone), listOf(HistoryPoint(at, at + 3_600, 10f, 9f, 99f, 1f)), 3, 3, 10f, 99f, binned = false)
            val cell = Columns.rebinLocalDays(s, zone).single { it.max == 99f }
            val top = checkNotNull(highestReading(s))
            assertTrue(top.chartS in cell.startS until cell.endS, "the hour $hour opens another day than the chart shows")
        }
    }
}
