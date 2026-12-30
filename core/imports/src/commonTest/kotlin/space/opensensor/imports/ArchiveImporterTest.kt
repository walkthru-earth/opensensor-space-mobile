package space.opensensor.imports

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.test.StandardTestDispatcher
import kotlinx.coroutines.test.TestScope
import kotlinx.coroutines.test.runTest
import space.opensensor.archive.ArchiveExport
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.PrunedFile
import space.opensensor.archive.PrunedFiles
import space.opensensor.archive.StoredZipWriter
import space.opensensor.data.history.ArchiveIndexRepair
import space.opensensor.data.history.Metrics
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.sync.ArchiveCollector
import space.opensensor.data.sync.ArchiveRecordIndexer
import space.opensensor.data.sync.DeviceCoordinator
import space.opensensor.data.sync.SyncEngine
import space.opensensor.storage.StorageClass
import space.opensensor.storage.testkit.FakeStorageBudget
import kotlin.test.BeforeTest
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertNull
import kotlin.test.assertTrue
import kotlin.time.Instant
import kotlin.time.measureTime

class ArchiveImporterTest {
    /** Each app installs its families at launch. No rule here depends on one. */
    @BeforeTest
    fun install() = Metrics.install(emptyList())

    /** One browser or phone with an archive, wired as the apps wire it, the index included. */
    private inner class Side(private val scope: TestScope, val coordinator: DeviceCoordinator = DeviceCoordinator()) {
        val store = MemoryArchiveStore()
        val index = MemoryArchiveIndex()
        val budget = FakeStorageBudget()
        private val repair = ArchiveIndexRepair(store, index, StandardTestDispatcher(scope.testScheduler), nowEpochMs = { 1_000 })
        private val engine = SyncEngine(
            store,
            index,
            indexer = ArchiveRecordIndexer { record -> repair.indexed(record, { store.reader(record.key) }) },
            clock = { 1_000L },
            coordinator = coordinator,
            io = StandardTestDispatcher(scope.testScheduler),
        )
        val progress = ArrayList<ImportProgress>()

        /** The sensors whose source was asked for, and whether that is cut off once. */
        val sources = ArrayList<String>()
        var stopAtSource = false
        private val collector = ArchiveCollector(store, index, engine, budget, recordSource = {
            if (stopAtSource) throw CancellationException("stopped").also { stopAtSource = false }
            sources += it
        })
        val importer = ArchiveImporter(collector, index, work = StandardTestDispatcher(scope.testScheduler))

        suspend fun import(vararg files: Chosen): ImportResult = importer.import(files.toList(), progress::add).also { result ->
            assertEquals(0, store.openWriters)
            assertTrue(coordinator.tryAdmit(THING), "the sensor is free again")
            coordinator.release(THING)
            for (added in result.added) assertTrue(index.get(added)!!.isIndexed, "$added")
        }

        fun stored(key: ArchiveKey): ByteArray? = store.files[ArchiveLayout.finalPath(key)]

        suspend fun records(): List<ArchiveRecord> = index.observeAll().first()

        /** A phone's archive that holds [files] by key. */
        suspend fun hold(vararg files: Pair<ArchiveKey, ByteArray>) {
            for ((key, bytes) in files) {
                store.files[ArchiveLayout.finalPath(key)] = bytes
                index.put(ArchiveRecord(key.thing, key.name, bytes.size.toLong(), ParquetVerify.crc32(bytes), "", 1_760_000_000_000, "ble"))
            }
        }

        suspend fun exported(): ByteArray = Memory().also { ArchiveExport.writeZip(it, ArchiveExport.archiveEntries(store, records())) }.bytes()
    }

    private fun zip(vararg entries: Pair<String, ByteArray>): ByteArray {
        val out = Memory()
        StoredZipWriter(out).apply {
            for ((name, bytes) in entries) add(name, ByteArrayReader(bytes), 0)
            finish()
        }
        return out.bytes()
    }

    private fun reasons(result: ImportResult) = result.notAdded.map { (it.path ?: it.source) to it.reason }

    private val day = "2026-10-12"
    private val at1300 = recording("2026-10-12T13:00:04Z", "2026-10-12T13:01:04Z")

    @Test
    fun theZipOfThePhoneBringsTheSameArchive() = runTest {
        val phone = Side(this)
        phone.hold(
            key(THING, day, "data_1300.parquet") to at1300,
            key(THING, day, "data_1300_02.parquet") to recording("2026-10-12T13:09:00Z", firstSequence = 9),
            key(THING, "2026-10-13", "data_0000.parquet") to recording("2026-10-13T00:00:01Z"),
            key(OTHER, day, "data_1300.parquet") to recording("2026-10-12T13:00:04Z", thing = OTHER),
            ArchiveKey(THING, "legacy-parquet/first.parquet") to recording("2026-10-01T08:00:00Z"),
            *GOLDEN.indices.map { i -> golden(i).let { key(thingOf(it), GOLDEN_DAYS[i], GOLDEN[i].second + ".parquet") to it } }.toTypedArray(),
        )
        val web = Side(this)
        val archive = Chosen("opensensor-space-archive-20261226-100000.zip", phone.exported())
        val result = web.import(archive)

        assertEquals(emptyList(), result.notAdded)
        assertEquals(phone.records().map { it.key }.toSet(), result.added.toSet())
        val brought = web.records().associateBy { it.key }
        for (record in phone.records()) {
            assertContentEquals(phone.stored(record.key), web.stored(record.key))
            val copy = brought.getValue(record.key)
            assertEquals(record.crc32, copy.crc32)
            assertEquals(ArchiveImporter.SOURCE, copy.sourceDevice)
            assertNull(copy.indexError)
            assertTrue(copy.hasUtc)
        }
        assertEquals(ImportProgress(ImportProgress.Step.ADDING, 8, 8), web.progress.last())

        val again = web.import(archive)
        assertEquals(emptyList(), again.added)
        assertEquals(8, again.alreadyHere.size)
        assertEquals(emptyList(), again.notAdded)
        assertEquals(8, web.index.puts)
    }

