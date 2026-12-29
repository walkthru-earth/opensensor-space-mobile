package space.opensensor.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import android.view.View
import android.view.ViewGroup
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.Modifier
import androidx.compose.ui.graphics.Color
import androidx.compose.ui.graphics.toArgb
import androidx.compose.ui.node.RootForTest
import androidx.compose.ui.unit.dp
import kotlinx.datetime.TimeZone
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import org.robolectric.annotation.GraphicsMode
import space.opensensor.data.history.HistoryColumn
import space.opensensor.data.history.HistoryRange
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import java.time.Duration
import kotlin.test.assertTrue

/** The guideline label is filled text on Android, where a text layout keeps the outline of the draw before. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36], qualifiers = "w411dp-h891dp-xxhdpi")
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class GuideLabelAndroidTest {
    init {
        AirFamily.install()
    }

    private fun root(view: View): View? =
        view.takeIf { it is RootForTest } ?: (view as? ViewGroup)?.let { group -> (0 until group.childCount).firstNotNullOfOrNull { root(group.getChildAt(it)) } }

    @Test
    fun theLabelIsNotDrawnAsAnOutlineToo() {
        var frame: ChartDrawing? = null
        var surface = Color.Unspecified
        var ink = Color.Unspecified
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup().get()
        activity.setContent {
            CompositionLocalProvider(LocalChartDrawRecorder provides { frame = it }) {
                MaterialTheme {
                    surface = MaterialTheme.colorScheme.surface
                    ink = MaterialTheme.colorScheme.onSurface
                    BandColumnChart(
                        listOf(HistoryColumn(startS = 0, endS = DAY, mean = 60f, max = 60f, coverage = 1f, estimatedShare = 0f)),
                        AirMetrics.PM25, HistoryRange.DAY, 0, DAY, selected = null, onSelect = {},
                        modifier = Modifier.width(320.dp), zone = TimeZone.UTC,
                    )
                }
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val view = checkNotNull(root(activity.window.decorView))
        val bitmap = Bitmap.createBitmap(view.width, view.height, Bitmap.Config.ARGB_8888)
        view.draw(Canvas(bitmap))
        val label = checkNotNull(frame).labels.single { it.kind == LabelKind.GUIDE }.rect
        val pixels = (label.top.toInt() until label.bottom.toInt()).flatMap { y -> (label.left.toInt() until label.right.toInt()).map { x -> bitmap.getPixel(x, y) } }
        val outline = pixels.count { it == surface.toArgb() }
        val text = pixels.count { it == ink.toArgb() }
        assertTrue(text > 0, "the label is not drawn")
        assertTrue(outline > text, "$text dark and $outline light pixels, the text covers its own outline")
    }

    private companion object {
        const val DAY = 86_400L
    }
}
