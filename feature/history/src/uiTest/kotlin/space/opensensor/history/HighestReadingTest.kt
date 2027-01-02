package space.opensensor.history

import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.performClick
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.HistoryPoint
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.HistorySeries
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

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
        var opened: HistoryPoint? = null
        render {
            setContent { MaterialTheme { Summary(series(110f), UnitFormatter.Metric, stepNamed = false, zone = TimeZone.UTC) { opened = it } } }
            awaitContent()
            onNode(hasText("18:42") and hasClickAction()).performClick()
        }
        assertEquals(points[1], opened)
    }

    @Test
    fun aHighestReadingThatNoPointHoldsHasNoTime() {
        assertNull(highestPoint(series(null)))
        assertNull(highestPoint(series(200f)))
    }
}