    @Test
    fun severalSharedFilesGoBackToTheirPlaces() = runTest {
        val phone = Side(this)
        val files = arrayOf(
            key(THING, day, "data_1300.parquet") to at1300,
            key(THING, "2026-10-13", "data_1300.parquet") to recording("2026-10-13T13:14:59Z"),
            key(THING, day, "data_0915_02.parquet") to recording("2026-10-12T09:20:00Z"),
            key(OTHER, day, "data_1300.parquet") to recording("2026-10-12T13:00:04Z", thing = OTHER),
            *GOLDEN.indices.map { i -> golden(i).let { key(thingOf(it), GOLDEN_DAYS[i], GOLDEN[i].second + ".parquet") to it } }.toTypedArray(),
        )
        phone.hold(*files)
        val shared = MemorySpace()
        ArchiveExport.stageCopies(shared, ArchiveExport.recordEntries(phone.store, phone.records()))
        val names = shared.files.keys
        assertTrue("$THING-$day-data_1300.parquet" in names && "data_0915_02.parquet" in names, "$names")

        val web = Side(this)
        val result = web.import(*shared.files.map { (name, bytes) -> Chosen(name, bytes.bytes()) }.toTypedArray())
        assertEquals(emptyList(), result.notAdded)
        assertEquals(files.map { it.first }.toSet(), result.added.toSet())
        for ((key, bytes) in files) assertContentEquals(bytes, web.stored(key))
    }

    @Test
    fun aNumberFromTheBrowserDoesNotHideTheName() = runTest {
        for (name in listOf("data_1300 (1).parquet", "data_1300(12).parquet", "data_1300-1.parquet", "data_1300 2.parquet", "1-$THING-$day-data_1300 (3).parquet", "$THING-data_1300.parquet", "1-data_1300.parquet")) {
            val result = Side(this).import(Chosen(name, at1300))
            assertEquals(listOf(key(THING, day, "data_1300.parquet")), result.added, name)
        }
        val further = Side(this).import(Chosen("data_1300_02 (1).parquet", at1300))
        assertEquals(listOf(key(THING, day, "data_1300_02.parquet")), further.added)
    }

    @Test
    fun aNameThatSaysNoPlaceIsRefused() = runTest {
        val web = Side(this)
        val result = web.import(
            Chosen("kitchen.parquet", at1300),
            Chosen("kitchen-data_1300.parquet", at1300),
            Chosen("data_1300_1.parquet", at1300),
            Chosen("data_1307.parquet", at1300),
            Chosen("data_1315.parquet", at1300),
            Chosen("$THING-2026-10-13-data_1300.parquet", at1300),
            Chosen("$OTHER-$day-data_1300.parquet", at1300),
        )
        assertEquals(emptyList(), result.added)
        assertEquals(
            listOf(
                NotAddedReason.NAME_UNKNOWN,
                NotAddedReason.NAME_UNKNOWN,
                NotAddedReason.OLD_NAME,
                NotAddedReason.OLD_NAME,
                NotAddedReason.OTHER_TIME,
                NotAddedReason.OTHER_TIME,
                NotAddedReason.OTHER_SENSOR,
            ),
            result.notAdded.map { it.reason },
        )
        assertTrue(web.store.files.isEmpty())
    }

    @Test
    fun theFirstRowNamesTheSlot() = runTest {
        // Rows after a clock step, and a slot that ends at midnight. Only the first row counts.
        val stepped = recording("2026-10-12T13:14:59Z", "2026-10-12T13:15:00Z", "2026-10-12T12:59:00Z")
        val midnight = recording("2026-10-12T23:59:59.999Z", "2026-10-13T00:00:00Z")
        val result = Side(this).import(Chosen("data_1300.parquet", stepped), Chosen("data_2345.parquet", midnight))
        assertEquals(listOf(key(THING, day, "data_1300.parquet"), key(THING, day, "data_2345.parquet")), result.added)
        val noTime = Side(this).import(Chosen("data_1300.parquet", recording(null, "2026-10-12T13:00:00Z")))
        assertEquals(listOf(NotAddedReason.NO_TIME), noTime.notAdded.map { it.reason })
    }

