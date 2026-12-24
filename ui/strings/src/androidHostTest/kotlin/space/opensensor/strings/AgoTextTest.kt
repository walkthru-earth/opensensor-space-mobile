package space.opensensor.strings

import kotlin.test.Test
import kotlin.test.assertEquals

class AgoTextTest {
    @Test
    fun agoPicksTheLargestWholeUnit() {
        assertEquals(AgoUnit.JUST_NOW to 0L, agoParts(-5))
        assertEquals(AgoUnit.SECONDS to 12L, agoParts(12_400))
        assertEquals(AgoUnit.SECONDS to 59L, agoParts(59_999))
        assertEquals(AgoUnit.MINUTES to 1L, agoParts(60_000))
        assertEquals(AgoUnit.MINUTES to 2L, agoParts(150_000))
        assertEquals(AgoUnit.HOURS to 3L, agoParts(3 * 3_600_000L + 1))
        assertEquals(AgoUnit.DAYS to 2L, agoParts(2 * 86_400_000L))
    }

    @Test
    fun withoutSecondsTheFirstMinuteReadsJustNow() {
        assertEquals(AgoUnit.JUST_NOW to 0L, agoParts(59_999, seconds = false))
        assertEquals(AgoUnit.JUST_NOW to 0L, agoParts(-5 * 60_000L, seconds = false))
        assertEquals(AgoUnit.MINUTES to 1L, agoParts(60_000, seconds = false))
        assertEquals(AgoUnit.MINUTES to 59L, agoParts(60 * 60_000L - 1, seconds = false))
        assertEquals(AgoUnit.HOURS to 23L, agoParts(24 * 60 * 60_000L - 1, seconds = false))
        assertEquals(AgoUnit.DAYS to 3L, agoParts(3 * 24 * 60 * 60_000L + 5, seconds = false))
    }

    /** The Unicode plural rules for Arabic, by the last two digits from three up. */
    @Test
    fun daysTakeTheirArabicForm() {
        val arabic = Catalogues.parse(java.io.File(Catalogues.root, "ui/strings/src/commonMain/composeResources/values-ar/strings.xml"))
        val forms = mapOf(0 to "zero", 1 to "one", 2 to "two", 3 to "few", 11 to "many", 100 to "other")
        fun days(n: Long) = fillCount(arabic.getValue("ago_days/${forms.getValue(pluralSample(n))}"), n)
        assertEquals("قبل 1 يوم", days(1))
        assertEquals("قبل يومين", days(2))
        listOf(3L, 10, 103, 110).forEach { assertEquals("قبل $it أيام", days(it)) }
        listOf(11L, 26, 99, 111, 365).forEach { assertEquals("قبل $it يومًا", days(it)) }
        listOf(100L, 101, 102, 200).forEach { assertEquals("قبل $it يوم", days(it)) }
    }

    @Test
    fun fillCountTakesEitherPlaceholder() {
        assertEquals("12 s ago", fillCount("%1\$d s ago", 12))
        assertEquals("قبل 4 د", fillCount("قبل %1\$d د", 4))
        assertEquals("5 min", fillCount("%1\$s min", 5))
    }
}
