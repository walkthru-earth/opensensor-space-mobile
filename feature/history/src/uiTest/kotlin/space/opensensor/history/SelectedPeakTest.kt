package space.opensensor.history

import androidx.compose.foundation.layout.Column
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.runtime.getValue
import androidx.compose.runtime.mutableStateOf
import androidx.compose.runtime.setValue
import androidx.compose.ui.Modifier
import androidx.compose.ui.semantics.SemanticsProperties
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.hasText
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.HistoryColumn
import space.opensensor.data.history.HistoryRange
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.uitest.awaitContent
import space.opensensor.uitest.render
import space.opensensor.uitest.renderTests
import space.opensensor.units.UnitFormatter
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The value of an off-scale peak whose label had no room on the chart is read when its column is selected. */
@OptIn(ExperimentalTestApi::class)
class SelectedPeakTest {
    init {
        AirFamily.install()
    }

    @Test
    fun aPeakWithoutALabelIsReadWhenItsColumnIsSelected() = renderTests {
        val slot = 7 * 86_400L / 84
        val week = (0 until 84).map { i ->
            val (mean, max) = when (i) {
                60 -> 200f to 220f
                62 -> 100f to 110f
                63 -> 100f to 100.001f
                else -> 10f to 11f
            }
            HistoryColumn(startS = i * slot, endS = (i + 1) * slot, mean = mean, max = max, coverage = 1f, estimatedShare = 0f)
        }
        val state = HistoryUiState(metric = AirMetrics.PM25, range = HistoryRange.WEEK, zone = TimeZone.UTC)
        render {
            var selected by mutableStateOf(week[62])
            var frame: ChartDrawing? = null
            setContent {
                MaterialTheme {
                    CompositionLocalProvider(LocalChartDrawRecorder provides { frame = it }) {
                        Column(Modifier.width(320.dp)) {
                            BandColumnChart(week, AirMetrics.PM25, HistoryRange.WEEK, 0, 84 * slot, selected, {}, zone = TimeZone.UTC)
                            SelectedColumn(selected, week, state, UnitFormatter.Metric, stepNamed = false)
                        }
                    }
                }
            }
            awaitContent()
            fun read() = onNode(hasText("covered", substring = true)).fetchSemanticsNode().config[SemanticsProperties.Text].joinToString()
            assertEquals(listOf("220"), checkNotNull(frame).labels.filter { it.kind == LabelKind.CAP }.map { it.layout.layoutInput.text.text }, "the lower peak has no label")
            assertTrue("highest reading 110" in read(), read())

            selected = week[63]
            awaitContent()
            assertTrue("100 µg/m³" in read() && "highest" !in read(), "a peak that reads as the value: ${read()}")

            selected = week[5]
            awaitContent()
            assertTrue("highest" !in read(), "a column on the scale near its value: ${read()}")
        }
    }
}
