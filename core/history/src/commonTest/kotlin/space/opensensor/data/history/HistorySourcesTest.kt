package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeout
import kotlinx.datetime.TimeZone
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ClockAnchor
import space.opensensor.archive.ClockAnchorStore
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetCodec
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.data.protocol.sha256Hex
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.EpaPm25Correction
import space.opensensor.model.Aggregate
import space.opensensor.model.BundledCatalog
import space.opensensor.model.TemplateKey
import kotlin.test.Test
import kotlin.test.assertFailsWith

/** The shared History sources over a fake archive: index repair, the row reader and the in-memory tiers. */
class HistorySourcesTest {
    init {
        AirFamily.install()
    }

    private val thing = "53315f5f-cb85-4d8d-b623-d56266084189"
    private val dayStart = 1_789_603_200L // 2026-09-17T00:00Z
    private val board = fixtureBytes("parquet/device/v3-board-2rg-105rows.parquet")
    private fun window(range: HistoryRange, toS: Long) = HistoryWindow.endingAt(toS, range, TimeZone.UTC)

    private class Store : ArchiveStore {
        val files = HashMap<ArchiveKey, ByteArray>()
        override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
        override suspend fun discardPartial(key: ArchiveKey) = Unit
        override suspend fun exists(key: ArchiveKey): Boolean = key in files

        /** Runs once, on the first read, while repair holds a snapshot of the record. */
        var onFirstRead: (() -> Unit)? = null

        /** Thrown by every later open, or by every later close, to stand in for a failing file. */
        var openFailure: Throwable? = null
        var closeFailure: Throwable? = null
        override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader {
            onFirstRead?.also { onFirstRead = null }?.invoke()
            openFailure?.let { throw it }
            val bytes = ByteArrayReader(files[key] ?: throw NoSuchElementException(key.name))
            val failure = closeFailure ?: return bytes
            return object : ByteReader by bytes {
                override fun close() = throw failure
            }
        }
        override suspend fun commit(key: ArchiveKey) = Unit
        override suspend fun listFinal(thing: String?): List<ArchiveKey> = files.keys.filter { thing == null || it.thing == thing }
    }

    private class Index : ArchiveIndex {
        val rows = MutableStateFlow<List<ArchiveRecord>>(emptyList())

        /** Runs once, in the step that clears the estimates, after the pass found nothing left to index. */
        var onClear: (() -> Unit)? = null
        override fun observeAll(): Flow<List<ArchiveRecord>> = rows
        override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = rows.map { list -> list.filter { it.thing == thing } }
        override suspend fun get(key: ArchiveKey): ArchiveRecord? = rows.value.firstOrNull { it.key == key }
        override suspend fun put(record: ArchiveRecord) {
            rows.value = rows.value.filterNot { it.key == record.key } + record
        }
        override suspend fun remove(key: ArchiveKey) {
            rows.value = rows.value.filterNot { it.key == key }
        }
        override suspend fun unindexed(limit: Int): List<ArchiveRecord> = rows.value.filter { !it.isIndexed }.take(limit)
        override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> =
            rows.value.filter { it.thing == thing && it.onTimeline(fromNs, toNs) }.sortedWith(ArchiveRecord.TIMELINE_ORDER)
        override suspend fun indexedForThing(thing: String): List<ArchiveRecord> {
            onClear?.also { onClear = null }?.invoke()
            return rows.value.filter { it.thing == thing && it.isIndexed }
        }
        override suspend fun things(): List<String> = rows.value.map { it.thing }.distinct()
    }

    private fun record(name: String, crc: Long = 1, owner: String = thing) =
        ArchiveRecord(thing = owner, name = name, bytes = board.size.toLong(), crc32 = crc, sha256 = "s", syncedAtEpochMs = 1, sourceDevice = "fake")

