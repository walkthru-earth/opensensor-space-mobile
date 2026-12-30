package space.opensensor.data.history

import space.opensensor.archive.ArchiveRecord
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertTrue

class ThingDaysTest {
    private val day = ThingDays.DAY_NS

    private fun record(thing: String, name: String, utcRows: Long? = 1, first: Long? = null, last: Long? = null, estFirst: Long? = null, estLast: Long? = null, purpose: String? = "telemetry", indexed: Boolean = true) =
        ArchiveRecord(thing, name, 1, 1, "sha", 1, "d", indexedAtEpochMs = if (indexed) 1 else null, purpose = purpose, utcRows = utcRows, firstUtcNs = first, lastUtcNs = last, estFirstUtcNs = estFirst, estLastUtcNs = estLast)

    @Test
    fun `a file touches every UTC day of its span`() {
        val days = ThingDays.of(
            listOf(
                record("a", "one.parquet", first = 20713 * day + 5, last = 20715 * day),
                record("a", "est.parquet", utcRows = 0, estFirst = 20720 * day, estLast = 20720 * day + 1),
                record("b", "early.parquet", first = -1, last = 0),
            ),
        )
        assertEquals(setOf(20713L, 20714L, 20715L, 20720L), days["a"])
        assertEquals(setOf(-1L, 0L), days["b"], "an instant before 1970 belongs to day -1")
    }

    @Test
    fun `a span longer than a clock can be right about touches only its ends`() {
        val limit = ThingDays.MAX_SPAN_DAYS
        assertEquals((0L until limit).toList(), ThingDays.daysOf(0, limit * day - 1).toList())
        assertEquals(listOf(0L, limit.toLong()), ThingDays.daysOf(0, limit * day).toList())
        val ends = ThingDays.daysOf(Long.MIN_VALUE, Long.MAX_VALUE)
        assertEquals(2, ends.size)
        assertEquals(ends.toSet(), ThingDays.sourcesByDay(listOf(record("a", "x", first = Long.MIN_VALUE, last = Long.MAX_VALUE))) { it }.keys)
    }

    @Test
    fun `more than a day is told for any two times`() {
        assertFalse(ThingDays.moreThanADay(day - 1, 2 * day - 1))
        assertTrue(ThingDays.moreThanADay(day - 1, 2 * day))
        assertTrue(ThingDays.moreThanADay(Long.MIN_VALUE, Long.MAX_VALUE))
        assertFalse(ThingDays.moreThanADay(5, 5))
    }

    @Test
    fun `unindexed or untimed or other purposes touch no day`() {
        val days = ThingDays.of(
            listOf(
                record("a", "x.parquet", first = 0, last = 1, indexed = false),
                record("a", "y.parquet", utcRows = 0),
                record("a", "z.parquet", first = 0, last = 1, purpose = "codec-comparison-duplicate-rows"),
            ),
        )
        assertEquals(emptyMap(), days)
    }

    @Test
    fun `sources by day match the time query predicate for every day`() {
        val files = listOf(
            record("a", "late.parquet", first = 20714 * day + 10, last = 20714 * day + 20),
            record("a", "span.parquet", first = 20713 * day + 5, last = 20715 * day),
            record("a", "est.parquet", utcRows = 0, estFirst = 20714 * day - 1, estLast = 20714 * day),
            record("a", "edge.parquet", first = 20716 * day - 1, last = 20716 * day - 1),
            record("a", "untimed.parquet", utcRows = 0),
            record("a", "broken.parquet", first = 20714 * day, last = 20714 * day).copy(indexError = "bad"),
            record("a", "other.parquet", first = 20714 * day, last = 20714 * day, purpose = "codec-comparison-duplicate-rows"),
            record("a", "backwards.parquet", first = 20715 * day + 9, last = 20714 * day),
        )
        val byDay = ThingDays.sourcesByDay(files) { it }
        for (d in 20712L..20717L) {
            val expected = files.filter { it.onTimeline(d * day, (d + 1) * day) }.sortedWith(ArchiveRecord.TIMELINE_ORDER)
            assertEquals(expected.map { it.name }, byDay[d].orEmpty().map { it.name }, "day $d")
        }
        assertEquals(listOf("span.parquet", "est.parquet", "late.parquet"), byDay[20714]!!.map { it.name })
    }

    @Test
    fun `nothing waiting holds no day`() {
        val held = ThingDays.held(listOf(record("a", "x.parquet", first = 0, last = day)))
        assertEquals(ThingDays.Held.NONE, held)
        assertFalse(0L in held)
    }

    @Test
    fun `a waiting record with a span holds the days of that span`() {
        val held = ThingDays.held(listOf(record("a", "x.parquet", utcRows = 0, estFirst = 20713 * day + 5, estLast = 20714 * day, indexed = false)))
        assertFalse(held.all)
        assertEquals(setOf(20713L, 20714L), held.days)
        assertTrue(20714L in held)
        assertFalse(20715L in held)
    }

    @Test
    fun `a waiting record without a span holds every day`() {
        val held = ThingDays.held(listOf(record("a", "x.parquet", utcRows = 0, indexed = false)))
        assertEquals(ThingDays.Held.ALL, held)
        assertTrue(12345L in held)
    }

    @Test
    fun `a record of another format holds only the days it had`() {
        val other = record("a", "x.parquet", first = 20713 * day, last = 20714 * day).copy(indexError = ArchiveRecord.OTHER_FORMAT)
        assertEquals(setOf(20713L, 20714L), ThingDays.held(listOf(other)).days)
        assertEquals(ThingDays.Held.NONE, ThingDays.held(listOf(record("a", "y.parquet", utcRows = 0).copy(indexError = ArchiveRecord.OTHER_FORMAT))))
    }

    @Test
    fun `a record whose file is missing holds only the days it had`() {
        val missing = record("a", "x.parquet", first = 20713 * day, last = 20714 * day).copy(indexError = ArchiveRecord.FILE_MISSING)
        assertEquals(setOf(20713L, 20714L), ThingDays.held(listOf(missing)).days)
        assertEquals(ThingDays.Held.NONE, ThingDays.held(listOf(record("a", "y.parquet", utcRows = 0).copy(indexError = ArchiveRecord.FILE_MISSING))))
    }

    @Test
    fun `failed or other purpose records hold no day`() {
        val held = ThingDays.held(
            listOf(
                record("a", "broken.parquet", utcRows = 0).copy(indexError = "bad"),
                record("a", "other.parquet", utcRows = 0, purpose = "codec-comparison-duplicate-rows", indexed = false),
            ),
        )
        assertEquals(ThingDays.Held.NONE, held)
    }

    @Test
    fun `a held day keeps its derived tiers only while no source touches it`() {
        val held = ThingDays.Held(false, setOf(1L, 2L))
        // Day 1 has no source now and is held, day 2 is held but rebuilt from its sources, day 3 is not held.
        assertEquals(setOf(1L), ThingDays.kept(setOf(1L, 2L, 3L), setOf(2L), held))
        assertEquals(setOf(1L, 3L), ThingDays.kept(setOf(1L, 2L, 3L), setOf(2L), ThingDays.Held.ALL))
        assertEquals(emptySet(), ThingDays.kept(setOf(1L, 2L, 3L), setOf(2L), ThingDays.Held.NONE))
    }
}