    @Test
    fun aFolderWithItsPathsIsPlacedByThem() = runTest {
        val path = "Downloads/archive/$THING/" + hive(THING, day, "data_1300_02.parquet")
        val result = Side(this).import(
            Chosen(path, at1300),
            Chosen("card/" + hive(OTHER, day, "data_1300.parquet"), at1300),
            Chosen(hive(THING, "2026-10-13", "data_1300.parquet"), at1300),
            Chosen("Downloads/archive/.DS_Store", ByteArray(9)),
            Chosen("Downloads/archive/$THING/legacy-parquet/first.parquet", recording(null)),
        )
        assertEquals(listOf(key(THING, day, "data_1300_02.parquet"), ArchiveKey(THING, "legacy-parquet/first.parquet")), result.added)
        assertEquals(listOf(NotAddedReason.OTHER_SENSOR, NotAddedReason.OTHER_TIME), result.notAdded.map { it.reason })
    }

    /** History would build each day between the two rows. */
    @Test
    fun aFileThatSpansMoreThanADayIsRefused() = runTest {
        val web = Side(this)
        val result = web.import(
            Chosen("data_1300.parquet", recording("2026-10-12T13:00:00Z", "2262-01-01T00:00:00Z")),
            Chosen("data_1315.parquet", recording("2026-10-12T13:15:00Z", "2026-10-13T13:15:01Z")),
            Chosen("data_2345.parquet", recording("2026-10-12T23:45:00Z", "2026-10-13T00:01:00Z")),
        )
        assertEquals(listOf(NotAddedReason.OTHER_TIME, NotAddedReason.OTHER_TIME), result.notAdded.map { it.reason })
        assertEquals(listOf(key(THING, day, "data_2345.parquet")), result.added)
    }

    /** [bytes] with the time [from] in its footer, where the statistics are, turned into [to]. The rows stay. */
    private fun withFooterTime(bytes: ByteArray, from: String, to: String): ByteArray {
        fun le(time: String) = (Instant.parse(time).toEpochMilliseconds() * 1000).let { us -> ByteArray(8) { (us shr (8 * it)).toByte() } }
        val out = bytes.copyOf()
        val length = (0..3).sumOf { (bytes[bytes.size - 8 + it].toInt() and 0xFF) shl (8 * it) }
        val old = le(from)
        val at = (bytes.size - 8 - length..bytes.size - 16).filter { at -> old.indices.all { bytes[at + it] == old[it] } }
        assertTrue(at.isNotEmpty(), "the footer holds $from")
        at.forEach { le(to).copyInto(out, it) }
        return out
    }

    @Test
    fun aFooterThatLiesAboutTheTimesDoesNotPass() = runTest {
        val first = "2026-10-12T13:00:00Z"
        val hidden = withFooterTime(recording(first, "2026-10-14T13:00:00Z"), "2026-10-14T13:00:00Z", first)
        val moved = withFooterTime(recording(first, "2026-10-12T13:10:00Z"), "2026-10-12T13:10:00Z", "2030-10-12T13:10:00Z")
        val path = hive(THING, day, "data_1300.parquet")
        for ((bytes, reason) in listOf(hidden to NotAddedReason.OTHER_TIME, moved to NotAddedReason.DAMAGED)) {
            assertEquals(listOf(reason), Side(this).import(Chosen("data_1300.parquet", bytes)).notAdded.map { it.reason })
            assertEquals(listOf(path to reason), reasons(Side(this).import(Chosen("a.zip", zip(path to bytes)))))
        }
    }

    @Test
    fun aZipOfSingleFilesWorksToo() = runTest {
        val result = Side(this).import(Chosen("mine.zip", zip("data_1300.parquet" to at1300, "notes.txt" to ByteArray(3), "__MACOSX/._data_1300.parquet" to ByteArray(3))))
        assertEquals(listOf(key(THING, day, "data_1300.parquet")), result.added)
        assertEquals(listOf("notes.txt" to NotAddedReason.NOT_A_RECORDING), reasons(result))
    }

    @Test
    fun theStoredCopyIsKeptWhenAnotherOneComes() = runTest {
        val web = Side(this)
        web.hold(key(THING, day, "data_1300.parquet") to at1300)
        val sameSize = recording("2026-10-12T13:00:05Z", "2026-10-12T13:01:04Z")
        assertEquals(at1300.size, sameSize.size)
        val result = web.import(Chosen("data_1300.parquet", sameSize), Chosen("data_1300 (1).parquet", at1300))
        assertEquals(listOf(NotAddedReason.CONFLICT), result.notAdded.map { it.reason })
        assertEquals(1, result.alreadyHere.size)
        assertContentEquals(at1300, web.stored(key(THING, day, "data_1300.parquet")))
    }

    @Test
    fun aFileChosenTwiceSharesOneFate() = runTest {
        val twice = Side(this).import(Chosen("data_1300.parquet", at1300), Chosen("data_1300 (1).parquet", at1300))
        assertEquals(1, twice.added.size)
        assertEquals(1, twice.alreadyHere.size)

        val full = Side(this)
        full.budget.free[StorageClass.Durable] = 1
        val refused = full.import(Chosen("data_1300.parquet", at1300), Chosen("data_1300 (1).parquet", at1300))
        assertEquals(emptyList(), refused.alreadyHere, "nothing is here")
        assertEquals(listOf(NotAddedReason.NO_SPACE, NotAddedReason.NO_SPACE), refused.notAdded.map { it.reason })
    }

