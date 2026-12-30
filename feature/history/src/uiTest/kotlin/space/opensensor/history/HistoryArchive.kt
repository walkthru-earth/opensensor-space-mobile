package space.opensensor.history

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.flowOf
import kotlinx.datetime.TimeZone
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistorySeriesReader
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.history.Resolution
import space.opensensor.data.history.ServedTemplates
import space.opensensor.data.history.TierBucket
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.family.air.AirMetrics
import kotlin.time.Clock
import kotlin.time.Instant

/** 2026-12-24T12:00Z, the present of these tests. */
internal const val HISTORY_NOW_S = 1_798_113_600L
private const val DAY_S = 86_400L
private const val DAYS = 10

/** The real History state in [scope], over ten days of one sensor or, with [empty], over nothing. */
internal fun historyOf(scope: CoroutineScope, empty: Boolean = false): HistoryController {
    val index = OneSensor(if (empty) emptyList() else listOf(archived))
    val tiers = if (empty) NoDays else TenDays
    val served = ServedTemplates(catalog = MetricCatalog())
    return HistoryController(
        scope = scope,
        reader = HistorySeriesReader(NoFiles, index, tiers),
        tiers = tiers,
        index = index,
        catalog = served.catalog,
        templates = FileTemplates.over(served),
        currentThing = flowOf(if (empty) null else archived.thing),
        things = flowOf(if (empty) emptyList() else listOf(archived.thing)),
        zone = TimeZone.UTC,
        clock = object : Clock {
            override fun now(): Instant = Instant.fromEpochSeconds(HISTORY_NOW_S)
        },
        tickMs = 3_600_000,
    )
}

private val archived = ArchiveRecord(
    thing = "sensor-1",
    name = "thing=sensor-1/year=2026/month=12/day=24/data_1100.parquet",
    bytes = 15_000,
    crc32 = 1,
    sha256 = "s",
    syncedAtEpochMs = 1,
    sourceDevice = "test",
    indexedAtEpochMs = 1,
    utcRows = 90,
    firstUtcNs = (HISTORY_NOW_S - 3_600) * 1_000_000_000L,
    lastUtcNs = (HISTORY_NOW_S - 2_700) * 1_000_000_000L,
)

private object TenDays : HistoryTiers {
    override fun observe(thing: String, metricId: String, tier: Resolution, fromS: Long, toS: Long): Flow<List<TierBucket>> {
        val first = HISTORY_NOW_S - DAYS * DAY_S
        val starts = (first - first % tier.seconds until HISTORY_NOW_S step tier.seconds.toLong()).filter { it in fromS until toS }
        return flowOf(starts.mapIndexed { i, at -> TierBucket(at, rows = 90, validRows = 90, estimatedRows = 0, mean = 10f + i % 20, min = 5f, max = 40f, sampleIntervalMs = 10_000) })
    }

    override fun observeDays(thing: String): Flow<DaySpan> {
        val today = HISTORY_NOW_S - HISTORY_NOW_S % DAY_S
        return flowOf(DaySpan(DAYS, today - (DAYS - 1) * DAY_S, today))
    }

    override fun observeMetricsWithData(thing: String): Flow<Set<String>> = flowOf(setOf(AirMetrics.PM25.id, AirMetrics.HUMIDITY.id))
}

private object NoDays : HistoryTiers {
    override fun observe(thing: String, metricId: String, tier: Resolution, fromS: Long, toS: Long): Flow<List<TierBucket>> = flowOf(emptyList())
    override fun observeDays(thing: String): Flow<DaySpan> = flowOf(DaySpan())
    override fun observeMetricsWithData(thing: String): Flow<Set<String>> = flowOf(emptySet())
}

private class OneSensor(private val records: List<ArchiveRecord>) : ArchiveIndex {
    override fun observeAll(): Flow<List<ArchiveRecord>> = flowOf(records)
    override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = flowOf(records.filter { it.thing == thing })
    override suspend fun get(key: ArchiveKey): ArchiveRecord? = records.firstOrNull { it.key == key }
    override suspend fun put(record: ArchiveRecord) = error("read only")
    override suspend fun remove(key: ArchiveKey) = error("read only")
    override suspend fun unindexed(limit: Int): List<ArchiveRecord> = emptyList()
    override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> = emptyList()
    override suspend fun indexedForThing(thing: String): List<ArchiveRecord> = records.filter { it.thing == thing }
    override suspend fun things(): List<String> = records.map { it.thing }
}

private object NoFiles : ArchiveStore {
    override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
    override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
    override suspend fun discardPartial(key: ArchiveKey) = error("read only")
    override suspend fun exists(key: ArchiveKey): Boolean = false
    override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader = error("no file is read in this test")
    override suspend fun commit(key: ArchiveKey) = error("read only")
    override suspend fun listFinal(thing: String?): List<ArchiveKey> = emptyList()
}
