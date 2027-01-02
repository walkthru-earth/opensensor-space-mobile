package space.opensensor.history

import android.graphics.Bitmap
import android.graphics.Canvas
import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.foundation.layout.width
import androidx.compose.material3.MaterialTheme
import androidx.compose.ui.Modifier
import androidx.compose.ui.platform.ComposeView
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
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.units.UnitFormatter
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** The share of the day is a sentence, too long for the middle of the ring, so it stands below it and touches no hour. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
@GraphicsMode(GraphicsMode.Mode.NATIVE)
class RingShareTest {
    init {
        AirFamily.install()
    }

    private fun drawn(coverage: Float): Bitmap {
        val activity = Robolectric.buildActivity(ComponentActivity::class.java).setup()
        activity.get().setContent {
            MaterialTheme {
                DayRing(
                    listOf(HistoryColumn(13 * HOUR, 14 * HOUR, 17f, 17f, 1f, 0f)), AirMetrics.PM25, 0, 24 * HOUR,
                    mean = 17f, coverage = coverage, nowS = 14 * HOUR, selected = null, zone = TimeZone.UTC, units = UnitFormatter.Metric,
                    modifier = Modifier.width(300.dp), size = RING.dp, showStep = false,
                )
            }
        }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        val content = activity.get().findViewById<android.view.ViewGroup>(android.R.id.content).getChildAt(0) as ComposeView
        return Bitmap.createBitmap(content.width, content.height, Bitmap.Config.ARGB_8888).also {
            content.draw(Canvas(it))
            content.disposeComposition()
            activity.pause().stop().destroy()
            shadowOf(Looper.getMainLooper()).idle()
        }
    }

    private fun check() {
        val some = drawn(0.62f)
        val other = drawn(0.35f)
        assertEquals(some.height, other.height)
        val changed = (0 until some.height).filter { y -> (0 until some.width).any { x -> some.getPixel(x, y) != other.getPixel(x, y) } }
        assertTrue(changed.isNotEmpty(), "the share is on the screen")
        assertTrue(changed.first() >= RING * 2, "the share starts at ${changed.first() / 2} dp, inside the ring of $RING dp")
    }

    @Test
    @Config(qualifiers = "en-rUS-w360dp-h600dp-xhdpi")
    fun inEnglish() = check()

    @Test
    @Config(qualifiers = "ar-rEG-w320dp-h600dp-xhdpi")
    fun inArabicOnASmallScreen() = check()

    private companion object {
        const val HOUR = 3_600L
        const val RING = 220
    }
}