    @Test
    fun aGoodCopyIsAddedAfterABadOneOfTheSameName() = runTest {
        val path = "$THING/" + hive(THING, day, "data_1300.parquet")
        val broken = zip(path to at1300).also { it[40 + path.length] = (it[40 + path.length].toInt() xor 1).toByte() }
        val foreign = zip(path to recording("2026-10-12T13:00:04Z", thing = OTHER))
        val web = Side(this)
        val result = web.import(Chosen("broken.zip", broken), Chosen("foreign.zip", foreign), Chosen("data_1300.parquet", at1300), Chosen("data_1300 (1).parquet", at1300))
        assertEquals(listOf(NotAddedReason.DAMAGED, NotAddedReason.OTHER_SENSOR), result.notAdded.map { it.reason })
        assertEquals(1, result.added.size)
        assertEquals(1, result.alreadyHere.size)
        assertContentEquals(at1300, web.stored(result.added.single()))
    }

    @Test
    fun afterAStopTheFilesThatAreHereAreStillNamedSo() = runTest {
        val web = Side(this)
        val other = recording("2026-10-12T13:00:04Z", thing = OTHER)
        web.hold(key(OTHER, day, "data_1300.parquet") to other)
        web.store.failWrite = { key ->
            if (key.name.endsWith("data_1315.parquet")) IllegalStateException("full").also { web.budget.free[StorageClass.Durable] = 1 } else null
        }
        val result = web.import(
            Chosen("data_1300.parquet", at1300),
            Chosen("data_1300 (1).parquet", at1300),
            Chosen("data_1315.parquet", recording("2026-10-12T13:15:04Z")),
            Chosen("data_1300 (2).parquet", other),
        )
        assertEquals(listOf(key(THING, day, "data_1300.parquet")), result.added)
        assertEquals(listOf(key(THING, day, "data_1300.parquet"), key(OTHER, day, "data_1300.parquet")), result.alreadyHere)
        assertEquals(listOf(NotAddedReason.NO_SPACE), result.notAdded.map { it.reason })
    }

    @Test
    fun oneUnreadableFileInAZipDoesNotHideTheOthers() = runTest {
        val second = recording("2026-10-12T13:15:04Z")
        val bytes = zip("data_1300.parquet" to at1300, "data_1315.parquet" to second, "data_1330.parquet" to recording("2026-10-12T13:30:04Z"))
        val hole = bytes.indexOf(second).toLong()
        val whole = Chosen("mine.zip", bytes)
        val torn = object : ImportSource by whole {
            override suspend fun read(offset: Long, length: Int) = if (offset == hole) error("gone") else whole.read(offset, length)
        }
        val result = Side(this).importer.import(listOf(torn))
        assertEquals(2, result.added.size)
        assertEquals(listOf(NotAdded("mine.zip", "data_1315.parquet", NotAddedReason.UNREADABLE)), result.notAdded)
    }

    @Test
    fun aFullStorageKeepsWhatWasAddedAndStopsTheRest() = runTest {
        val web = Side(this)
        val second = recording("2026-10-12T13:15:04Z")
        web.store.failWrite = { key ->
            if (key.name.endsWith("data_1315.parquet")) IllegalStateException("full").also { web.budget.free[StorageClass.Durable] = 1 } else null
        }
        val result = web.import(
            Chosen("data_1300.parquet", at1300),
            Chosen("data_1315.parquet", second),
            Chosen("data_1330.parquet", recording("2026-10-12T13:30:04Z")),
            Chosen("data_1345.parquet", recording("2026-10-12T13:45:04Z", thing = OTHER)),
        )
        assertEquals(listOf(key(THING, day, "data_1300.parquet")), result.added)
        assertEquals(List(3) { NotAddedReason.NO_SPACE }, result.notAdded.map { it.reason })
    }

    @Test
    fun aZipOfTheWrongKindGetsOneReason() = runTest {
        val good = zip("$THING/" + hive(THING, day, "data_1300.parquet") to at1300)
        val compressed = good.copyOf().also { bytes -> bytes[central(bytes) + 10] = 8 }
        val locked = good.copyOf().also { bytes -> bytes[central(bytes) + 8] = 1 }
        val daily = zip("derived/v1/$THING/day=2026-10-12.parquet" to at1300, "derived/v1/$THING/day=2026-10-12.manifest.json" to ByteArray(2))
        val result = Side(this).import(
            Chosen("compressed.zip", compressed),
            Chosen("locked.zip", locked),
            Chosen("daily.zip", daily),
            Chosen("empty.zip", zip()),
            Chosen("photos.zip", zip("a.jpg" to ByteArray(4))),
            Chosen("half.zip", good.copyOf(good.size / 2)),
            Chosen("text.zip", ByteArray(100)),
        )
        assertEquals(
            listOf(
                "compressed.zip" to NotAddedReason.ZIP_COMPRESSED,
                "locked.zip" to NotAddedReason.ZIP_COMPRESSED,
                "daily.zip" to NotAddedReason.DAILY_EXPORT,
                "empty.zip" to NotAddedReason.ZIP_EMPTY,
                "photos.zip" to NotAddedReason.ZIP_EMPTY,
                "half.zip" to NotAddedReason.ZIP_DAMAGED,
                "text.zip" to NotAddedReason.ZIP_DAMAGED,
            ),
            reasons(result),
        )
        assertEquals(emptyList(), result.added)
    }

    private fun central(bytes: ByteArray): Int = (0 until bytes.size - 4).first { bytes[it].toInt() == 0x50 && bytes[it + 1].toInt() == 0x4b && bytes[it + 2].toInt() == 1 && bytes[it + 3].toInt() == 2 }