    private suspend fun archive(vararg names: String): Triple<Store, Index, ArchiveIndexRepair> {
        val store = Store()
        val index = Index()
        for ((i, name) in names.withIndex()) {
            val r = record(name, crc = i.toLong())
            store.files[r.key] = board
            index.put(r)
        }
        val repair = ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files)
        repair.backfillAll()
        return Triple(store, index, repair)
    }

    /** An older app dated a file without UTC from its time since power on. The span goes, the file and its other columns stay. */
    @Test
    fun theEstimatedSpanOfAnOlderAppIsClearedAndTheFileStays() = runTest {
        val name = "thing=$thing/unsynced/boot=e452563e96c72ca057a48924550779b6/raw.parquet"
        val bytes = oldFixtureBytes("parquet/device/v1-none-64rows-unsynced.parquet")
        val store = Store()
        val index = Index()
        val record = record(name)
        store.files[record.key] = bytes.copyOf()
        val repair = ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files)
        val indexed = repair.indexed(record, { ByteArrayReader(bytes) })
        val noon = (dayStart + 12 * 3_600) * 1_000_000_000L
        index.put(indexed.copy(estFirstUtcNs = noon, estLastUtcNs = noon + 1, estAnchorFile = "a"))
        assertEquals("the old span puts the file on a day", setOf(thing), ThingDays.of(index.rows.value).keys)

        assertEquals(1, repair.clearEstimates())
        assertEquals(indexed, index.rows.value.single())
        assertTrue(ThingDays.of(index.rows.value).isEmpty())
        assertEquals(0, repair.clearEstimates())
        assertTrue(store.files.getValue(record.key).contentEquals(bytes))
    }

    @Test
    fun repairIndexesEveryVerifiedFileAndMarksForeignAndMissingOnes() = runTest {
        val own = "thing=$thing/year=2026/month=09/day=17/data_0930.parquet"
        val foreign = "thing=other/year=2026/month=09/day=17/data_0930.parquet"
        val missing = "thing=$thing/year=2026/month=09/day=17/data_1000.parquet"
        val store = Store()
        val index = Index()
        store.files[record(own).key] = board
        store.files[record(foreign).key] = board
        index.put(record(own))
        index.put(record(foreign))
        index.put(record(missing))
        val repair = ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files)

        assertEquals(3, repair.backfill())
        val indexed = index.get(record(own).key)!!
        assertTrue(indexed.isIndexed)
        assertEquals(105L, indexed.rows)
        assertEquals(105L, indexed.utcRows)
        assertTrue(index.get(record(foreign).key)!!.indexError!!.contains("other"))
        assertEquals("file missing from archive", index.get(record(missing).key)!!.indexError)
        // A failed retry of an already failed record writes nothing, so the loop ends.
        assertEquals(0, repair.backfill())
    }

    /** A file the engine saves late in a pass, after its last batch, which only a later pass indexes. */
    private fun putDuringRepair(store: Store, index: Index): ArchiveRecord {
        val late = record("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", crc = 9)
        index.onClear = {
            store.files[late.key] = board
            index.rows.value = index.rows.value + late
        }
        return late
    }

    @Test
    fun aPutDuringARepairPassIsIndexedBeforeItSettles() = runTest {
        val store = Store()
        val index = Index()
        val first = record("thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
        store.files[first.key] = board
        index.put(first)
        val late = putDuringRepair(store, index)
        val repair = ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files)
        repair.backfillUntilSettled()
        assertTrue(index.get(first.key)!!.isIndexed)
        assertTrue(index.get(late.key)!!.isIndexed)
    }

    @Test
    fun repairKeepsAFingerprintTheEngineFilledDuringThePass() = runTest {
        val store = Store()
        val index = Index()
        val old = record("thing=$thing/year=2026/month=09/day=17/data_0930.parquet").copy(sha256 = "")
        store.files[old.key] = board
        index.put(old)
        // The engine fills the fingerprint of an older receipt while repair reads the file.
        store.onFirstRead = { index.rows.value = index.rows.value.map { if (it.key == old.key) it.copy(sha256 = "filled") else it } }
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files).backfillAll()
        val after = index.get(old.key)!!
        assertEquals("filled", after.sha256)
        assertTrue(after.isIndexed)
        assertEquals(105L, after.rows)
    }

    @Test
    fun theWatcherIndexesAPutThatLandsDuringItsPass() = runTest {
        val store = Store()
        val index = Index()
        val repair = ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files)
        backgroundScope.launch { HistoryOrchestrator(repair, index).run {} }
        val late = putDuringRepair(store, index)
        val first = record("thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
        store.files[first.key] = board
        index.put(first)
        val all = withContext(Dispatchers.Default) {
            withTimeout(10_000) { index.rows.first { rows -> rows.size == 2 && rows.all { it.indexedAtEpochMs != null } } }
        }
        assertTrue(all.all { it.isIndexed })
        assertTrue(index.get(late.key)!!.isIndexed)
    }

    @Test
    fun dayViewReadsTheRowsOnce() = runTest {
        val (store, index) = archive(
            "thing=$thing/year=2026/month=09/day=17/data_0930.parquet",
            "thing=$thing/year=2026/month=09/day=17/data_1000.parquet",
        )
        val reader = HistorySeriesReader(store, index, MemoryTiers(store, index), templates = CoreS3Files)
        val day = reader.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first()
        assertFalse(day.binned)
        // The two copies share boot and sequence, so each row counts once.
        assertEquals(105, day.points.size)
        assertEquals(105L, day.validRows)
        assertEquals(27.93f, day.mean!!, 0.01f)
        assertEquals(105f / 8640f, day.coverage, 1e-6f)

        val empty = reader.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window(HistoryRange.DAY, dayStart)).first()
        assertTrue(empty.isEmpty)
    }

    /** Above the cap a minute of a measure that is no average holds its most frequent value, so the time of the highest row is kept apart. */
    @Test
    fun aFullDayKeepsTheTimeOfItsHighestRow() = runTest {
        val n = HistorySeriesReader.RAW_POINT_CAP + 60
        val highest = 3_001
        val template = waveshareTemplate.copy(datastreams = waveshareTemplate.datastreams.map { if (it.name == "pm25_ug_m3") it.copy(aggregate = Aggregate.MODE) else it })
        val metric = Metrics.of(template).first { it.column == "pm25_ug_m3" }
        assertFalse(metric.envelope)
        val out = MemorySink()
        val w = ParquetWriter(
            out,
            listOf(
                ParquetWriter.Column(UtcColumns.EVENT_US, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS),
                ParquetWriter.Column("sensor_status", ParquetType.INT32),
                ParquetWriter.Column("pm25_ug_m3", ParquetType.FLOAT),
            ),
            ParquetCodec.UNCOMPRESSED,
            keyValueMetadata = opensensorFooter(template, thing = thing),
        )
        w.begin()
        w.rowGroup(
            listOf(
                ColumnValues.Int64(LongArray(n) { (dayStart + 10L * it) * 1_000_000L }, null),
                ColumnValues.Int32(IntArray(n) { 4 }, null),
                ColumnValues.Float32(FloatArray(n) { if (it == highest) 2f else 1f }, null),
            ),
        )
        w.finish()
        val bytes = out.toByteArray()
        val name = "thing=$thing/year=2026/month=09/day=17/data_0000.parquet"
        val key = record(name).key
        val store = Store().apply { files[key] = bytes }
        val index = Index()
        index.put(
            record(name).copy(
                bytes = bytes.size.toLong(),
                indexedAtEpochMs = 2,
                rows = n.toLong(),
                utcRows = n.toLong(),
                firstUtcNs = dayStart * 1_000_000_000L,
                lastUtcNs = (dayStart + 10L * (n - 1)) * 1_000_000_000L,
            ),
        )
        val reader = HistorySeriesReader(store, index, MemoryTiers(store, index), templates = { _, _ -> template })
        val day = reader.observe(thing, metric, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first()
        assertTrue(day.binned)
        assertEquals(2f, day.max)
        assertEquals("no minute shows it", 0, day.points.count { it.mean == 2f || it.max == 2f })
        assertEquals(dayStart + 10L * highest, day.maxAtS)
    }

    /** An older app derived the day, and this one cannot read the file. Week, Month and Year read the averages. */
    @Test
    fun aDayWithAveragesAndNoReadableRowSaysSo() = runTest {
        val name = "thing=$thing/year=2026/month=09/day=17/data_0930.parquet"
        val (store, index) = archive(name)
        val derivedBefore = MemoryTiers(store, index, templates = CoreS3Files)
        val now = Index()
        now.put(index.get(record(name).key)!!.copy(indexError = ArchiveRecord.OTHER_FORMAT))
        val reader = HistorySeriesReader(store, now, derivedBefore, templates = CoreS3Files)
        suspend fun day(endS: Long) = reader.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window(HistoryRange.DAY, endS)).first()

        val day = day(dayStart + 86_400)
        assertTrue(day.isEmpty)
        assertTrue(day.averagesOnly)
        assertFalse(day(dayStart).averagesOnly)
        assertFalse(reader.observe(thing, AirMetrics.PM25, HistoryRange.WEEK, window(HistoryRange.WEEK, dayStart + 86_400)).first().isEmpty)
        val read = HistorySeriesReader(store, index, derivedBefore, templates = CoreS3Files).observe(thing, AirMetrics.PM25, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first()
        assertFalse(read.averagesOnly)
    }

    @Test
    fun corrected_pm25_is_read_row_by_row_and_falls_back_to_nothing_without_rh() = runTest {
        // #92. The Day view and the tiers both correct each row, then average.
        val store = Store()
        val index = Index()
        val humid = humidPm25Parquet(thing)
        val r = ArchiveRecord(thing = thing, name = "thing=$thing/year=2026/month=09/day=17/humid.parquet", bytes = humid.size.toLong(), crc32 = 7, sha256 = "s", syncedAtEpochMs = 1, sourceDevice = "fake")
        store.files[r.key] = humid
        index.put(r)
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = FileTemplates.BUNDLED).backfillAll()
        val tiers = MemoryTiers(store, index, templates = FileTemplates.BUNDLED)
        val reader = HistorySeriesReader(store, index, tiers, templates = FileTemplates.BUNDLED)
        val expected = ((EpaPm25Correction.correct(10.0, 50.0)!! + EpaPm25Correction.correct(250.0, 80.0)!!) / 2).toFloat()
        val day = reader.observe(thing, AirMetrics.PM25_CORRECTED, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first()
        assertEquals(2L, day.validRows)
        assertEquals(expected, day.mean!!, 1e-3f)
        val raw = reader.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first()
        assertEquals(4L, raw.validRows)
        assertEquals(60f, raw.mean!!, 1e-3f)
        val week = reader.observe(thing, AirMetrics.PM25_CORRECTED, HistoryRange.WEEK, window(HistoryRange.WEEK, dayStart + 86_400)).first()
        assertEquals(expected, week.mean!!, 1e-3f)
        assertTrue(AirMetrics.PM25_CORRECTED.id in tiers.observeMetricsWithData(thing).first())

        // A CoreS3 file. The board has no humidity sensor, so it has no corrected PM2.5 at all and the cards show raw.
        val (boardStore, boardIndex) = archive("thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
        val boardTiers = MemoryTiers(boardStore, boardIndex, templates = CoreS3Files)
        val none = HistorySeriesReader(boardStore, boardIndex, boardTiers, templates = CoreS3Files)
            .observe(thing, AirMetrics.PM25_CORRECTED, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first()
        assertEquals(0L, none.validRows)
        assertFalse(AirMetrics.PM25_CORRECTED.id in boardTiers.observeMetricsWithData(thing).first())
    }

    @Test
    fun coverageOfAWindowThatContainsNowCountsOnlyElapsedTime() = runTest {
        val (store, index) = archive("thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
        val tiers = MemoryTiers(store, index, templates = CoreS3Files)
        val noon = dayStart + 43_200
        val reader = HistorySeriesReader(store, index, tiers, nowEpochS = { noon }, templates = CoreS3Files)

        // The day ends at midnight, but only the twelve hours before noon could have readings.
        val day = reader.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first()
        assertEquals(105L, day.validRows)
        assertEquals(105f / 4320f, day.coverage, 1e-6f)

        // The hourly Today path and the tier windows use the same denominator.
        val today = reader.observeHourlyDay(thing, AirMetrics.PM25, window(HistoryRange.DAY, dayStart + 86_400)).first()
        assertEquals(today.validRows.toFloat() / 4320f, today.coverage, 1e-6f)
        val week = reader.observe(thing, AirMetrics.PM25, HistoryRange.WEEK, window(HistoryRange.WEEK, dayStart + 86_400)).first()
        assertEquals(week.validRows.toFloat() / ((noon - week.fromS) / 10), week.coverage, 1e-6f)

        // A past window keeps its whole span, and a window not yet started covers nothing.
        val past = HistorySeriesReader(store, index, tiers, nowEpochS = { dayStart + 10 * 86_400 }, templates = CoreS3Files)
        assertEquals(105f / 8640f, past.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first().coverage, 1e-6f)
        val before = HistorySeriesReader(store, index, tiers, nowEpochS = { dayStart - 1 }, templates = CoreS3Files)
        assertEquals(0f, before.observe(thing, AirMetrics.PM25, HistoryRange.DAY, window(HistoryRange.DAY, dayStart + 86_400)).first().coverage)
    }

    @Test
    fun weekViewReadsTheInMemoryTiers() = runTest {
        val (store, index) = archive("thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
        val tiers = MemoryTiers(store, index, templates = CoreS3Files)
        val reader = HistorySeriesReader(store, index, tiers, templates = CoreS3Files)
        val week = reader.observe(thing, AirMetrics.PM25, HistoryRange.WEEK, window(HistoryRange.WEEK, dayStart + 86_400)).first()
        assertEquals(2, week.points.size)
        assertEquals(27.93f, week.mean!!, 0.01f)
        assertTrue(week.points.all { it.min != null && it.max != null })
        assertEquals(15f / 90f, week.points[0].coverage, 1e-6f)
        assertEquals(1f, week.points[1].coverage, 1e-6f)

        assertEquals(DaySpan(1, dayStart, dayStart), tiers.observeDays(thing).first())
        val metrics = tiers.observeMetricsWithData(thing).first()
        assertTrue(AirMetrics.PM25.id in metrics)
        assertTrue(LightMetric.id in metrics)
        assertEquals(DaySpan(), tiers.observeDays("nobody").first())
    }

    @Test
    fun tiersFollowTheIndex() = runTest {
        val store = Store()
        val index = Index()
        val tiers = MemoryTiers(store, index, templates = CoreS3Files)
        assertEquals(0, tiers.observeDays(thing).first().count)
        val name = "thing=$thing/year=2026/month=09/day=17/data_0930.parquet"
        store.files[record(name).key] = board
        index.put(record(name))
        // Not indexed yet, so not on the timeline.
        assertEquals(0, tiers.observeDays(thing).first().count)
        ArchiveIndexRepair(store, index, templates = CoreS3Files).backfillAll()
        assertEquals(1, tiers.observeDays(thing).first().count)
    }

    @Test
    fun signatureIgnoresOrder() {
        val a = record("a", 1)
        val b = record("b", 2)
        assertEquals(DeriveSignature.of(listOf(a, b), FileTemplates.BUNDLED), DeriveSignature.of(listOf(b, a), FileTemplates.BUNDLED))
    }

    /** #304. Both phones keep a day under one signature, the salted SHA-256 Android records in `derived_day`. */
    @Test
    fun bothPhonesSignADayWithTheSharedDeriveVersion() {
        val a = record("a", 1)
        val b = record("b", 2)
        val lines = listOf(a, b).map { DeriveSignature.sourceLine(it, FileTemplates.BUNDLED) }.sorted()
        val text = "derive-v${DeriveSignature.VERSION}\n" + lines.joinToString("") { "$it\n" }
        val expected = space.opensensor.data.protocol.ParquetVerify.sha256Hex(text.encodeToByteArray())
        assertEquals(expected, DeriveSignature.of(listOf(b, a), FileTemplates.BUNDLED))
        assertEquals(expected, DeriveSignature.of(listOf(a, b), FileTemplates.BUNDLED))
        assertEquals(64, expected.length)
    }

    /**
     * Literal hashes, so an app update rebuilds no day of a bundled board unawares. They move with the template
     * digests, as with stac-opensensor v0.2.0, whose files are new. Only the board with a corrected
     * PM2.5 names a family version, the others are signed as before families had one.
     */
    @Test
    fun theBundledBoardsKeepTheirSignatures() {
        val signed = BundledCatalog.templates.associate { t ->
            val file = ArchiveRecord("thing", "a.parquet", 10, 1, "sha", 7, "device", dictionarySha256 = t.dict, templateSha256 = t.key.desc)
            t.id to DeriveSignature.of(listOf(file), FileTemplates.BUNDLED)
        }
        assertEquals(
            mapOf(
                "waveshare-epaper-397-telemetry-v2" to "25094fcabb4e50e81493a4bc9d1e7f109696323a8e801c53335bf8e7f8c7691c",
                "crowpanel-epaper-telemetry-v2" to "d14c42ae6458532b936c5f41bfad90c2a726079c4185a8b8fb9c06ea5804e6dc",
                "cores3-telemetry-v7" to "689876e05f8702d8dcca80bfb3281605a9e9d619dda1c521ebe64e7504ba9e2d",
                "waveshare-sim7670g-telemetry-v8" to "8b37e2a0b672ebdbe6ffea4a31e0df7b992859651aab01aada2704a0323a492e",
            ),
            signed,
        )
    }

    private val unbundledDict = "ab".repeat(32)
    private val unbundledDesc = "cd".repeat(32)
    private val unbundled = coreS3Template.copy(key = TemplateKey(unbundledDict, unbundledDesc))

    @Test
    fun signatureNamesTheTemplateTheFileResolvesToNow() {
        val served = ServedTemplates()
        val templates = FileTemplates.over(served)
        val file = record("a").copy(dictionarySha256 = unbundledDict, templateSha256 = unbundledDesc)
        val before = DeriveSignature.of(listOf(file), templates)
        served.add(coreS3Template.copy(key = TemplateKey("ef".repeat(32), "01".repeat(32))))
        assertEquals("another board's template changes nothing", before, DeriveSignature.of(listOf(file), templates))
        served.add(unbundled)
        assertTrue(before != DeriveSignature.of(listOf(file), templates))
    }

    /**
     * #157. A copy of `v1-none-90rows-dated` with its first PM2.5 page header byte changed, as an SD
     * card can damage it before OPEN computes the CRC. Its footer, timestamps and PMS status still read,
     * so it verifies and indexes, only decoding PM2.5 throws.
     */
    private fun damagedPm25(): ByteArray {
        val bytes = fixtureBytes("parquet/device/v1-none-90rows-dated.parquet").copyOf()
        val chunk = ParquetFile.wrap(bytes).metadata.rowGroups[0].columns.first { it.name == AirMetrics.PM25.column }
        val at = chunk.firstPageOffset.toInt()
        bytes[at] = (bytes[at].toInt() xor 0xFF).toByte()
        return bytes
    }

    private suspend fun archiveOf(vararg files: Pair<String, ByteArray>): Pair<Store, Index> {
        val store = Store()
        val index = Index()
        for ((i, file) in files.withIndex()) {
            val r = ArchiveRecord(thing = thing, name = file.first, bytes = file.second.size.toLong(), crc32 = i.toLong(), sha256 = "s", syncedAtEpochMs = 1, sourceDevice = "fake")
            store.files[r.key] = file.second
            index.put(r)
        }
        ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = CoreS3Files).backfillAll()
        return store to index
    }

    private val sept8 = 1_788_825_600L // 2026-09-08T00:00Z
    private val damagedName = "thing=$thing/year=2026/month=09/day=08/data_1900.parquet"
    private val healthyName = "thing=$thing/year=2026/month=09/day=08/data_1945.parquet"
    private val healthy = fixtureBytes("parquet/device/v1-lz4-90rows-dated.parquet")

    private suspend fun day(store: Store, index: Index, metric: MetricSpec, from: Long = dayStart): HistorySeries =
        HistorySeriesReader(store, index, MemoryTiers(store, index), templates = CoreS3Files).observe(thing, metric, HistoryRange.DAY, window(HistoryRange.DAY, from + 86_400)).first()

    @Test
    fun aDamagedMetricPageSkipsOnlyItsFileAndTheRestStillCharts() = runTest {
        assertFailsWith<Exception> { ParquetFile.wrap(damagedPm25()).readColumn(AirMetrics.PM25.column) }
        val (alone, aloneIndex) = archiveOf(healthyName to healthy)
        val expected = day(alone, aloneIndex, AirMetrics.PM25, sept8)
        assertTrue(expected.validRows > 0)
        assertEquals(0, expected.unreadableSources)

        val (store, index) = archiveOf(damagedName to damagedPm25(), healthyName to healthy)
        assertTrue("the damaged copy still indexes", index.rows.value.all { it.isIndexed })
        val mixed = day(store, index, AirMetrics.PM25, sept8)
        assertEquals("the healthy file charts as if alone", expected.points, mixed.points)
        assertEquals(expected.validRows, mixed.validRows)
        assertEquals("the damaged file is counted, not fatal", 1, mixed.unreadableSources)

        // The damage is in one column only, so another metric of the same file still reads.
        val pm10 = day(store, index, AirMetrics.PM10, sept8)
        assertEquals(0, pm10.unreadableSources)
        assertTrue(pm10.validRows > day(alone, aloneIndex, AirMetrics.PM10, sept8).validRows)
    }

    @Test
    fun aDayWithTooManyRowsIsNotReadForTheChart() = runTest {
        val (store, index) = archive("thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
        index.put(index.observeThing(thing).first().single().copy(rows = DayLimits.MAX_ROWS + 1))
        val refused = day(store, index, AirMetrics.PM25)
        assertTrue(refused.isEmpty)
        assertEquals(1, refused.unreadableSources)
    }

    @Test
    fun aFileThatFailsToCloseLeavesNoRowsBehind() = runTest {
        val (store, index) = archive("thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
        store.closeFailure = IllegalStateException("close failed")
        val failed = day(store, index, AirMetrics.PM25)
        // Every row decoded before close threw, none may chart from a source that did not read through.
        assertEquals(0L, failed.validRows)
        assertTrue(failed.isEmpty)
        assertEquals(1, failed.unreadableSources)

        store.closeFailure = null
        val ok = day(store, index, AirMetrics.PM25)
        assertEquals(105L, ok.validRows)
        assertEquals(0, ok.unreadableSources)
    }

    @Test
    fun cancellationWhileReadingARawFileStillPropagates() = runTest {
        val (store, index) = archive("thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
        val reader = HistorySeriesReader(store, index, MemoryTiers(store, index), templates = CoreS3Files)

        // Read the rows directly, a flow would end a cancelled read quietly and hide which way it went.
        suspend fun read() = reader.fromRows(thing, AirMetrics.PM25, HistoryRange.DAY, dayStart, dayStart + 86_400)
        store.closeFailure = CancellationException("closing")
        assertFailsWith<CancellationException> { read() }
        store.closeFailure = null
        store.openFailure = CancellationException("opening")
        assertFailsWith<CancellationException> { read() }
        store.openFailure = null
        assertEquals(105L, read().validRows)
    }

    @Test
    fun producerThingComesFromTheHivePath() {
        assertEquals("s1", ArchiveIndexRepair.producerThing("thing=s1/year=2026/month=09/day=17/data.parquet"))
        assertEquals("s2", ArchiveIndexRepair.producerThing("thing=s2/unsynced/boot=ab/data.parquet"))
        assertNull(ArchiveIndexRepair.producerThing("benchmarks/x.parquet"))
    }
}
