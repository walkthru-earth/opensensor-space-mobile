package space.opensensor.data.archive

import space.opensensor.data.history.Bucket
import space.opensensor.data.history.DerivedDayRecord
import space.opensensor.data.history.DerivedDays
import space.opensensor.data.local.database.DerivedDay
import space.opensensor.data.local.database.DerivedDayDao
import space.opensensor.data.local.database.MetricBucket
import space.opensensor.data.local.database.MetricBucketDao

/** The shared [DerivedDays] over Room's `derived_day` and `metric_bucket`, on both phones. */
class RoomDerivedDays(private val bucketDao: MetricBucketDao, private val dayDao: DerivedDayDao) : DerivedDays {
    override suspend fun things(): List<String> = dayDao.things()

    override suspend fun forThing(thing: String): List<DerivedDayRecord> = dayDao.forThing(thing).map { it.toRecord() }

    override suspend fun get(thing: String, epochDay: Long): DerivedDayRecord? = dayDao.get(thing, epochDay)?.toRecord()

    override suspend fun replace(day: DerivedDayRecord, buckets: List<Bucket>) {
        // The tiers first, so a crash between the two leaves a stale signature and the next pass rebuilds the day.
        bucketDao.replaceDay(day.thing, day.epochDay * SECONDS_PER_DAY, buckets.flatMap { it.toEntities() })
        dayDao.upsert(day.toEntity())
    }

    override suspend fun putRecords(days: List<DerivedDayRecord>) = dayDao.upsertAll(days.map { it.toEntity() })

    override suspend fun replaceSignature(day: DerivedDayRecord, marked: DerivedDayRecord) =
        dayDao.replaceSignature(day.thing, day.epochDay, day.sourceSignature, marked.sourceSignature)

    override suspend fun delete(thing: String, epochDay: Long) {
        bucketDao.replaceDay(thing, epochDay * SECONDS_PER_DAY, emptyList())
        dayDao.delete(thing, epochDay)
    }

    private fun DerivedDay.toRecord() = DerivedDayRecord(thing, epochDay, sourceSignature, sourceFiles, rows, builtAtEpochMs, dailyFile)

    private fun DerivedDayRecord.toEntity() =
        DerivedDay(thing = thing, epochDay = epochDay, sourceSignature = sourceSignature, sourceFiles = sourceFiles, rows = rows, builtAtEpochMs = builtAtEpochMs, dailyFile = dailyFile)

    /** One row per metric that had values in the bucket. */
    private fun Bucket.toEntities(): List<MetricBucket> = metrics.map { (metricId, a) ->
        MetricBucket(
            thing = thing,
            metricId = metricId,
            resolution = resolution.seconds,
            startEpochS = startEpochS,
            rows = rows,
            validRows = a.n,
            estimatedRows = estimatedRows,
            mean = a.mean,
            min = a.min,
            max = a.max,
            sampleIntervalMs = sampleIntervalMs,
        )
    }

    private companion object {
        const val SECONDS_PER_DAY = 86_400L
    }
}
