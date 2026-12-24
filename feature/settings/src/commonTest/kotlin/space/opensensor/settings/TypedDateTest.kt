package space.opensensor.settings

import androidx.compose.ui.text.AnnotatedString
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

class TypedDateTest {
    private val egypt = TypedDateFormat.of("d\u200F/M\u200F/y")
    private val anyDay: (Long) -> Boolean = { true }

    @Test
    fun theOrderAndSeparatorComeFromThePhone() {
        assertEquals("dd/MM/yyyy", egypt.pattern)
        assertEquals("MM/dd/yyyy", TypedDateFormat.of("M/d/yy").pattern)
        assertEquals("dd.MM.yyyy", TypedDateFormat.of("dd.MM.yy").pattern)
        assertEquals("yyyy.MM.dd", TypedDateFormat.of("y. M. d.").pattern)
        assertEquals("yyyy-MM-dd", TypedDateFormat.of("").pattern)
    }

    @Test
    fun latinArabicAndPersianDigitsAreTheSameDate() {
        for (typed in listOf("24122026", "٢٤١٢٢٠٢٦", "۲۴۱۲۲۰۲۶", "٢٤/١٢/٢٠٢٦", "24-12-2026 ")) {
            assertEquals("2026-12-24", isoDate(egypt.epochDay(egypt.digitsOf(typed))!!), typed)
        }
        assertEquals("24122026", egypt.typed(epochDayOf(2026, 12, 24)!!))
        assertEquals("12242026", TypedDateFormat.of("M/d/yy").typed(epochDayOf(2026, 12, 24)!!))
    }

    @Test
    fun aDayThatDoesNotExistIsNoDate() {
        for (typed in listOf("31022026", "29022026", "00122026", "24132026", "24002026", "2412")) assertNull(egypt.epochDay(typed), typed)
        assertEquals("2028-02-29", isoDate(egypt.epochDay("29022028")!!))
        for (day in -800_000L..800_000L step 97) assertEquals(day, isoDate(day).takeIf { it[0] != '-' }?.split('-')?.map { it.toInt() }?.let { (y, m, d) -> epochDayOf(y, m, d) } ?: day)
    }

    @Test
    fun separatorsShowBetweenDigitsAndTheCursorFollows() {
        fun shown(typed: String) = egypt.separated.filter(AnnotatedString(typed))
        assertEquals(listOf("", "24", "24/1", "24/12", "24/12/2", "24/12/2026"), listOf("", "24", "241", "2412", "24122", "24122026").map { shown(it).text.text })
        for (typed in listOf("", "2", "24", "241", "2412", "24122", "24122026")) {
            val map = shown(typed).offsetMapping
            for (i in 0..typed.length) assertEquals(i, map.transformedToOriginal(map.originalToTransformed(i)), "$typed at $i")
            for (i in 0..shown(typed).text.length) assertTrue(map.transformedToOriginal(i) in 0..typed.length, "$typed shown at $i")
            assertEquals(shown(typed).text.length, map.originalToTransformed(typed.length))
        }
    }

    @Test
    fun onlyARangeOrNothingIsComplete() {
        fun read(start: String, end: String, allowed: (Long) -> Boolean = anyDay) = typedDates(egypt, start, end, allowed)
        assertTrue(read("", "").complete)
        assertTrue(read("24122026", "").complete)
        assertTrue(read("24122026", "24122026").complete)
        for ((start, end) in listOf("2412" to "", "" to "24122026", "24122026" to "25")) {
            val half = read(start, end)
            assertFalse(half.complete, "$start $end")
            assertNull(half.problem, "$start $end")
            assertNull(half.startDay)
        }
        assertEquals(TypedDateProblem.WRONG, read("31022026", "").problem)
        assertEquals(TypedDateProblem.ORDER, read("25122026", "24122026").problem)
        assertEquals(TypedDateProblem.NOT_ALLOWED, read("24122026", "") { false }.problem)
        assertFalse(read("25122026", "24122026").complete)
    }
}
