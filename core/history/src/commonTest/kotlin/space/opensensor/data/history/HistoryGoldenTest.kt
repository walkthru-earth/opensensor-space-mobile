package space.opensensor.data.history

import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetWriter
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertNotNull
import kotlin.test.assertTrue

/**
 * #63. The single [DayPass] gives the same tier buckets and the same derived day rows as the two
 * passes it replaced ([LegacyAggregator] and [LegacyDailyParquetBuilder]), on every real device and
 * contract fixture, each synced twice so the de-duplication runs.
 */
class HistoryGoldenTest {
    private val corpus = listOf(
        "device/v1-lz4-2rows-dated.parquet",
        "device/v1-lz4-90rows-dated.parquet",
        "device/v1-none-1row-dated.parquet",
        "device/v1-none-90rows-dated.parquet",
        "device/v2-lz4-1row-dated.parquet",
        "device/v2-lz4-4rows-dated.parquet",
        "device/v3-board-2rg-105rows.parquet",
        "device/v3-board-2rg-180rows.parquet",
        "v3/v3-contract-lz4-anchored.parquet",
        "v3/v3-contract-none-anchored.parquet",
        "v3/v3-hourly-lz4.parquet",
        "v3/v3-hourly-none.parquet",
        "v3/v3-max-groups-lz4.parquet",
        "v3/v3-max-groups-none.parquet",
        "v3/v3-one-lz4.parquet",
        "v3/v3-one-none.parquet",
    )

    /**
     * The 180 row board file with its UTC spread over 36 hours from 06:00 of [epochDay], so it crosses
     * midnight. With [nullBefore] the first rows lose their UTC, a later sync of the same rows.
     */
    private fun respread(epochDay: Long, nullBefore: Int = 0): ByteArray {
        val raw = ParquetFile.wrap(fixtureBytes("parquet/device/v3-board-2rg-180rows.parquet"))
        val values = raw.leaves.map { leaf ->
            val col = raw.readColumn(leaf)
            if (leaf.name != UtcColumns.EVENT_US) {
                col
            } else {
                val step = 36 * 3_600L / col.size
                ColumnValues.Int64(LongArray(col.size) { i -> (epochDay * 86_400L + 6 * 3_600L + i * step) * 1_000_000L }, BooleanArray(col.size) { it >= nullBefore })
            }
        }
        val sink = MemorySink()
        val writer = ParquetWriter(sink, raw.leaves.map { ParquetWriter.Column(it.name, it.type, timestampUtc = it.timestampUtcUnit, fieldId = it.fieldId) }, keyValueMetadata = raw.metadata.keyValueMetadata)
        writer.begin()
        writer.rowGroup(values)
        writer.finish()
        return sink.toByteArray()
    }

    private class Entry(val record: ArchiveRecord, val bytes: ByteArray) {
        fun source() = DailyParquetSource(record) { ParquetFile.wrap(bytes, record.name) }
    }

    /** Every fixture, indexed, by thing. A copy of each file is synced again. */
    private fun archive(): Map<String, List<Entry>> {
        val synthetic = listOf("synthetic/midnight.parquet" to respread(20_000), "synthetic/midnight-later-sync.parquet" to respread(20_000, nullBefore = 70))
        val entries = (corpus.map { it to fixtureBytes("parquet/$it") } + synthetic).mapIndexed { n, (path, bytes) ->
            val file = ParquetFile.wrap(bytes)
            val index = ParquetIndexer.index(file, templates = CoreS3Files)
            val thing = file.metadata.footer?.thingId ?: "golden-thing"
            val record = ArchiveRecord(
                thing, "golden/$n/${path.substringAfterLast('/')}", bytes.size.toLong(), n.toLong(), "sha-$n", 1, "fixture",
                indexedAtEpochMs = 1, rows = index.rows, bootId = index.bootId, utcRows = index.utcRows,
                firstUtcNs = index.firstUtcNs, lastUtcNs = index.lastUtcNs, firstMonoUs = index.firstMonoUs, lastMonoUs = index.lastMonoUs,
                firstSeq = index.firstSeq, lastSeq = index.lastSeq,
            )
            Entry(record, bytes)
        }
        val copies = entries.map { Entry(it.record.copy(name = it.record.name.replace("golden/", "golden-copy/")), it.bytes) }
        return (entries + copies).groupBy { it.record.thing }
    }

    @Test
    fun theSinglePassGivesTheSameTiersAndDailyRowsAsTheTwoPasses() = runTest {
        val things = archive()
        var days = 0
        var rows = 0
        for ((thing, entries) in things) {
            for (day in ThingDays.of(entries.map { it.record })[thing].orEmpty().sorted()) {
                val from = day * ThingDays.DAY_NS
                val dayEntries = entries.filter { it.record.onTimeline(from, from + ThingDays.DAY_NS) }
                // The old tier pipeline read timeline order. Keep its actual order in the oracle.
                val ordered = dayEntries.sortedWith(compareBy(ArchiveRecord.TIMELINE_ORDER) { it.record })
                val now = (day + 2) * 86_400

                val legacy = LegacyAggregator(thing)
                for (e in ordered) ParquetFile.wrap(e.bytes).use { legacy.add(it) }
                val legacyBuckets = legacy.buckets().filter { it.startEpochS >= day * 86_400 && it.startEpochS < (day + 1) * 86_400 }
                val legacySink = MemorySink()
                val legacyDaily = LegacyDailyParquetBuilder.build(thing, day, dayEntries.map { it.source() }, legacySink, now)

                val sink = MemorySink()
                val pass = DayPass.run(thing, day, dayEntries.map { it.source() }, sink, now, templates = CoreS3Files, checks = RowChecks.NONE)
                val means = MEAN_METRICS.map { it.id }.toSet()
                assertEquals(legacyBuckets, pass.buckets.map { b -> b.copy(metrics = b.metrics.filterKeys { it in means }) }, "tiers of $thing day $day")
                assertEquals(emptyList(), pass.failedSources)
                if (legacyDaily == null) {
                    assertEquals(null, pass.daily, "no daily file on $thing day $day")
                    continue
                }
                val daily = assertNotNull(pass.daily)
                assertEquals(legacyDaily.rows, daily.rows)
                assertEquals(legacyDaily.columns, daily.columns)
                assertEquals(legacyDaily.rowGroups, daily.rowGroups)
                assertEquals(legacyDaily.sources, daily.sources)
                assertSameRows(ParquetFile.wrap(legacySink.toByteArray()), ParquetFile.wrap(sink.toByteArray()))
                days++
                rows += daily.rows
            }
        }
        assertTrue(days >= 5, "the corpus covers $days thing-days")
        assertTrue(rows > 500, "the corpus covers $rows rows")
    }

