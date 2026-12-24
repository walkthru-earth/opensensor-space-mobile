package space.opensensor.settings

import androidx.compose.ui.text.AnnotatedString
import kotlin.test.Test
import kotlin.test.assertEquals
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
    fun onlyTwoWholeValidDatesInOrderAreARange() {
        fun read(start: String, end: String, allowed: (Long) -> Boolean = anyDay) = typedDates(egypt, start, end, allowed)
        val day = epochDayOf(2026, 12, 24)!!
        assertEquals(OldFilesRange(day, day), read("24122026", "24122026").range)
        assertEquals(OldFilesRange(day, day + 1), read("24122026", "25122026").range)
        for ((start, end) in listOf("" to "", "2412" to "", "" to "24122026", "24122026" to "", "24122026" to "25", "24" to "24122026")) {
            val half = read(start, end)
            assertNull(half.range, "$start $end")
            assertEquals(listOf(null, null), listOf(half.startProblem, half.endProblem), "$start $end")
        }
    }

    @Test
    fun aProblemIsOnTheFieldThatHasIt() {
        fun problems(start: String, end: String, allowed: (Long) -> Boolean = anyDay) = typedDates(egypt, start, end, allowed).let {
            assertNull(it.range)
            it.startProblem to it.endProblem
        }
        assertEquals(TypedDateProblem.WRONG to null, problems("31022026", "24122026"))
        assertEquals(null to TypedDateProblem.WRONG, problems("24122026", "31022026"))
        assertEquals(TypedDateProblem.WRONG to TypedDateProblem.WRONG, problems("31022026", "31022026"))
        val first = epochDayOf(2026, 12, 24)!!
        assertEquals(TypedDateProblem.NOT_ALLOWED to null, problems("23122026", "24122026") { it >= first })
        assertEquals(null to TypedDateProblem.NOT_ALLOWED, problems("24122026", "26122026") { it <= first })
        assertEquals(null to TypedDateProblem.ORDER, problems("25122026", "24122026"))
    }
}
