package space.opensensor.data.archive

import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.async
import kotlinx.coroutines.awaitAll
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.FileIdentity
import space.opensensor.data.history.Bucket
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.DerivedDayRecord
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.MetricAgg
import space.opensensor.data.history.Resolution
import space.opensensor.data.local.database.ArchivedFileDao
import space.opensensor.data.local.database.inMemoryAppDatabase
import space.opensensor.data.local.database.newestTemplates
import space.opensensor.model.BundledCatalog
import space.opensensor.model.DataFileName
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNull
import kotlin.test.assertTrue

/**
 * [RoomArchiveIndex.update], [RoomArchiveIndex.putIfAbsent] and the narrow views on a real in-memory
 * Room database over the bundled SQLite driver, on the Android host and the iOS simulator.
 */
class RoomArchiveIndexTest {
    private val db = inMemoryAppDatabase()
    private val index = RoomArchiveIndex(db.archivedFileDao())

    @AfterTest
    fun close() = db.close()

    @Test
    fun concurrentUpdatesOfOneKeyLoseNoUpdate() = runTest {
        val key = ArchiveKey("11111111-2222-3333-4444-555555555555", "year=2026/month=10/day=01/data.parquet")
        index.put(ArchiveRecord(key.thing, key.name, 0L, 1L, "ab", 5L, "device"))
        val writers = 64

        (1..writers).map { async(Dispatchers.Default) { index.update(key) { it.copy(bytes = it.bytes + 1) } } }.awaitAll()

        assertEquals(writers.toLong(), index.get(key)!!.bytes)
    }

    @Test
    fun putIfAbsentNeverReplacesAnExistingRecord() = runTest {
        val engine = ArchiveRecord("11111111-2222-3333-4444-555555555555", "year=2026/month=10/day=01/data.parquet", 10L, 1L, "ab", 5L, "device")
        index.put(engine)

        assertFalse(index.putIfAbsent(engine.copy(sourceDevice = "adopted", syncedAtEpochMs = 9L)))
        assertTrue(index.putIfAbsent(engine.copy(name = "year=2026/month=10/day=02/data.parquet", sourceDevice = "adopted")))

        assertEquals("device", index.get(engine.key)!!.sourceDevice)
        assertEquals(5L, index.get(engine.key)!!.syncedAtEpochMs)
        assertEquals("adopted", index.get(ArchiveKey(engine.thing, "year=2026/month=10/day=02/data.parquet"))!!.sourceDevice)
    }

    @Test
    fun severalRecordsOfOneThingGoTogether() = runTest {
        val thing = "11111111-2222-3333-4444-555555555555"
        val other = "99999999-8888-7777-6666-555555555555"
        fun record(thing: String, day: Int) = ArchiveRecord(thing, "year=2026/month=10/day=0$day/data.parquet", 10L, 1L, "ab", 5L, "device")
        for (day in 1..3) index.put(record(thing, day))
        index.put(record(other, 1))
        val index = RoomArchiveIndex(object : ArchivedFileDao by db.archivedFileDao() {
            override suspend fun delete(thing: String, name: String) = error("one transaction for all")
        })

        assertEquals(2, index.removeAll(thing, listOf(record(thing, 1).name, record(thing, 2).name, "absent.parquet")))
        assertEquals(setOf(record(thing, 3).key, record(other, 1).key), index.observeAll().first().map { it.key }.toSet())
    }

    @Test
    fun aDayThatWaitsKeepsItsTiersAndItsNames() = runTest {
        val days = RoomDerivedDays(db.metricBucketDao(), db.derivedDayDao())
        val bucket = Bucket("t", Resolution.DAY, 20_713L * 86_400L, 4, 0, mapOf("pm25" to MetricAgg(4, 9f, 1f, 20f, 0)), 0L)
        days.replace(DerivedDayRecord("t", 20_713L, "signature", 2, 4, 1L, "day.parquet"), listOf(bucket))
        assertEquals(emptySet(), days.get("t", 20_713L)!!.waitsFor)

        days.putRecords(days.forThing("t").map { it.keptFor(setOf("b", "a")) })

        assertEquals(setOf("a", "b"), days.get("t", 20_713L)!!.waitsFor)
        assertEquals(1, days.forThing("t").size)

        // The sensor lost one of them. A pass that built the day meanwhile would keep its own signature.
        val kept = days.get("t", 20_713L)!!
        days.replaceSignature(kept.copy(sourceSignature = "other"), kept.keptFor(emptySet()))
        assertEquals(kept, days.get("t", 20_713L))
        days.replaceSignature(kept, kept.keptFor(emptySet()))
        assertEquals(emptySet(), days.get("t", 20_713L)!!.waitsFor)
        assertTrue(days.get("t", 20_713L)!!.isKept)
        assertEquals(1, db.metricBucketDao().observeDayCount("t").first())
    }