    /**
     * #98. The streaming builder decodes a source only while its hours are written. On every thing-day
     * of the corpus it writes the same bytes, and gives the same tiers and result, as the builder that
     * held every column of the day ([PreStreamingDailyParquetBuilder]).
     */
    @Test
    fun theStreamingBuilderWritesTheSameBytesAsTheOneThatHeldTheWholeDay() = runTest {
        val things = archive()
        var days = 0
        var groups = 0
        for ((thing, entries) in things) {
            for (day in ThingDays.of(entries.map { it.record })[thing].orEmpty().sorted()) {
                val from = day * ThingDays.DAY_NS
                val dayEntries = entries.filter { it.record.onTimeline(from, from + ThingDays.DAY_NS) }
                val now = (day + 2) * 86_400
                val oldSink = MemorySink()
                val old = PreStreamingDailyParquetBuilder.pass(thing, day, dayEntries.map { it.source() }, oldSink, now, Aggregator(thing, templates = CoreS3Files), strict = false)
                val newSink = MemorySink()
                val new = DayPass.run(thing, day, dayEntries.map { it.source() }, newSink, now, templates = CoreS3Files, checks = RowChecks.NONE)
                assertEquals(old.buckets, new.buckets, "tiers of $thing day $day")
                assertEquals(old.rowsRead, new.rowsRead)
                assertEquals(old.failedSources, new.failedSources)
                assertEquals(old.daily?.rows, new.daily?.rows)
                assertEquals(old.daily?.columns, new.daily?.columns)
                assertEquals(old.daily?.rowGroups, new.daily?.rowGroups)
                assertEquals(old.daily?.sources, new.daily?.sources)
                assertContentEquals(oldSink.toByteArray(), newSink.toByteArray(), "daily bytes of $thing day $day")

                val strictOld = MemorySink()
                val strictNew = MemorySink()
                assertEquals(
                    PreStreamingDailyParquetBuilder.build(thing, day, dayEntries.map { it.source() }, strictOld, now),
                    DailyParquetBuilder.build(thing, day, dayEntries.map { it.source() }, strictNew, now, checks = RowChecks.NONE),
                )
                assertContentEquals(strictOld.toByteArray(), strictNew.toByteArray(), "strict daily bytes of $thing day $day")
                if (new.daily != null) days++
                groups += new.daily?.rowGroups ?: 0
            }
        }
        assertTrue(days >= 5, "the corpus covers $days thing-days")
        assertTrue(groups > days, "some days span several hours, $groups row groups")
    }

    @Test
    fun aTiersOnlyPassGivesTheSameTiersWithoutADailyFile() = runTest {
        val things = archive()
        val (thing, entries) = things.entries.first { (_, list) -> list.any { it.record.hasUtc && it.record.rows!! > 100 } }
        val day = ThingDays.of(entries.map { it.record })[thing]!!.first()
        val withDaily = DayPass.run(thing, day, entries.map { it.source() }, MemorySink(), 0, templates = CoreS3Files)
        val tiersOnly = DayPass.run(thing, day, entries.map { it.source() }, null, 0, templates = CoreS3Files)
        assertEquals(withDaily.buckets, tiersOnly.buckets)
        assertEquals(null, tiersOnly.daily)
    }

    private fun assertSameRows(expected: ParquetFile, actual: ParquetFile) {
        assertEquals(expected.numRows, actual.numRows)
        assertEquals(expected.leaves.map { it.name to it.type }, actual.leaves.map { it.name to it.type })
        assertEquals(expected.metadata.keyValueMetadata, actual.metadata.keyValueMetadata)
        for (leaf in expected.leaves) {
            val e = expected.readColumn(leaf)
            val a = actual.readColumn(actual.leaf(leaf.name))
            for (i in 0 until e.size) {
                assertEquals(e.isNull(i), a.isNull(i), "${leaf.name} row $i null")
                if (e.isNull(i)) continue
                when (e) {
                    is ColumnValues.Binary -> assertContentEquals(e.bytes(i), (a as ColumnValues.Binary).bytes(i), "${leaf.name} row $i")
                    is ColumnValues.Float32 -> assertEquals(e.values[i].toRawBits(), (a as ColumnValues.Float32).values[i].toRawBits(), "${leaf.name} row $i")
                    is ColumnValues.Float64 -> assertEquals(e.values[i].toRawBits(), (a as ColumnValues.Float64).values[i].toRawBits(), "${leaf.name} row $i")
                    else -> assertEquals(e.asLong(i), a.asLong(i), "${leaf.name} row $i")
                }
            }
        }
    }
}