    @Test
    fun badFilesOfAZipFailAloneAndTheGoodOneIsAdded() = runTest {
        val at = { name: String -> "$THING/" + hive(THING, day, name) }
        val damaged = recording("2026-10-12T14:00:00Z")
        val bytes = zip(
            at("data_1300.parquet") to at1300,
            at("data_1400.parquet") to damaged,
            at("data_1415.parquet") to recording("2026-10-12T14:15:00Z", thing = OTHER),
            at("data_1430.parquet") to recording("2026-10-12T14:30:00Z", thing = null),
            at("data_1445.parquet") to ByteArray(200),
            at("data_x.parquet") to at1300,
            at("data_1300.json") to ByteArray(2),
            "derived/v1/$THING/day=2026-10-12.parquet" to at1300,
        )
        // One bit of a stored file turns over after the zip was written.
        val inside = bytes.indexOf(damaged)
        bytes[inside + 20] = (bytes[inside + 20].toInt() xor 1).toByte()
        val web = Side(this)
        val result = web.import(Chosen("archive.zip", bytes))
        assertEquals(listOf(key(THING, day, "data_1300.parquet")), result.added)
        assertEquals(
            mapOf(
                at("data_1400.parquet") to NotAddedReason.DAMAGED,
                at("data_1415.parquet") to NotAddedReason.OTHER_SENSOR,
                at("data_1430.parquet") to NotAddedReason.NO_SENSOR,
                at("data_1445.parquet") to NotAddedReason.DAMAGED,
                at("data_x.parquet") to NotAddedReason.OLD_NAME,
                at("data_1300.json") to NotAddedReason.NOT_A_RECORDING,
                "derived/v1/$THING/day=2026-10-12.parquet" to NotAddedReason.DAILY_EXPORT,
            ),
            reasons(result).toMap(),
        )
        assertEquals(1, web.records().size)
    }

    private fun ByteArray.indexOf(part: ByteArray): Int = (0..size - part.size).first { at -> part.indices.all { this[at + it] == part[it] } }

    @Test
    fun aDamagedSingleFileIsNeverStored() = runTest {
        val good = golden()
        val cut = good.copyOf(good.size - 100)
        val holed = good.copyOf().also { it.fill(0x7F, 4, 4 + 400) }
        val web = Side(this)
        val result = web.import(Chosen("data_1300.parquet", cut), Chosen("data_1300.parquet", holed), Chosen("data_1300.parquet", ByteArray(0)), Chosen("a.csv", ByteArray(20)))
        assertEquals(listOf(NotAddedReason.DAMAGED, NotAddedReason.DAMAGED, NotAddedReason.DAMAGED, NotAddedReason.NOT_A_RECORDING), result.notAdded.map { it.reason })
        assertTrue(web.store.files.isEmpty())
    }

    @Test
    fun aSmallFileThatDecodesToGigabytesIsNeverStored() = runTest {
        val web = Side(this)
        val path = "$THING/" + hive(THING, day, "data_1300.parquet")
        val good = "$THING/" + hive(THING, day, "data_1315.parquet")
        val result = web.import(Chosen("data_1300.parquet", BOMB), Chosen("a.zip", zip(path to BOMB, good to recording("2026-10-12T13:15:04Z"))))
        assertEquals(listOf("data_1300.parquet" to NotAddedReason.TOO_LARGE, path to NotAddedReason.TOO_LARGE), reasons(result))
        assertEquals(listOf(key(THING, day, "data_1315.parquet")), result.added)
        assertEquals(1, web.store.files.size)
    }

    @Test
    fun moreRowsThanAnyRecordingHasAreRefused() = runTest {
        // Every row without a time costs next to nothing in the file.
        val rows = recording(*arrayOfNulls<String>(ArchiveImporter.MAX_ROWS.toInt() + 1))
        val result = Side(this).import(Chosen("data_1300.parquet", rows))
        assertEquals(listOf(NotAddedReason.TOO_LARGE), result.notAdded.map { it.reason })
    }

    @Test
    fun aPathInAZipMustAgreeWithTheRows() = runTest {
        val folder = "$THING/thing=$THING"
        val wrong = listOf(
            "$folder/year=2027/month=03/day=01/data_1300.parquet",
            "$folder/year=2026/month=99/day=77/data_1300.parquet",
            "$folder/year=2026/month=10/day=12/data_1315.parquet",
        )
        val noTime = "$folder/year=2026/month=10/day=12/data_1330.parquet"
        val good = "$folder/year=2026/month=10/day=12/data_1300_02.parquet"
        val web = Side(this)
        val result = web.import(Chosen("a.zip", zip(*wrong.map { it to at1300 }.toTypedArray(), noTime to recording(null), good to at1300)))
        assertEquals(wrong.associateWith { NotAddedReason.OTHER_TIME } + (noTime to NotAddedReason.NO_TIME), reasons(result).toMap())
        assertEquals(listOf(key(THING, day, "data_1300_02.parquet")), result.added)
        assertEquals(1, web.store.files.size)
    }