    @Test
    fun theTiersCountTheDaysOverTheLimits() = runTest {
        val days = RoomDerivedDays(db.metricBucketDao(), db.derivedDayDao())
        val refused = DerivedDayRecord("t", 20_713L, "signature${DerivedDayRecord.TOO_LARGE}", 2, 4, 1L)
        assertTrue(refused.isTooLarge)
        days.replace(refused, emptyList())
        days.replace(refused.copy(epochDay = 20_714L, sourceSignature = "signature:no-daily-file"), emptyList())
        days.replace(refused.copy(thing = "other"), emptyList())
        assertEquals(DaySpan(tooLarge = 1), RoomHistoryTiers(db.metricBucketDao()).observeDays("t").first())
    }

    @Test
    fun theTemplateMatchInSqlAgreesWithTheSharedRule() = runTest {
        val thing = "11111111-2222-3333-4444-555555555555"
        val dict = "ee".repeat(32)
        val desc = "ff".repeat(32)
        val pinned = ArchiveRecord(thing, "year=2026/month=10/day=01/data.parquet", 10L, 1L, "ab", 5L, "device", indexedAtEpochMs = 9L, dictionarySha256 = dict, templateSha256 = desc)
        val noDesc = pinned.copy(name = "year=2026/month=10/day=02/data.parquet", templateSha256 = null)
        val pending = pinned.copy(name = "year=2026/month=10/day=03/data.parquet", indexedAtEpochMs = null, templateSha256 = "aa".repeat(32))
        val pin = setOf(ArchiveRecord.pin(desc, dict))
        val cases = listOf(
            Triple(setOf(desc), emptySet<String>(), pin),
            Triple(emptySet(), setOf(dict), pin),
            Triple(emptySet(), setOf(dict), emptySet()),
            Triple(setOf("aa".repeat(32)), emptySet(), emptySet()),
            Triple(emptySet(), setOf("dd".repeat(32)), emptySet()),
        )
        for (rows in listOf(listOf(pinned), listOf(noDesc), listOf(pending), listOf(pinned, pending))) {
            rows.forEach { index.put(it) }
            for ((descs, dicts, pins) in cases) {
                val expected = rows.any { it.mayResolveAnew(descs, dicts, pins) }
                assertEquals(expected, index.anyIndexedNames(descs, dicts, pins), "$rows $descs $dicts $pins")
            }
            rows.forEach { index.remove(it.key) }
        }
        index.put(pinned)
        assertFalse(index.anyIndexedNames(emptySet(), setOf(dict), pin), "a file pinned by its desc is left out")
        assertTrue(index.anyIndexedNames(emptySet(), setOf(dict), emptySet()))
    }

    @Test
    fun theNarrowViewsFollowTheTable() = runTest {
        val thing = "11111111-2222-3333-4444-555555555555"
        val pending = ArchiveRecord(thing, "year=2026/month=10/day=01/data.parquet", 10L, 1L, "ab", 5L, "device")
        index.put(pending)
        assertTrue(index.observeNeverIndexed().first())
        assertEquals(emptyMap<String, Long?>(), index.observeLatestTimed().first())

        index.update(pending.key) { it.copy(indexedAtEpochMs = 9L, utcRows = 3L, lastUtcNs = 42L) }

        assertFalse(index.observeNeverIndexed().first())
        assertEquals(mapOf(thing to 42L), index.observeLatestTimed().first())
    }

    @Test
    fun aTimedFileWithNoEndMatchesTheSharedRulesInSql() = runTest {
        val thing = "11111111-2222-3333-4444-555555555555"
        val noEnd = ArchiveRecord(thing, "year=2026/month=10/day=01/data.parquet", 10L, 1L, "ab", 5L, "device", indexedAtEpochMs = 9L, utcRows = 3L, firstUtcNs = 100L)
        index.put(noEnd)

        assertEquals(mapOf<String, Long?>(thing to null), index.observeLatestTimed().first())
        assertEquals(emptyList(), index.timeline(thing, Long.MIN_VALUE, Long.MAX_VALUE))
        assertFalse(noEnd.onTimeline(Long.MIN_VALUE, Long.MAX_VALUE))

        val lowEnd = noEnd.copy(name = "year=2026/month=10/day=02/data.parquet", firstUtcNs = Long.MIN_VALUE, lastUtcNs = Long.MIN_VALUE)
        index.put(lowEnd)
        assertEquals(mapOf<String, Long?>(thing to Long.MIN_VALUE), index.observeLatestTimed().first())
        assertEquals(listOf(lowEnd.name), index.timeline(thing, Long.MIN_VALUE, Long.MIN_VALUE + 1).map { it.name })
    }

