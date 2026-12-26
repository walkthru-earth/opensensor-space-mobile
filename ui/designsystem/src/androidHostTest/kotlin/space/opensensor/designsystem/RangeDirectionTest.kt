package space.opensensor.designsystem

import android.os.Looper
import androidx.activity.ComponentActivity
import androidx.activity.compose.setContent
import org.junit.Test
import org.junit.runner.RunWith
import org.robolectric.Robolectric
import org.robolectric.RobolectricTestRunner
import org.robolectric.Shadows.shadowOf
import org.robolectric.annotation.Config
import java.text.Bidi
import java.time.Duration
import kotlin.test.assertEquals
import kotlin.test.assertTrue

private val marks = Regex("[\u200E\u200F\u061C\u2066-\u2069]")

/** [text] from left to right as it is drawn in a line of [direction], a constant of [Bidi]. */
internal fun drawn(text: String, direction: Int): String {
    val bidi = Bidi(text, direction)
    val order = Array<Any>(text.length) { it }
    Bidi.reorderVisually(ByteArray(text.length) { bidi.getLevelAt(it).toByte() }, 0, order, 0, text.length)
    return order.joinToString("") { text[it as Int].toString() }.replace('\u00A0', ' ').replace(marks, "")
}

/**
 * The order the ends of a range are drawn in, from the Unicode bidirectional algorithm. An Arabic word before
 * `2026-12-05` turns its parts around, and `05-12-2026` can be read as another day.
 */
@RunWith(RobolectricTestRunner::class)
class RangeDirectionTest {
    /** Every form [rangeText] gets, with the Arabic words of the phone. */
    private val ranges = listOf(
        "2026-12-01" to "2026-12-05",
        "13:00" to "14:00",
        "الثلاثاء 13:00" to "14:00",
        "Tue 13:00" to "14:00",
        "17 أغسطس" to "15 سبتمبر",
        "17 Aug" to "15 Sep",
        "يناير 2026" to "ديسمبر 2026",
        "15 سبتمبر 2026" to "16 سبتمبر 2026",
        "15‏/09‏/2026" to "16‏/09‏/2026",
        "تاريخ البدء" to "تاريخ الانتهاء",
        "11:00:00Z" to "11:14:55Z",
        "0:00:05.120" to "0:15:00.000",
        "3 د 5 ث" to "18 د 0 ث",
        "15 Sep 11:00" to "15 Sep 11:14",
        "15 سبتمبر 11:00" to "15 سبتمبر 11:14",
        "101" to "160",
        "n/a" to "n/a",
    )

    private fun shown(): List<String> {
        var texts = emptyList<String>()
        Robolectric.buildActivity(ComponentActivity::class.java).setup().get().setContent { texts = ranges.map { rangeText(it.first, it.second) } }
        shadowOf(Looper.getMainLooper()).idleFor(Duration.ofMillis(500))
        return texts
    }

    /** Each end reads as it does alone, and the first end comes first in the reading direction. */
    private fun assertEndsReadAsTheyDoAlone(direction: Int, word: String) {
        val texts = shown()
        assertEquals(ranges.size, texts.size)
        val wrong = ranges.zip(texts).mapNotNull { (ends, text) ->
            assertTrue(word in text, text)
            val from = drawn(ends.first, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
            val to = drawn(ends.second, Bidi.DIRECTION_DEFAULT_LEFT_TO_RIGHT)
            val middle = drawn(word, direction)
            val expected = if (direction == Bidi.DIRECTION_RIGHT_TO_LEFT) "$to $middle $from" else "$from $middle $to"
            drawn(text, direction).takeIf { it != expected }?.let { "$it, not $expected" }
        }
        assertEquals(emptyList(), wrong)
    }

    @Test
    @Config(sdk = [36], qualifiers = "ar")
    fun arabicKeepsTheOrderInsideEachEnd() = assertEndsReadAsTheyDoAlone(Bidi.DIRECTION_RIGHT_TO_LEFT, "إلى")

    @Test
    @Config(sdk = [36], qualifiers = "en")
    fun englishKeepsTheOrderInsideEachEnd() = assertEndsReadAsTheyDoAlone(Bidi.DIRECTION_LEFT_TO_RIGHT, "to")
}