    /** Such a path is no archive name, so the file is placed by its rows. Its folders must still be theirs. */
    @Test
    fun aBrokenPathInAZipDoesNotHideWhatItSays() = runTest {
        val entries = listOf(
            "thing=other/year=2026/month=100/day=12/data_1300.parquet" to NotAddedReason.OTHER_SENSOR,
            "thing=other/data_1300.parquet" to NotAddedReason.OTHER_SENSOR,
            "thing=$THING/year=2026/month=100/day=12/data_1300.parquet" to NotAddedReason.OTHER_TIME,
            "thing=$THING/year=2026/month=10/day=13/data_1300 (1).parquet" to NotAddedReason.OTHER_TIME,
            "thing=$THING/year=2026/month=10/day=13/data_1300-1.parquet" to NotAddedReason.OTHER_TIME,
            "thing=$THING/year=2026/month=10/day=12/data_1315-1.parquet" to NotAddedReason.OTHER_TIME,
            "thing=$OTHER/year=2026/month=10/day=12/data_1300-1.parquet" to NotAddedReason.OTHER_SENSOR,
            "thing=$THING/year=2026/month=10/day=12/data_1300_1.parquet" to NotAddedReason.OLD_NAME,
        )
        for ((path, reason) in entries) {
            assertEquals(listOf(path to reason), reasons(Side(this).import(Chosen("a.zip", zip(path to at1300)))))
        }
        for (path in listOf("thing=$THING/data_1300.parquet", hive(THING, day, "data_1300 (1).parquet"), hive(THING, day, "data_1300-1.parquet"))) {
            assertEquals(listOf(key(THING, day, "data_1300.parquet")), Side(this).import(Chosen("a.zip", zip(path to at1300))).added, path)
        }
    }

    @Test
    fun manyBadFilesOfOneNameTakeNoRoundEach() = runTest {
        val path = "$THING/" + hive(THING, day, "data_1300.parquet")
        val bad = List(300) { "$it/$path" to ByteArray(20) { i -> i.toByte() } }
        val web = Side(this)
        val archive = Chosen("a.zip", zip(*bad.toTypedArray(), path to at1300, "copy/$path" to at1300))
        val result = web.import(archive)
        assertEquals(List(300) { NotAddedReason.DAMAGED }, result.notAdded.map { it.reason })
        assertEquals(1, result.added.size)
        assertEquals(1, result.alreadyHere.size)
        assertTrue(web.index.listings < 20, "${web.index.listings} listings")
    }

    @Test
    fun aFailureOfOneSensorLeavesTheOthersAlone() = runTest {
        val web = Side(this)
        web.index.failThing = { if (it == THING) IllegalStateException("broken") else null }
        val result = web.importer.import(listOf(Chosen("data_1300.parquet", at1300), Chosen("data_1300 (1).parquet", recording("2026-10-12T13:00:04Z", thing = OTHER))))
        assertEquals(listOf(NotAddedReason.STORAGE), result.notAdded.map { it.reason })
        assertEquals(listOf(key(OTHER, day, "data_1300.parquet")), result.added)
    }

    @Test
    fun aFailedCommitIsToldForThatFileAlone() = runTest {
        val web = Side(this)
        val failing = key(THING, day, "data_1300.parquet")
        web.store.failCommit = { if (it == failing) IllegalStateException("cannot move") else null }
        val files = arrayOf(Chosen("data_1300.parquet", at1300), Chosen("data_1315.parquet", recording("2026-10-12T13:15:04Z")))
        val result = web.import(*files)
        assertEquals(listOf(NotAdded("data_1300.parquet", null, NotAddedReason.STORAGE)), result.notAdded)
        assertEquals(listOf(key(THING, day, "data_1315.parquet")), result.added)
        assertNull(web.index.get(failing))

        val copies = web.import(*Array(3) { Chosen("data_1300.parquet", at1300) })
        assertEquals(List(3) { NotAddedReason.STORAGE }, copies.notAdded.map { it.reason }, "a copy of it fails the same way")

        web.store.failCommit = { null }
        assertEquals(listOf(failing), web.import(*files).added)
    }

    @Test
    fun aDailyFileAloneIsNamedAsOne() = runTest {
        val result = Side(this).import(Chosen("day=2026-10-12.parquet", recording("2026-10-12T00:00:00Z", footer = mapOf("app_day" to "{}"))))
        assertEquals(listOf(NotAddedReason.DAILY_EXPORT), result.notAdded.map { it.reason })
    }

    @Test
    fun aFileThatChangesOrCannotBeReadIsLeftOut() = runTest {
        val gone = Chosen("data_1300.parquet", at1300).apply { fail = IllegalStateException("moved") }
        val web = Side(this)
        assertEquals(listOf(NotAddedReason.UNREADABLE), web.import(gone).notAdded.map { it.reason })

        val changing = Chosen("data_1300.parquet", at1300)
        val result = web.importer.import(listOf(changing)) { progress ->
            if (progress.step == ImportProgress.Step.ADDING) changing.bytes = recording("2026-10-12T13:00:05Z", "2026-10-12T13:01:04Z")
        }
        assertEquals(listOf(NotAddedReason.UNREADABLE), result.notAdded.map { it.reason })
        assertTrue(web.store.files.isEmpty())
    }