    @Test
    fun removeForgetsOnlyThatRecordAndThingsAreDistinct() = runTest {
        val a = ArchiveRecord("thing-a", "year=2026/month=10/day=01/data.parquet", 10L, 1L, "ab", 5L, "device")
        val b = a.copy(name = "year=2026/month=10/day=02/data.parquet")
        val c = a.copy(thing = "thing-b")
        listOf(a, b, c).forEach { index.put(it) }

        index.remove(a.key)

        assertEquals(listOf(b), index.observeThing("thing-a").first())
        assertEquals(setOf("thing-a", "thing-b"), index.things().toSet())
        assertEquals(listOf(b.name, c.name).sorted(), index.observeAll().first().map { it.name }.sorted())
    }

    @Test
    fun theSameFileIsFoundByThingNameAndSha256() = runTest {
        val thing = "11111111-2222-3333-4444-555555555555"
        val sha = "ab".repeat(32)
        val file = ArchiveRecord(thing, "thing=$thing/year=2026/month=10/day=01/data_1000.parquet", 10L, 1L, sha, 5L, "device")
        val alias = file.copy(name = "thing=$thing/year=2026/month=10/day=01/data_1100.parquet")
        val otherThing = file.copy(thing = "99999999-2222-3333-4444-555555555555")
        listOf(file, alias, otherThing, file.copy(name = "x.parquet", sha256 = "cd".repeat(32))).forEach { index.put(it) }

        assertEquals(listOf(file, alias), index.withSha256(thing, sha))
        assertEquals(file, index.sameFile(FileIdentity(thing, "2026-10-01_data_1000", sha)))
        assertNull(index.sameFile(FileIdentity(thing, "2026-10-01_data_1000", "cd".repeat(32))))
        assertNull(index.sameFile(FileIdentity(thing, "2026-10-01_data_1200", sha)))
    }

    @Test
    fun markUploadedNeedsTheSameBytesAndKeepsTheFirstMark() = runTest {
        val thing = "11111111-2222-3333-4444-555555555555"
        val sha = "ab".repeat(32)
        val file = ArchiveRecord(thing, "thing=$thing/year=2026/month=10/day=01/data_1000.parquet", 10L, 1L, sha, 5L, "device")
        index.put(file)

        assertFalse(index.markUploaded(FileIdentity(thing, "2026-10-01_data_1000", "cd".repeat(32)), 7L))
        assertNull(index.get(file.key)!!.uploadedAtEpochMs)
        assertTrue(index.markUploaded(FileIdentity(thing, "2026-10-01_data_1000", sha), 7L))
        assertFalse(index.markUploaded(FileIdentity(thing, "2026-10-01_data_1000", sha), 9L))
        assertEquals(7L, index.get(file.key)!!.uploadedAtEpochMs)

        // The index repair and the indexer write whole records, and the marker rides along.
        index.update(file.key) { it.copy(indexedAtEpochMs = 11L) }
        assertEquals(7L, index.get(file.key)!!.uploadedAtEpochMs)
        assertEquals(1, index.observeThing(thing).first().size)
    }

    @Test
    fun aThingCountsAsUploadedOnlyOnceOneOfItsFilesWentUp() = runTest {
        val thing = "11111111-2222-3333-4444-555555555555"
        val other = "66666666-7777-8888-9999-000000000000"
        val sha = "ab".repeat(32)
        index.put(ArchiveRecord(thing, "thing=$thing/year=2026/month=10/day=01/data_1000.parquet", 10L, 1L, sha, 5L, "device"))
        index.put(ArchiveRecord(other, "thing=$other/year=2026/month=10/day=01/data_1000.parquet", 10L, 1L, sha, 5L, "device"))
        assertEquals(emptySet(), index.observeUploadedThings().first())
        assertTrue(index.markUploaded(FileIdentity(thing, "2026-10-01_data_1000", sha), 7L))
        assertEquals(setOf(thing), index.observeUploadedThings().first())
    }

    /** My devices on Android reads the digests, iOS reads the records. Both must name the same board. */
    @Test
    fun theDeviceListResolvesTheSameTemplateAsTheRecords() = runTest {
        val boards = BundledCatalog.templates
        val (first, second) = boards
        fun file(thing: String, n: Int, dict: String?, desc: String?, lastUtcNs: Long?, syncedAt: Long) =
            ArchiveRecord(thing, "year=2026/month=10/day=01/data_0${n}00.parquet", 10L, 1L, "ab", syncedAt, "device", lastUtcNs = lastUtcNs, dictionarySha256 = dict, templateSha256 = desc)
        // The newest file of "a" names a template this phone does not have yet, so the next one stands.
        index.put(file("a", 1, first.dict, first.key.desc, 100L, 1L))
        index.put(file("a", 2, second.dict, second.key.desc, 200L, 2L))
        index.put(file("a", 3, "cd".repeat(32), "ef".repeat(32), 300L, 3L))
        // No UTC row, so the last sync decides.
        index.put(file("b", 1, first.dict, first.key.desc, null, 9L))
        index.put(file("b", 2, second.dict, second.key.desc, null, 5L))
        index.put(file("c", 1, "cd".repeat(32), "ef".repeat(32), 300L, 3L))
        index.put(file("d", 1, null, null, 300L, 3L))
        val templates = FileTemplates.BUNDLED
        val out = db.archivedFileDao().observeThingTemplateKeys().first().newestTemplates(templates)
        assertEquals(mapOf("a" to second.id, "b" to first.id), out.mapValues { it.value.id })
        for (thing in listOf("a", "b", "c", "d")) assertEquals(templates.newestOf(index.observeThing(thing).first()), out[thing], thing)
    }

