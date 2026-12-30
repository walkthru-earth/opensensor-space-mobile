package space.opensensor.data.history

import space.opensensor.archive.ArchiveRecord

/** UTC thing-days, the unit the tiers and the derived daily files are built in. */
object ThingDays {
    const val DAY_NS: Long = 86_400L * 1_000_000_000L

    /** The UTC epoch day of an instant in nanoseconds, rounding down before 1970 too. */
    fun dayOf(ns: Long): Long = ns.floorDiv(DAY_NS)

    /** The first instant of [day], or the end of what a Long holds when the day starts outside it. */
    fun startOf(day: Long): Long = when {
        day <= dayOf(Long.MIN_VALUE) -> Long.MIN_VALUE
        day > dayOf(Long.MAX_VALUE) -> Long.MAX_VALUE
        else -> day * DAY_NS
    }

    /** The days [file] spans when [daysOf] gives only its two ends, null when it gives all of them. */
    fun leftOut(file: ArchiveRecord): Long? {
        if (!file.hasHistoryTime) return null
        val days = dayOf(file.timelineLastNs!!) - dayOf(file.timelineFirstNs!!) + 1
        return days.takeIf { it > MAX_SPAN_DAYS }
    }

    /** Whether more than 24 hours lie between two times, any two that fit a Long. */
    fun moreThanADay(firstNs: Long, lastNs: Long): Boolean = when (dayOf(lastNs) - dayOf(firstNs)) {
        0L -> false
        1L -> lastNs - firstNs > DAY_NS
        else -> true
    }

    /** A longer span is a wrong clock. The longest real file spans 1,790 s, and a board starts a new file when its clock is corrected. */
    const val MAX_SPAN_DAYS = 31

    /**
     * The days a file with rows from [firstNs] to [lastNs] lies in. A span above [MAX_SPAN_DAYS] gives only its two
     * ends, where rows are for sure. A file with one wrong time would stand for each day of centuries otherwise.
     */
    fun daysOf(firstNs: Long, lastNs: Long): Collection<Long> {
        val first = dayOf(firstNs)
        val last = dayOf(lastNs)
        return if (last - first < MAX_SPAN_DAYS) (first..last).toList() else listOf(first, last)
    }

    /**
     * Which thing-days a set of indexed telemetry files touches, by their real UTC. Files not indexed, of another purpose, or without a place on the timeline touch none.
     */
    fun of(records: List<ArchiveRecord>): Map<String, Set<Long>> {
        val out = HashMap<String, MutableSet<Long>>()
        for (f in records) {
            if (!f.isIndexed || !f.isTelemetry) continue
            val first = f.timelineFirstNs ?: continue
            val last = f.timelineLastNs ?: continue
            val days = out.getOrPut(f.thing) { HashSet() }
            days += daysOf(first, last)
        }
        return out
    }

    /**
     * The sources of every day of one thing's [items], from one listing instead of a query per day
     * (#63). An item is in a day exactly when its record is [ArchiveRecord.onTimeline] for that day,
     * since a span `[first, last]` overlaps the day `[d, d + 1)` when `dayOf(first) <= d <= dayOf(last)`. Only a
     * file longer than [MAX_SPAN_DAYS] is left out of the days between its ends.
     * Each day keeps the [ArchiveRecord.TIMELINE_ORDER] of the time query.
     */
    fun <T> sourcesByDay(items: List<T>, record: (T) -> ArchiveRecord): Map<Long, List<T>> {
        val out = HashMap<Long, MutableList<T>>()
        val placed = items.mapNotNull { item -> record(item).let { r -> if (r.isIndexed && r.isTelemetry && r.timelineFirstNs != null && r.timelineLastNs != null) r to item else null } }
        for ((r, item) in placed.sortedWith(compareBy(ArchiveRecord.TIMELINE_ORDER) { it.first })) {
            for (d in daysOf(r.timelineFirstNs!!, r.timelineLastNs!!)) out.getOrPut(d) { ArrayList() } += item
        }
        return out
    }

    /**
     * The derived days of one thing a pass must keep although no indexed source touches them now,
     * because a record of that thing [ArchiveRecord.awaitsIndex] and may still place itself there.
     * A waiting record that kept a timeline span from an earlier index holds the days of that span.
     * One with no span could land on any day, so it holds them all. Without this a pass that runs
     * while an index migration reopens records (Room v11, receipt layout 2) would delete days the
     * backfill is about to fill again (#87).
     * A record of another format ([ArchiveRecord.isOtherFormat]) holds the days of a span it kept too. An
     * older app derived them, and this one could not again. One with no span never had a day. A record whose
     * file is missing ([ArchiveRecord.isFileMissing]) holds the days of its span the same way.
     */
    fun held(records: List<ArchiveRecord>): Held {
        val days = HashSet<Long>()
        for (r in records) {
            if (!r.isTelemetry || (!r.awaitsIndex && !r.isOtherFormat && !r.isFileMissing)) continue
            val first = r.timelineFirstNs
            val last = r.timelineLastNs
            if (first != null && last != null) {
                days += daysOf(first, last)
            } else if (r.awaitsIndex) {
                return Held.ALL
            }
        }
        return if (days.isEmpty()) Held.NONE else Held(false, days)
    }

    /**
     * The one held day rule of both phones. Of the [derived] days of a thing, those no indexed source
     * touches now ([sourced]) but a waiting record [held] keep what was derived for them, on disk and
     * in History, until the record indexes again. A held day that still has sources is rebuilt from
     * them like any other day, so it is not in this set.
     */
    fun kept(derived: Set<Long>, sourced: Set<Long>, held: Held): Set<Long> =
        derived.filterTo(HashSet()) { it !in sourced && it in held }

    /** The days [held] keeps, every day when [all] is true. */
    data class Held(val all: Boolean, val days: Set<Long>) {
        operator fun contains(day: Long): Boolean = all || day in days

        companion object {
            val NONE = Held(false, emptySet())
            val ALL = Held(true, emptySet())
        }
    }
}