    @Test
    fun aFileThatGrewIsNotReadAtItsNewSize() = runTest {
        val growing = object : ImportSource {
            var bytes = at1300
            var largest = 0
            override val name = "data_1300.parquet"
            override val size: Long get() = bytes.size.toLong()
            override suspend fun read(offset: Long, length: Int): ByteArray {
                largest = maxOf(largest, length)
                return bytes.copyOfRange(offset.toInt(), offset.toInt() + length)
            }
        }
        val web = Side(this)
        val result = web.importer.import(listOf(growing)) { progress ->
            if (progress.step == ImportProgress.Step.ADDING) growing.bytes = at1300 + ByteArray(100_000)
        }
        assertEquals(listOf(NotAddedReason.UNREADABLE), result.notAdded.map { it.reason })
        assertEquals(at1300.size, growing.largest)
        assertTrue(web.store.files.isEmpty())
    }

    /** The janitor takes in a file without a record after the importer compared and before the collector planned. */
    @Test
    fun aRecordThatArrivesMeanwhileIsComparedByItsBytes() = runTest {
        val at = key(THING, day, "data_1300.parquet")
        val other = at1300.copyOf().also { it[20] = 1 }
        for (held in listOf(at1300, other)) {
            val web = Side(this)
            web.store.files[ArchiveLayout.finalPath(at)] = held
            val record = ArchiveRecord(at.thing, at.name, held.size.toLong(), ParquetVerify.crc32(held), "", 1, "ble")
            web.index.arrives = { listing -> record.takeIf { listing == 2 } }
            val result = web.importer.import(listOf(Chosen("data_1300.parquet", at1300)))
            if (held === at1300) assertEquals(listOf(at), result.alreadyHere) else assertEquals(listOf(NotAddedReason.CONFLICT), result.notAdded.map { it.reason })
            assertContentEquals(held, web.stored(at))
        }
    }

    @Test
    fun aSecondImportWritesTheSourceTheFirstOneWasStoppedAt() = runTest {
        val web = Side(this)
        val file = Chosen("data_1300.parquet", at1300)
        web.stopAtSource = true
        assertFailsWith<CancellationException> { web.importer.import(listOf(file)) }
        assertEquals(1, web.records().size)
        assertEquals(emptyList(), web.sources)
        assertEquals(1, web.import(file).alreadyHere.size)
        assertEquals(listOf(THING), web.sources)

        val refused = Side(this)
        refused.import(Chosen("a.zip", zip("$THING/" + hive(THING, day, "data_1315.parquet") to at1300)))
        assertEquals(emptyList(), refused.sources, "a sensor nothing is held of has no source")
    }

    /** The directory of the zip names a recording that is here. Its bytes in the zip are not read, and never stored. */
    @Test
    fun aRecordingThatIsHereStaysWhateverTheZipHolds() = runTest {
        val at = key(THING, day, "data_1300.parquet")
        val web = Side(this)
        web.hold(at to at1300)
        val bytes = zip("$THING/${at.name}" to at1300)
        val inside = bytes.indexOf(at1300)
        bytes[inside + 20] = (bytes[inside + 20].toInt() xor 1).toByte()
        val archive = Chosen("a.zip", bytes)
        assertEquals(listOf(at), web.import(archive).alreadyHere)
        assertContentEquals(at1300, web.stored(at))
    }

    /** The storage lost a file, and the janitor of the next start has not dropped its record yet. */
    @Test
    fun aLostFileComesBack() = runTest {
        val web = Side(this)
        val lost = key(THING, day, "data_1300.parquet")
        val kept = key(THING, day, "data_1315.parquet")
        val at1315 = recording("2026-10-12T13:15:04Z")
        web.hold(lost to at1300, kept to at1315)
        web.store.files.remove(ArchiveLayout.finalPath(lost))
        val files = arrayOf(Chosen("data_1300.parquet", at1300), Chosen("data_1315.parquet", at1315))
        val result = web.import(*files)
        assertEquals(listOf(lost), result.added)
        assertEquals(listOf(kept), result.alreadyHere)
        assertContentEquals(at1300, web.stored(lost))
        assertEquals(2, web.records().size)
        assertEquals(2, web.import(*files).alreadyHere.size)
    }

    /** Another recording takes the place of the lost one, and its record cannot be written. The old one must not describe it. */
    @Test
    fun aLostFileWhoseNewRecordFailsIsRepairedByTheNextTry() = runTest {
        val web = Side(this)
        val at = key(THING, day, "data_1300.parquet")
        val other = recording("2026-10-12T13:00:05Z", "2026-10-12T13:01:04Z")
        web.hold(at to at1300)
        web.store.files.remove(ArchiveLayout.finalPath(at))
        web.index.failPut = { IllegalStateException("full") }
        assertEquals(listOf(NotAddedReason.STORAGE), web.import(Chosen("data_1300.parquet", other)).notAdded.map { it.reason })
        web.index.failPut = { null }
        assertContentEquals(other, web.stored(at))
        assertEquals(emptyList(), web.records())
        assertEquals(emptyList(), web.import(Chosen("data_1300.parquet", other)).notAdded)
        assertEquals(ParquetVerify.crc32(other), web.records().single().crc32)
        assertEquals(listOf(NotAddedReason.CONFLICT), web.import(Chosen("data_1300.parquet", at1300)).notAdded.map { it.reason })
    }

