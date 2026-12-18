package space.opensensor.data.history

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.mapLatest
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ClockAnchorStore
import space.opensensor.archive.EmptyClockAnchorStore
import space.opensensor.data.history.parquet.ParquetFile

/**
 * A test [HistoryTiers] computed straight from the archive on every index change, the reader's view
 * of what [HistoryDeriver] stores. Each UTC thing-day runs one [DayPass] over its sources and is kept in
 * memory under its [DeriveSignature], so tests can count the days a change decodes again.
 */
class MemoryTiers(
    private val store: ArchiveStore,
    private val index: ArchiveIndex,
    private val clockAnchors: ClockAnchorStore = EmptyClockAnchorStore,
    private val templates: FileTemplates = FileTemplates.SERVED,
) : HistoryTiers {
    private class Day(val signature: String, val buckets: Map<Resolution, Map<String, List<TierBucket>>>)

    private val mutex = Mutex()
    private val cache = HashMap<Pair<String, Long>, Day>()

    /** Days decoded from the archive, one per day whose signature changed. */
    var decodedDays: Int = 0
        private set

    override fun observe(thing: String, metricId: String, tier: Resolution, fromS: Long, toS: Long): Flow<List<TierBucket>> = days(thing).map { days ->
        days.filterKeys { day -> day * DAY_S < toS && (day + 1) * DAY_S > fromS }.values
            .flatMap { it.buckets[tier]?.get(metricId).orEmpty() }
            .filter { it.startEpochS in fromS until toS }
            .sortedBy { it.startEpochS }
    }.distinctUntilChanged()

    override fun observeDays(thing: String): Flow<DaySpan> = days(thing).map { days ->
        val withData = days.filterValues { it.buckets[Resolution.DAY].orEmpty().isNotEmpty() }.keys
        DaySpan(withData.size, withData.minOrNull()?.times(DAY_S), withData.maxOrNull()?.times(DAY_S))
    }.distinctUntilChanged()

    override fun observeMetricsWithData(thing: String): Flow<Set<String>> = days(thing).map { days ->
        days.values.flatMap { day -> day.buckets[Resolution.DAY].orEmpty().filterValues { list -> list.any { it.validRows > 0 } }.keys }.toSet()
    }.distinctUntilChanged()

    @OptIn(ExperimentalCoroutinesApi::class)
    private fun days(thing: String): Flow<Map<Long, Day>> =
        index.observeThing(thing).mapLatest { records -> build(thing, records.filter { it.thing == thing && it.isIndexed }) }

    private suspend fun build(thing: String, own: List<ArchiveRecord>): Map<Long, Day> = mutex.withLock {
        val anchors = TimeEstimate.anchors(own.map { it.info() }, clockAnchors.anchors(thing))
        val out = HashMap<Long, Day>()
        for ((day, files) in ThingDays.sourcesByDay(own) { it }) {
            val sig = DeriveSignature.of(files, templates)
            val cached = cache[thing to day]
            out[day] = if (cached?.signature == sig) cached else decode(thing, day, files, anchors, sig).also { cache[thing to day] = it }
        }
        cache.keys.removeAll { it.first == thing && it.second !in out }
        out
    }

    private fun decode(thing: String, epochDay: Long, files: List<ArchiveRecord>, anchors: Map<String, TimeEstimate.Anchor>, sig: String): Day {
        decodedDays++
        val sources = files.map { src -> DailyParquetSource(src) { ParquetFile.open(store.reader(src.key), src.name) } }
        val pass = DayPass.run(thing, epochDay, sources, sink = null, anchors = anchors, nowEpochS = 0, templates = templates)
        val buckets = pass.buckets.groupBy { it.resolution }.mapValues { (_, list) ->
            val perMetric = HashMap<String, MutableList<TierBucket>>()
            for (b in list) for ((id, t) in b.tierBuckets()) perMetric.getOrPut(id) { ArrayList() } += t
            perMetric
        }
        return Day(sig, buckets)
    }

    private companion object {
        const val DAY_S = 86_400L
    }
}
