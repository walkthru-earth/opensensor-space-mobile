package space.opensensor.history

import androidx.compose.foundation.layout.Column
import androidx.compose.material3.MaterialTheme
import androidx.compose.material3.Text
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.assertCountEquals
import androidx.compose.ui.test.hasClickAction
import androidx.compose.ui.test.hasText
import androidx.compose.ui.test.onAllNodesWithContentDescription
import androidx.compose.ui.test.onAllNodesWithText
import androidx.compose.ui.test.onNodeWithContentDescription
import androidx.compose.ui.test.performClick
import androidx.compose.ui.test.v2.runComposeUiTest
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.HistoryColumn
import space.opensensor.data.history.HistoryRange
import space.opensensor.data.history.MetricSpec
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.settings.DetailLevel
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals

/** A soil board on its own published scale reads by that scale, at its own decimals, and never as WHO or PM2.5. */
@OptIn(ExperimentalTestApi::class)
class OtherScaleRenderTest {
    init {
        AirFamily.install()
    }

    private val soil = ScaleFixture.metric()

    private fun hour(index: Int, mean: Float?) = HistoryColumn(index * HOUR, (index + 1) * HOUR, mean, mean, if (mean == null) 0f else 1f, 0f)

    private val day = listOf(hour(0, 0.04f), hour(1, 0.15f), hour(2, 0.55f)) + (3 until 24).map { hour(it, null) }

    @Test
    fun barsReadTheirDecimalsAndStepAtEveryLevel() {
        for (level in DetailLevel.entries) {
            runComposeUiTest {
                setContent { MaterialTheme { BandColumnChart(day, soil, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC, level = level) } }
                onNodeWithContentDescription("00:00, 0.04 m³/m³, Dry").assertExists()
                onNodeWithContentDescription("01:00, 0.15 m³/m³, Moist").assertExists()
                onNodeWithContentDescription("02:00, 0.55 m³/m³, Soaked").assertExists()
                onNodeWithContentDescription("0.55 m³/m³ at 02:00, Soaked", substring = true).assertExists()
            }
        }
    }

    @Test
    fun theLineTheAxisAndTheNoteComeFromTheScale() {
        var frame: ChartDrawing? = null
        runComposeUiTest {
            setContent {
                CompositionLocalProvider(LocalChartDrawRecorder provides { frame = it }) {
                    MaterialTheme {
                        Column {
                            BandColumnChart(day, soil, HistoryRange.DAY, 0, DAY, null, {}, zone = TimeZone.UTC)
                            Text(averagingNote(HistoryRange.DAY, soil))
                        }
                    }
                }
            }
            waitForIdle()
            onAllNodesWithText("WHO", substring = true).assertCountEquals(0)
            onAllNodesWithText("24 hour", substring = true).assertCountEquals(0)
            onAllNodes(hasText("Bars are hourly means. The dashed line is the upper limit of Dry. The scale is made for means over 8 hours.")).assertCountEquals(1)
        }
        val labels = checkNotNull(frame).labels
        assertEquals("Dry, upper limit, 8 hours", labels.single { it.kind == LabelKind.GUIDE }.layout.layoutInput.text.text)
        val y = labels.filter { it.kind == LabelKind.Y }.map { it.layout.layoutInput.text.text }
        assertEquals(y.distinct(), y, "axis labels repeat")
    }

    @Test
    fun theRingAndTheCalendarNameTheStep() = runComposeUiTest {
        val days = listOf(HistoryColumn(0, DAY, 0.15f, 0.2f, 1f, 0f))
        setContent {
            MaterialTheme {
                Column {
                    DayRing(day, soil, 0, DAY, 0.04f, 0.5f, null, null, TimeZone.UTC, UnitFormatter.Metric, showStep = false)
                    CalendarHeatmap(days, soil, 0, 7 * DAY, {}, TimeZone.UTC, showStep = false)
                }
            }
        }
        onNodeWithContentDescription("00:00, 0.04 m³/m³, Dry").assertExists()
        onNodeWithContentDescription("average 0.04 m³/m³, Dry", substring = true, ignoreCase = true).assertExists()
        onNodeWithContentDescription("Thursday 1 January, 0.15 m³/m³, Moist").assertExists()
        onAllNodesWithContentDescription("0.0 m³/m³", substring = true).assertCountEquals(0)
    }

    private fun infoTexts(metrics: List<MetricSpec>, level: DetailLevel, text: String): Int {
        var count = 0
        runComposeUiTest {
            setContent { MaterialTheme { ArchiveCard(HistoryUiState(metric = metrics.first(), availableMetrics = metrics), level) } }
            onAllNodes(hasClickAction())[0].performClick()
            waitForIdle()
            count = onAllNodesWithText(text, substring = true).fetchSemanticsNodes().size
        }
        return count
    }

    @Test
    fun theInfoSheetSpeaksOfPmOnlyForAPmBoard() {
        for (level in listOf(DetailLevel.SIMPLE, DetailLevel.DETAILED)) {
            assertEquals(0, infoTexts(listOf(soil), level, "PM2.5"))
            assertEquals(0, infoTexts(listOf(soil), level, "EPA"))
            assertEquals(1, infoTexts(listOf(AirMetrics.PM25_CORRECTED, soil), level, "PM2.5 and PM10 colours"))
            assertEquals(1, infoTexts(listOf(AirMetrics.PM25_CORRECTED, soil), level, "EPA"))
        }
        assertEquals(1, infoTexts(listOf(soil), DetailLevel.DETAILED, ScaleFixture.SOURCE))
    }

    private companion object {
        const val HOUR = 3_600L
        const val DAY = 24 * HOUR
    }
}