    /** The table keys a row by the full Hive path, so one slot name of two days is two rows. */
    @Test
    fun oneSlotNameOfTwoDaysIsTwoRows() = runTest {
        val first = slotRecord("day=24/data_1300", "bb")
        val next = slotRecord("day=25/data_1300", "cc")
        for (record in listOf(first, next)) assertTrue(index.putIfAbsent(record), record.name)

        assertEquals(listOf(first, next), index.observeThing(first.thing).first())
        assertTrue(index.markUploaded(next.identity!!, 7L))
        assertEquals(listOf(null, 7L), index.observeThing(first.thing).first().map { it.uploadedAtEpochMs })
        assertEquals(first, index.sameFile(first.identity!!))
    }

    /** Every read of many rows leaves an ignored file out, and its row stays (`DataFileName.isIgnored`). */
    @Test
    fun aDataFileWithoutASlotNameIsNeverReadAndNeverDeleted() = runTest {
        val old = slotRecord("day=24/data_1300_0f3a9c2e5b7d41e8a6c3f0b2d9e4a713_2881-2970-0", "aa").copy(
            utcRows = 5,
            firstUtcNs = 10L,
            lastUtcNs = 20L,
            uploadedAtEpochMs = 9L,
            dictionarySha256 = "d",
            templateSha256 = "t",
        )
        val indexed = old.copy(name = old.name.replace("2970-0", "2970-1"), indexedAtEpochMs = 3L)
        val thing = old.thing
        val dao = db.archivedFileDao()
        for (record in listOf(old, indexed)) index.put(record)

        assertEquals(emptyList(), index.observeAll().first())
        assertEquals(emptyList(), index.observeThing(thing).first())
        assertEquals(emptyList(), index.unindexed(9))
        assertEquals(emptyList(), index.timeline(thing, 0, 100))
        assertEquals(emptyList(), index.indexedForThing(thing))
        assertEquals(emptyList(), index.withSha256(thing, old.sha256))
        assertEquals(emptyMap(), index.observeLatestTimed().first())
        assertEquals(emptySet(), index.observeUploadedThings().first())
        assertFalse(index.observeNeverIndexed().first())
        assertFalse(index.anyIndexedNames(setOf("t"), setOf("d"), emptySet()))
        assertEquals(0, dao.observeCount().first())
        assertEquals(emptyList(), dao.forThing(thing))
        assertEquals(emptyList(), dao.identitiesForThing(thing))
        assertEquals(emptyList(), dao.observeIdentitiesForThing(thing).first())
        assertEquals(emptyList(), dao.observeThingGlances().first())
        assertEquals(emptyList(), dao.observeThingTemplateKeys().first())

        assertEquals(old, index.get(old.key))
        assertEquals(listOf(thing), index.things())
        // The table reads a name exactly when `DataFileName` does, for every hour, minute and number.
        val names = (0..29).flatMap { h -> (0..59).map { m -> "data_${two(h)}${two(m)}" } } +
            (0..99).flatMap { n -> listOf("data_0000", "data_1315", "data_2345").map { "${it}_${two(n)}" } } +
            listOf("data_1300_2", "data_1300_002", "data_130", "data_13000", "data_1300_ab", "data_")
        names.forEach { index.put(slotRecord("day=24/$it", "bb")) }
        val slots = names.map { slotRecord("day=24/$it", "bb").name }.filterNot(DataFileName::isIgnored)
        assertEquals(96 + 3 * 98, slots.size)
        assertEquals(slots.toSet(), index.observeThing(thing).first().map { it.name }.toSet())
    }

    private fun two(n: Int): String = n.toString().padStart(2, '0')

    private fun slotRecord(path: String, sha: String) = "53315f5f-cb85-4d8d-b623-d56266084189".let { thing ->
        ArchiveRecord(thing, "thing=$thing/year=2026/month=10/$path.parquet", 10L, 1L, sha.repeat(32), 5L, "device")
    }
}