    @Test
    fun aBusyOrARemovedFileSaysSo() = runTest {
        val busy = Side(this)
        assertTrue(busy.coordinator.tryAdmit(THING))
        val other = recording("2026-10-12T13:00:04Z", thing = OTHER)
        val result = busy.importer.import(listOf(Chosen("data_1300.parquet", at1300), Chosen("data_1300 (1).parquet", other)))
        assertEquals(listOf(NotAddedReason.BUSY), result.notAdded.map { it.reason })
        assertEquals(listOf(key(OTHER, day, "data_1300.parquet")), result.added)
        assertTrue(!busy.coordinator.tryAdmit(THING), "the other collection still holds it")

        val key = key(THING, day, "data_1300.parquet")
        val pruned = object : PrunedFiles by PrunedFiles.None {
            override fun observeAll(): Flow<List<PrunedFile>> = flowOf(listOf(PrunedFile(key.thing, key.name, at1300.size.toLong(), 0, 0)))
            override suspend fun forThing(thing: String): List<PrunedFile> = observeAll().first().filter { it.thing == thing }
        }
        val removed = Side(this, DeviceCoordinator(pruned)).import(Chosen("data_1300.parquet", at1300))
        assertEquals(listOf(NotAddedReason.REMOVED), removed.notAdded.map { it.reason })
    }

    @Test
    fun aStopKeepsTheFilesBeforeItAndFreesTheSensor() = runTest {
        val web = Side(this)
        assertFailsWith<CancellationException> {
            web.importer.import(listOf(Chosen("data_1300.parquet", at1300), Chosen("data_1315.parquet", recording("2026-10-12T13:15:04Z")))) {
                if (it.step == ImportProgress.Step.ADDING && it.done == 1) throw CancellationException("stop")
            }
        }
        assertEquals(1, web.records().size)
        assertTrue(web.coordinator.tryAdmit(THING))
    }

    @Test
    fun aLargeZipIsNeverReadWhole() = runTest {
        val phone = Side(this)
        val files = List(400) { i ->
            val day = "2026-10-${(i / 96 + 1).toString().padStart(2, '0')}"
            val hour = (i % 96 / 4).toString().padStart(2, '0')
            val quarter = listOf("00", "15", "30", "45")[i % 4]
            key(THING, day, "data_$hour$quarter.parquet") to recording("${day}T$hour:$quarter:04Z", firstSequence = i.toLong())
        }
        phone.hold(*files.toTypedArray())
        val archive = Chosen("archive.zip", phone.exported())
        assertEquals(400, Side(this).import(archive).added.size)
        // The end of the file, the directory and one recording are the only reads.
        assertTrue(archive.largestRead * 3 < archive.size, "${archive.largestRead} of ${archive.size}")
    }

    /** Not a limit, only the numbers of docs/sync-engine.md, with no storage under them. */
    @Test
    fun speedOfTheChecks() = runTest {
        val bytes = golden()
        val thing = thingOf(bytes)
        val phone = Side(this)
        // The names one slot can have, since the rows must agree with them.
        val names = List(FILES) { "data_1300${if (it == 0) "" else "_" + (it + 1).toString().padStart(2, '0')}.parquet" }
        phone.hold(*names.map { key(thing, GOLDEN_DAYS[0], it) to bytes }.toTypedArray())
        val archive = Chosen("archive.zip", phone.exported())
        val zip = measureTime { assertEquals(FILES, Side(this).import(archive).added.size) }
        val singles = names.map { Chosen(it, bytes) }
        val single = measureTime { assertEquals(FILES, Side(this).import(*singles.toTypedArray()).added.size) }
        println("import speed, $FILES files of ${bytes.size} bytes, from a zip $zip, single files $single")
    }

    private companion object {
        const val FILES = 99
        val GOLDEN_DAYS = listOf("2026-10-24", "2026-11-14", "2026-10-24")
    }

    private fun ofVersion(version: String, at: String = "2026-10-12T13:00:04Z") =
        recording(at, footer = mapOf("opensensor" to """{"version":"$version","thing":{"id":"$THING"},"file":{"purpose":"telemetry"}}"""))

    @Test
    fun aRecordingOfAnOldFooterVersionIsRefusedAndTheOthersAreAdded() = runTest {
        val side = Side(this)
        val name = hive(THING, day, "data_1300.parquet")
        val good = hive(THING, day, "data_1315.parquet")
        val zipped = side.import(Chosen("archive.zip", zip(name to ofVersion("0.1.0"), good to recording("2026-10-12T13:15:00Z"))))
        assertEquals(listOf(name to NotAddedReason.OLD_NAME), reasons(zipped))
        assertEquals(listOf(key(THING, day, "data_1315.parquet")), zipped.added)

        val single = side.import(Chosen("data_1300.parquet", ofVersion("0.1.0")))
        assertEquals(listOf("data_1300.parquet" to NotAddedReason.OLD_NAME), reasons(single))
        assertEquals(1, side.records().size)
    }

    /** Only an older version is old. A newer or an unknown one is stored, for an app that reads it. */
    @Test
    fun aRecordingOfANewerOrUnknownFooterVersionIsNeverCalledOld() = runTest {
        for (version in listOf("0.3.0", "0.20.0", "1.0.0", "0.2", "next")) {
            val side = Side(this)
            // Not by the helper, which wants every added file in History.
            val result = side.importer.import(listOf(Chosen("data_1300.parquet", ofVersion(version))))
            assertEquals(emptyList(), reasons(result), version)
            assertEquals(listOf(key(THING, day, "data_1300.parquet")), result.added, version)
        }
    }
}
