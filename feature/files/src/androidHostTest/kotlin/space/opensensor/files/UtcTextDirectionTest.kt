package space.opensensor.files

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import androidx.compose.runtime.CompositionLocalProvider
import androidx.compose.ui.platform.LocalLayoutDirection
import androidx.compose.ui.unit.LayoutDirection
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.text.Bidi
import kotlin.test.assertEquals

/** The order the UTC times of the file details are drawn in, from the Unicode bidirectional algorithm. */
@RunWith(RobolectricTestRunner::class)
@Config(sdk = [36])
class UtcTextDirectionTest {
    private val ns = 1_788_896_710_000_000_000L

    private fun textIn(direction: LayoutDirection): String {
        var text = ""
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent {
            CompositionLocalProvider(LocalLayoutDirection provides direction) { text = utcText(ns) }
        }
        shadowOf(Looper.getMainLooper()).idle()
        return text
    }

    private fun drawnInArabic(text: String): String {
        val bidi = Bidi(text, Bidi.DIRECTION_RIGHT_TO_LEFT)
        val order = Array<Any>(text.length) { it }
        Bidi.reorderVisually(ByteArray(text.length) { bidi.getLevelAt(it).toByte() }, 0, order, 0, text.length)
        return order.map { text[it as Int] }.filterNot { it == '\u2068' || it == '\u2069' }.joinToString("")
    }

    @Test
    fun theDateStandsBeforeTheClockInArabic() = assertEquals("2026-09-08 19:45:10Z", drawnInArabic(textIn(LayoutDirection.Rtl)))

    /** Without the marks, which proves the test sees the fault. */
    @Test
    fun aPlainTimeTurnsAroundInArabic() = assertEquals("19:45:10Z 2026-09-08", drawnInArabic(formatUtcNs(ns)))

    @Test
    fun englishAddsNothing() = assertEquals("2026-09-08 19:45:10Z", textIn(LayoutDirection.Ltr))
}
