package space.opensensor.history

import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toPixelMap
import androidx.compose.ui.test.ExperimentalTestApi
import androidx.compose.ui.test.captureToImage
import androidx.compose.ui.test.onRoot
import androidx.compose.ui.test.v2.runComposeUiTest
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import space.opensensor.data.history.HistoryColumn
import space.opensensor.data.history.HistoryRange
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.uitest.awaitContent
import kotlin.math.ceil
import kotlin.test.Test
import kotlin.test.assertTrue

/** The guideline label stays readable where a bar stands behind it. */
@OptIn(ExperimentalTestApi::class)
class GuideLabelOverBarTest {
    init {
        AirFamily.install()
    }

    @Test
    fun theLabelHasAnOutlineInTheSurfaceColour() = runComposeUiTest {
        var frame: ChartDrawing? = null
        var surface = Color.Unspecified
        setContent {
            CompositionLocalProvider(LocalChartDrawRecorder provides { frame = it }) {
                MaterialTheme {
                    surface = MaterialTheme.colorScheme.surface
                    // One bar as wide as the plot, so nothing but the outline shows the surface behind the label.
                    BandColumnChart(
                        listOf(HistoryColumn(startS = 0, endS = DAY, mean = 60f, max = 60f, coverage = 1f, estimatedShare = 0f)),
                        AirMetrics.PM25, HistoryRange.DAY, 0, DAY, selected = null, onSelect = {},
                        modifier = Modifier.width(320.dp), zone = TimeZone.UTC,
                    )
                }
            }
        }
        awaitContent()
        val drawn = checkNotNull(frame)
        val label = drawn.labels.single { it.kind == LabelKind.GUIDE }.rect
        val bar = drawn.marks.single()
        assertTrue(bar.top < label.top && bar.bottom > label.bottom && bar.left < label.left, "the bar $bar is not behind the label $label")
        val pixels = onRoot().captureToImage().toPixelMap()
        // Clear of the few pixels between the bar and the plot's edge.
        val xs = ceil(label.left).toInt() until (minOf(label.right, bar.right) - 2f).toInt()
        val share = xs.count { x -> (label.top.toInt() until label.bottom.toInt()).any { y -> pixels[x, y] == surface } } / xs.count().toFloat()
        assertTrue(share > 0.8f, "only ${(share * 100).toInt()} % of the label's width shows the outline")
    }

    private companion object {
        const val DAY = 86_400L
    }
}
