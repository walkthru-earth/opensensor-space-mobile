package space.opensensor.data.archive

import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.flow.map
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.Resolution
import space.opensensor.data.history.TierBucket
import space.opensensor.data.local.database.MetricBucketDao

/** The shared [HistoryTiers] over Room's `metric_bucket`, which [space.opensensor.data.history.HistoryDeriver] keeps in step with the archive. */
class RoomHistoryTiers(private val bucketDao: MetricBucketDao) : HistoryTiers {
    override fun observe(thing: String, metricId: String, tier: Resolution, fromS: Long, toS: Long): Flow<List<TierBucket>> =
        bucketDao.observe(thing, metricId, tier.seconds, fromS, toS).map { rows ->
            rows.map { TierBucket(it.startEpochS, it.rows, it.validRows, it.estimatedRows, it.mean, it.min, it.max, it.sampleIntervalMs) }
        }

    override fun observeDays(thing: String): Flow<DaySpan> =
        combine(
            bucketDao.observeDayCount(thing),
            bucketDao.observeFirstDay(thing),
            bucketDao.observeLastDay(thing),
            bucketDao.observeTooLargeDays(thing),
        ) { n, first, last, tooLarge ->
            DaySpan(n, first, last, tooLarge)
        }.distinctUntilChanged()

    /** The ids of [MetricCatalog.shared] with valid day rows of [thing], read again as the catalog grows. */
    @OptIn(ExperimentalCoroutinesApi::class)
    override fun observeMetricsWithData(thing: String): Flow<Set<String>> = MetricCatalog.shared.union.flatMapLatest { metrics ->
        if (metrics.isEmpty()) {
            flowOf(emptySet())
        } else {
            combine(
                metrics.map { spec ->
                    bucketDao.observeAllDays(spec.id).map { rows -> spec.id.takeIf { rows.any { it.thing == thing && it.validRows > 0 } } }
                },
            ) { ids -> ids.filterNotNull().toSet() }
        }
    }.distinctUntilChanged()
}
