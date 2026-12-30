package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineStart
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.launch
import kotlinx.coroutines.test.runTest
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.archive.ArchiveFileMissingException
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ClockAnchor
import space.opensensor.archive.ClockAnchorStore
import space.opensensor.archive.ExportEntry
import space.opensensor.archive.PartialMeta
import space.opensensor.archive.PartialWriter
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetLogicalType
import space.opensensor.data.history.parquet.ParquetType
import space.opensensor.data.history.parquet.ParquetWriter
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.sha256Hex
import space.opensensor.data.sync.StorageJanitor
import space.opensensor.family.air.AirFamily
import space.opensensor.family.air.AirMetrics
import space.opensensor.family.air.AirQc
import space.opensensor.family.air.QcRules
import space.opensensor.model.BoardTemplate
import space.opensensor.model.Derivation
import space.opensensor.model.DerivedMetric
import space.opensensor.model.LocalizedText
import space.opensensor.model.RowCheck
import space.opensensor.model.RowValues
import space.opensensor.model.SensorFamily
import space.opensensor.storage.AtomicFiles
import space.opensensor.storage.DerivedQuota
import space.opensensor.storage.QuotaEnforcer
import space.opensensor.storage.StorageClass
import space.opensensor.storage.StorageRole
import space.opensensor.storage.StorageRoots
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * The one deriver of both phones over an in-memory archive and the platform's real derived files.
 * It runs on every target, so a day is checked, signed and built the same way on each.
 */
class HistoryDeriverTest {
    init {
        AirFamily.install()
    }

    private val thing = "53315f5f-cb85-4d8d-b623-d56266084189"
    private val board = "device/v3-board-2rg-105rows.parquet"

    private class Store : ArchiveStore {
        val files = HashMap<ArchiveKey, ByteArray>()

        /** The file whose close fails after its rows were read. */
        var failsOnClose: String? = null

        /** The names of the files opened, in order. */
        val opened = ArrayList<String>()
        override suspend fun partialLengths(thing: String): Map<String, Long> = emptyMap()
        override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter = error("read only")
        override suspend fun discardPartial(key: ArchiveKey) = Unit
        override suspend fun exists(key: ArchiveKey): Boolean = key in files
        override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader {
            opened += key.name
            val bytes = ByteArrayReader(files[key] ?: throw ArchiveFileMissingException("gone"))
            if (key.name != failsOnClose) return bytes
            return object : ByteReader by bytes {
                override fun close(): Unit = throw IllegalStateException("lost")
            }
        }
        override suspend fun commit(key: ArchiveKey) = Unit
        override suspend fun listFinal(thing: String?): List<ArchiveKey> = files.keys.filter { thing == null || it.thing == thing }
    }

    private class Index : ArchiveIndex {
        val rows = MutableStateFlow<List<ArchiveRecord>>(emptyList())
        override fun observeAll(): Flow<List<ArchiveRecord>> = rows
        override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = rows.map { list -> list.filter { it.thing == thing } }
        override suspend fun get(key: ArchiveKey): ArchiveRecord? = rows.value.firstOrNull { it.key == key }
        override suspend fun put(record: ArchiveRecord) {
            rows.value = rows.value.filter { it.key != record.key } + record
        }
        override suspend fun remove(key: ArchiveKey) {
            rows.value = rows.value.filter { it.key != key }
        }
        override suspend fun unindexed(limit: Int): List<ArchiveRecord> = rows.value.filter { !it.isIndexed }.take(limit)

        // The deriver lists a thing once and splits it by day (#63), a time query per day is a regression.
        override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> = error("the deriver must not query per day")
        override suspend fun indexedForThing(thing: String): List<ArchiveRecord> = rows.value.filter { it.thing == thing && it.isIndexed }
        override suspend fun things(): List<String> = rows.value.map { it.thing }.distinct()
    }

    private class Anchors : ClockAnchorStore {
        val saved = mutableListOf<ClockAnchor>()
        override suspend fun anchors(thing: String) = saved.filter { it.thing == thing }
        override suspend fun put(anchor: ClockAnchor) {
            if (anchor !in saved) saved += anchor
        }
    }

    /** The tiers and day records the Room adapter keeps, in memory. */
    private class Days : DerivedDays {
        val rows = mutableListOf<DerivedDayRecord>()
        val buckets = mutableListOf<Bucket>()

        /** The day whose tiers cannot be stored, as with a database error. */
        var failsOnReplace: Long? = null
        override suspend fun things() = rows.map { it.thing }.distinct()
        override suspend fun forThing(thing: String) = rows.filter { it.thing == thing }
        override suspend fun get(thing: String, epochDay: Long) = rows.firstOrNull { it.thing == thing && it.epochDay == epochDay }
        override suspend fun replace(day: DerivedDayRecord, buckets: List<Bucket>) {
            if (day.epochDay == failsOnReplace) error("the database failed")
            dropBuckets(day.thing, day.epochDay)
            this.buckets += buckets
            upsert(day)
        }
        override suspend fun putRecords(days: List<DerivedDayRecord>) = days.forEach(::upsert)
        override suspend fun replaceSignature(day: DerivedDayRecord, marked: DerivedDayRecord) {
            if (get(day.thing, day.epochDay)?.sourceSignature == day.sourceSignature) upsert(marked)
        }
        override suspend fun delete(thing: String, epochDay: Long) {
            dropBuckets(thing, epochDay)
            rows.removeAll { it.thing == thing && it.epochDay == epochDay }
        }
        fun upsert(day: DerivedDayRecord) {
            rows.removeAll { it.thing == day.thing && it.epochDay == day.epochDay }
            rows += day
        }
        private fun dropBuckets(thing: String, epochDay: Long) {
            val from = epochDay * DAY_S
            buckets.removeAll { it.thing == thing && it.startEpochS >= from && it.startEpochS < from + DAY_S }
        }

        /** The PM2.5 rows of the day tier, as the chart reads them. */
        fun dayPm25Rows(): Int? = buckets.firstOrNull { it.resolution == Resolution.DAY && AirMetrics.PM25.id in it.metrics }?.rows
    }

    /** One deriver over a fresh directory, wired as both phones wire it. */
    private inner class Rig(
        val tmp: String = newTestDir("derive"),
        val atomic: AtomicFiles = platformAtomicFiles("$tmp/${AtomicFiles.TEMP_DIR}"),
        templates: FileTemplates = CoreS3Files,
        backfill: DeriveBackfill = DeriveBackfill {},
        derivedFiles: DerivedFileSystem = derivedFileSystem(tmp),
        // One day per pass, so every test also crosses the batches of a long rebuild.
        batchDays: Int = 1,
        onQuota: () -> Unit = {},
    ) {
        val store = Store()
        val index = Index()
        val days = Days()
        val anchors = Anchors()
        val derived = DerivedStore(tmp, atomic, derivedFiles)
        val lines = ArrayList<String>()
        val repair = ArchiveIndexRepair(store, index, nowEpochMs = { 42L }, templates = templates)
        val orchestrator = HistoryOrchestrator(repair, index)

        /** The derived quota in bytes, read at each enforcement. */
        var quotaBytes = Long.MAX_VALUE
        val quota = DerivedQuota(QuotaEnforcer(StorageRoots(mapOf(StorageRole.Derived to derived.root)), platformStorageTree()), quotaBytes = {
            onQuota()
            quotaBytes
        })
        val deriver = HistoryDeriver(
            store, index, days, derived, repair, anchors, quota, orchestrator,
            templates = templates, backfill = backfill, io = Dispatchers.Default, batchDays = batchDays, log = { lines += it },
        )

        suspend fun put(name: String, resource: String, crc: Long = 1, syncedAt: Long = 1, bytes: ByteArray = fixtureBytes("parquet/$resource")): ArchiveRecord {
            val record = ArchiveRecord(thing = thing, name = name, bytes = bytes.size.toLong(), crc32 = crc, sha256 = "s", syncedAtEpochMs = syncedAt, sourceDevice = "fake")
            store.files[record.key] = bytes
            val indexed = repair.indexed(record, { ByteArrayReader(bytes) })
            index.put(indexed)
            return indexed
        }

        /** The start sweep over this archive, wired as both phones wire it. */
        suspend fun sweep() = StorageJanitor(StorageRoots(emptyMap()), platformStorageTree(), store, index, Dispatchers.Default, keepDays = deriver::keepDaysOf).run()

        fun manifest(epochDay: Long): DailyManifest = DailyManifest.decode(text(derived.manifestFile(thing, epochDay))!!)

        fun writeManifest(epochDay: Long, manifest: DailyManifest) =
            atomic.writeAtomically(derived.manifestFile(thing, epochDay), manifest.encode().encodeToByteArray(), StorageClass.Rebuildable)

        fun text(path: String): String? = derived.files.readBytes(path, MAX_READ)?.decodeToString()

        fun dayFile(epochDay: Long): ParquetFile = ParquetFile.wrap(derived.files.readBytes(derived.dayFile(thing, epochDay), MAX_READ)!!)

        fun isDayFile(epochDay: Long) = derived.files.isFile(derived.dayFile(thing, epochDay))

        /** A real derived day and its manifest, for `tools/validate_parquet_samples.py`. */
        fun saveSample(name: String, epochDay: Long) {
            saveDerivedSample("$name.parquet", derived.files.readBytes(derived.dayFile(thing, epochDay), MAX_READ)!!)
            saveDerivedSample("$name.manifest.json", derived.files.readBytes(derived.manifestFile(thing, epochDay), MAX_READ)!!)
        }
    }

    private inline fun <T> withRig(rig: Rig, block: Rig.() -> T): T = try {
        rig.block()
    } finally {
        deleteTestDir(rig.tmp)
    }

    private fun signatureOf(version: Int, lines: List<String>): String =
        ParquetVerify.sha256Hex(("derive-v$version\n" + lines.sorted().joinToString("") { "$it\n" }).encodeToByteArray())

    /** A run that stops while a file opens must not leave a record that says the file is unreadable. */
    @Test
    fun aCancelledReadIsNoIndexError() = runTest {
        val record = ArchiveRecord("t", "a.parquet", 1, 1, "s", 1, "d")
        val repair = Rig().repair
        assertFailsWith<CancellationException> { repair.indexed(record, { throw CancellationException("stopped") }) }
        assertEquals("I/O: gone", repair.indexed(record, { error("gone") }).indexError)
    }

    @Test
    fun tiersAndDailyCacheOfThePreviousDeriveVersionRebuildWithoutASourceChange() = runTest {
        // Version 11 reads the lean columns. Installed days must rebuild.
        assertEquals(11, DeriveSignature.VERSION)
        withRig(Rig()) {
            val name = "thing=$thing/day=2026-09-17/raw.parquet"
            put(name, board)
            val originalBytes = store.files.values.single().copyOf()
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            val expectedTiers = days.buckets.toList()
            val originalSources = index.rows.value
            val current = days.rows.single()
            val oldSignature = signatureOf(DeriveSignature.VERSION - 1, listOf("$name:1"))
            assertFalse(oldSignature == current.sourceSignature)
            // An installed cache of the previous version. Its pointer and unchanged source set are
            // present, but its tier values and daily payload predate this version.
            days.upsert(current.copy(sourceSignature = oldSignature))
            for (i in days.buckets.indices) days.buckets[i] = days.buckets[i].copy(rows = 777)
            assertTrue(isDayFile(current.epochDay))
            assertTrue(days.rows.single().dailyFile != null)
            atomic.writeAtomically(derived.dayFile(thing, current.epochDay), "obsolete daily bytes".encodeToByteArray(), StorageClass.Rebuildable)
            writeManifest(current.epochDay, manifest(current.epochDay).copy(sourceSignature = oldSignature))

            val upgraded = deriver.deriveStale()
            assertEquals(1, upgraded.daysChecked)
            assertEquals(1, upgraded.daysRebuilt)
            assertEquals(expectedTiers, days.buckets)
            assertEquals(DeriveSignature.of(originalSources, CoreS3Files), days.rows.single().sourceSignature)
            assertEquals(days.rows.single().sourceSignature, manifest(current.epochDay).sourceSignature)
            assertEquals(105L, dayFile(current.epochDay).numRows)
            assertEquals(originalSources, index.rows.value)
            assertTrue(originalBytes.contentEquals(store.files.values.single()))
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    /**
     * The days of a board with other column names were built before the corrected PM2.5 read them by
     * property, and signed without a version of the family. They rebuild once.
     */
    @Test
    fun aDaySignedBeforeTheAirFamilyHadAVersionRebuildsOnceWithItsCorrectedValues() = runTest {
        withRig(Rig(templates = renamedFiles)) {
            val source = put("thing=$thing/day=2026-09-17/raw.parquet", board, bytes = humidPm25Parquet(thing, renamed = true))
            val line = "${source.name}:${source.crc32}:t${renamedTemplate.key.desc}" + DeriveSignature.checkSuffix(source, renamedFiles)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            val current = days.rows.single()
            days.upsert(current.copy(sourceSignature = signatureOf(DeriveSignature.VERSION, listOf(line))))
            for (i in days.buckets.indices) days.buckets[i] = days.buckets[i].copy(metrics = days.buckets[i].metrics - AirMetrics.PM25_CORRECTED.id)

            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertTrue(days.buckets.any { AirMetrics.PM25_CORRECTED.id in it.metrics })
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    /** A family that doubles the stored [column], or fits no board when the board lacks it. */
    private class Doubled(private val column: String, override val derivedVersion: Int = 1) : SensorFamily {
        override val derivedUnits = mapOf("doubled" to "%")

        override fun derive(template: BoardTemplate): List<DerivedMetric> {
            val source = template.datastream(column) ?: return emptyList()
            val ds = source.copy(name = "doubled", liveKey = null, unit = "%", derived = Derivation(listOf(column), "test"))
            return listOf(DerivedMetric(ds, label = LocalizedText.of("Doubled"), formula = { v, _ -> v * 2 }))
        }
    }

    @Test
    fun aNewOrChangedFamilyRebuildsOnlyTheDaysItReads() = runTest {
        fun install(vararg families: SensorFamily) = Metrics.install(listOf(AirFamily) + families)
        try {
            withRig(Rig()) {
                put("thing=$thing/day=2026-09-17/raw.parquet", board)
                assertEquals(1, deriver.deriveStale().daysRebuilt)
                val airOnly = days.rows.single().sourceSignature
                fun doubled() = days.buckets.count { "doubled" in it.metrics }

                install(Doubled("no_such_column"))
                assertEquals(0, deriver.deriveStale().daysRebuilt)
                install(Doubled("light_ch0_raw"))
                assertEquals(1, deriver.deriveStale().daysRebuilt)
                assertTrue(doubled() > 0)
                assertEquals(0, deriver.deriveStale().daysRebuilt)
                install(Doubled("light_ch0_raw", derivedVersion = 2))
                assertEquals(1, deriver.deriveStale().daysRebuilt)

                // Without the family the day is signed as before it, and holds none of its values.
                install()
                assertEquals(1, deriver.deriveStale().daysRebuilt)
                assertEquals(airOnly, days.rows.single().sourceSignature)
                assertEquals(0, doubled())
            }
        } finally {
            AirFamily.install()
        }
    }

    /** A family on the light column whose [formula] and [flags] may fail. */
    private class Faulty(
        private val id: String,
        private val formula: (Double) -> Double? = { it },
        private val flags: ((Int) -> IntArray)? = null,
    ) : SensorFamily {
        override val derivedUnits = mapOf(id to "%")

        override fun derive(template: BoardTemplate): List<DerivedMetric> {
            val ds = template.datastream(LIGHT)?.copy(name = id, liveKey = null, unit = "%", derived = Derivation(listOf(LIGHT), "test")) ?: return emptyList()
            return listOf(DerivedMetric(ds, label = LocalizedText.of(id), formula = { v, _ -> formula(v) }))
        }

        override fun rowChecks(template: BoardTemplate): List<RowCheck> = listOfNotNull(flags).map { run ->
            object : RowCheck {
                override val id = this@Faulty.id
                override val columns = listOf(LIGHT)
                override val judged = setOf(LIGHT)
                override fun flags(timeMs: LongArray, values: List<RowValues>) = run(timeMs.size)
            }
        }
    }

    /** The families of [faulty] beside air, over one day built twice. [body] sees the day after the first build. */
    private suspend fun withFamily(faulty: SensorFamily?, body: suspend Rig.() -> Unit) {
        val lines = mutableListOf<String>()
        val before = FamilyFaults.log
        FamilyFaults.log = { lines += it }
        Metrics.install(listOfNotNull(AirFamily, faulty))
        try {
            withRig(Rig()) {
                put("thing=$thing/day=2026-09-17/raw.parquet", board)
                assertEquals(1, deriver.deriveStale().daysRebuilt)
                assertNotNull(days.rows.single().dailyFile)
                assertEquals(0, deriver.deriveStale().daysRebuilt)
                assertEquals("$lines", if (faulty == null) 0 else 1, lines.size)
                assertTrue("$lines", lines.none { "secret" in it })
                body()
            }
        } finally {
            FamilyFaults.log = before
            AirFamily.install()
        }
    }

    /** The tiers without what the family with [id] adds. */
    private fun Days.without(id: String) = buckets.map { b -> b.copy(metrics = b.metrics - id) }

    @Test
    fun aFormulaThatThrowsCostsOnlyItsOwnValuesAndTheDayIsBuiltOnce() = runTest {
        var plain = emptyList<Bucket>()
        withFamily(null) { plain = days.buckets.toList() }
        withFamily(Faulty("faulty_all", formula = { error("secret $it") })) {
            assertEquals(105, days.dayPm25Rows())
            assertEquals(plain, days.buckets.toList())
        }
        // One bad row is one missing value, the other rows keep theirs.
        var calls = 0
        withFamily(Faulty("faulty_one", formula = { v -> if (calls++ == 3) error("secret $v") else v })) {
            assertEquals(plain, days.without("faulty_one"))
            val light = days.buckets.single { it.resolution == Resolution.DAY }.metrics
            assertEquals(light.getValue(LIGHT).n - 1, light.getValue("faulty_one").n)
        }
    }

    /** An [Error], such as a full memory, is no fault of the family. The day stays open and the next pass builds it whole. */
    @Test
    fun anErrorInAFamilyPassesOnAndTheNextPassBuildsTheDay() = runTest {
        val lines = mutableListOf<String>()
        val before = FamilyFaults.log
        FamilyFaults.log = { lines += it }
        try {
            for (inCheck in listOf(false, true)) {
                var full = true
                fun use() = if (full) throw Error("out of memory") else Unit
                val family = if (inCheck) Faulty("full_check", flags = { use(); IntArray(it) }) else Faulty("full_formula", formula = { use(); it })
                Metrics.install(listOf(AirFamily, family))
                withRig(Rig()) {
                    put("thing=$thing/day=2026-09-17/raw.parquet", board)
                    assertEquals("out of memory", assertFailsWith<Error> { deriver.deriveStale() }.message)
                    assertTrue(days.rows.isEmpty())
                    full = false
                    assertEquals(1, deriver.deriveStale().daysRebuilt)
                    val day = days.buckets.single { it.resolution == Resolution.DAY }.metrics
                    assertEquals(day.getValue(LIGHT).n, day.getValue(family.derivedUnits.keys.single()).n)
                    assertEquals(inCheck, dayFile(days.rows.single().epochDay).leaves.any { it.name == RowChecks.flagsColumn("full_check") })
                    assertEquals(0, deriver.deriveStale().daysRebuilt)
                }
            }
            assertEquals(emptyList<String>(), lines)
        } finally {
            FamilyFaults.log = before
            AirFamily.install()
        }
    }

    /** Rows a check failed on are not checked, so the day says nothing about them, as for a sensor without rules. */
    @Test
    fun aCheckThatFailsLeavesNoTraceOfAResultAndTheDayIsBuiltOnce() = runTest {
        var plain = emptyList<Bucket>()
        var columns = emptyList<String>()
        withFamily(null) {
            plain = days.buckets.toList()
            columns = dayFile(days.rows.single().epochDay).leaves.map { it.name }
        }
        val faults = mapOf<String, (Int) -> IntArray>("faulty_throws" to { error("secret") }, "faulty_short" to { IntArray(it - 1) { 1 } }, "faulty_long" to { IntArray(it + 1) { 1 } })
        for ((id, flags) in faults) {
            withFamily(Faulty(id, flags = flags)) {
                assertEquals(id, plain, days.without(id))
                assertTrue(id, days.buckets.any { id in it.metrics })
                val file = dayFile(days.rows.single().epochDay)
                assertEquals(id, columns, file.leaves.map { it.name })
                assertTrue(id, file.metadata.keyValueMetadata.none { id in it.key || id in it.value })
                assertTrue(RowChecks.FLAGS_COLUMN in columns)
            }
        }
    }

    /** #91. The air check id is in the signature of a day it reads, so a day derived before the check rebuilds once. */
    @Test
    fun aDayTheAirCheckReadsRebuildsOnceFromASignatureWithoutTheCheck() = runTest {
        withRig(Rig()) {
            put("thing=$thing/day=2026-09-17/raw.parquet", board)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            val sources = index.rows.value
            val checkId = AirQc.ID_PREFIX + QcRules.VERSION
            assertTrue(sources.all { DeriveSignature.sourceLine(it, CoreS3Files).endsWith(":q$checkId") })
            // The signature an install wrote before the check, the same source lines without their check id.
            val unchecked = signatureOf(DeriveSignature.VERSION, sources.map { DeriveSignature.sourceLine(it, CoreS3Files, RowChecks.NONE) })
            val current = days.rows.single()
            assertEquals(DeriveSignature.of(sources, CoreS3Files), current.sourceSignature)
            assertFalse(unchecked == current.sourceSignature)
            days.upsert(current.copy(sourceSignature = unchecked))
            writeManifest(current.epochDay, manifest(current.epochDay).copy(sourceSignature = unchecked))

            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertEquals(current.sourceSignature, days.rows.single().sourceSignature)
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    /** A day derived before its template resolved gains its metrics on the next derive, with no index pass. */
    @Test
    fun aTemplateThatResolvesAfterADayWasDerivedRebuildsThatDay() = runTest {
        var served: BoardTemplate? = null
        withRig(Rig(templates = FileTemplates { _, _ -> served })) {
            put("thing=$thing/day=2026-09-17/raw.parquet", board)
            val indexed = index.rows.value
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertNull(days.dayPm25Rows())

            served = coreS3Template
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertNotNull(days.dayPm25Rows())
            assertEquals(indexed, index.rows.value)
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    @Test
    fun everyDeriveEntryPointWaitsForAHistoryPassInFlight() = runTest {
        withRig(Rig()) {
            put("thing=$thing/day=2026-09-17/raw.parquet", board)
            val entries = listOf<Pair<String, suspend () -> Unit>>(
                "deriveStale" to { deriver.deriveStale() },
                "deriveAfterSync" to { deriver.deriveAfterSync(0) },
                "ensureDailyFiles" to { deriver.ensureDailyFiles() },
            )
            for ((entry, derive) in entries) {
                withContext(Dispatchers.Default) {
                    val inPass = CompletableDeferred<Unit>()
                    val endPass = CompletableDeferred<Unit>()
                    // A backfill or another derive holds the pass.
                    val other = launch { orchestrator.derivePass { inPass.complete(Unit); endPass.await() } }
                    inPass.await()
                    val waiting = launch { derive() }
                    assertNull("$entry waits for the pass in flight", withTimeoutOrNull(WAIT_MS) { waiting.join() })
                    endPass.complete(Unit)
                    other.join()
                    waiting.join()
                }
            }
            assertEquals(1, days.rows.size)
        }
    }

    @Test
    fun derivedReadsRequireAMatchingReceiptAndKeepOpenedBytesAcrossReplacement() = runTest {
        withRig(Rig()) {
            put("thing=$thing/day=2026-09-17/raw.parquet", board)
            deriver.deriveStale()
            val reader = DerivedDayReader(derived, days, CoreS3Files)
            val sources = index.rows.value
            val manifestPath = derived.manifestFile(thing, SEP_17)
            val validReceipt = text(manifestPath)!!
            reader.open(thing, SEP_17, sources)!!.close()

            // The day record keeps the old signature through file replacement. The manifest is the
            // receipt for the bytes at the path, so a missing or changed receipt forces raw reads.
            assertTrue(derived.files.delete(manifestPath))
            assertNull(reader.open(thing, SEP_17, sources))
            writeManifest(SEP_17, DailyManifest.decode(validReceipt).copy(sourceSignature = "another-build"))
            assertNull(reader.open(thing, SEP_17, sources))
            atomic.writeAtomically(manifestPath, "broken receipt".encodeToByteArray(), StorageClass.Rebuildable)
            assertNull(reader.open(thing, SEP_17, sources))
            atomic.writeAtomically(manifestPath, validReceipt.encodeToByteArray(), StorageClass.Rebuildable)
            val opened = reader.open(thing, SEP_17, sources)!!
            try {
                val tail = opened.readTail(4).toByteArray()
                atomic.writeAtomically(derived.dayFile(thing, SEP_17), ByteArray(32), StorageClass.Rebuildable)
                assertTrue(tail.contentEquals(opened.readTail(4).toByteArray()))
            } finally {
                opened.close()
            }
        }
    }

    @Test
    fun cacheSetupAndCommitFailuresKeepTiersAndRetryTheDailyFile() = runTest {
        for (failureStage in listOf("temp", "commit", "manifest")) {
            val tmp = newTestDir("cache-failure")
            var failing = true
            val delegate = platformAtomicFiles("$tmp/${AtomicFiles.TEMP_DIR}")
            val atomic = object : AtomicFiles by delegate {
                override fun createTemp(suffix: String): String {
                    if (failing && failureStage == "temp") throw IllegalStateException("temp unavailable")
                    return delegate.createTemp(suffix)
                }
                override fun commitReplace(from: String, to: String, cls: StorageClass) {
                    if (failing && failureStage == "commit") throw IllegalStateException("commit unavailable")
                    delegate.commitReplace(from, to, cls)
                }
                override fun writeAtomically(target: String, bytes: ByteArray, cls: StorageClass) {
                    if (failing && failureStage == "manifest") throw IllegalStateException("manifest unavailable")
                    delegate.writeAtomically(target, bytes, cls)
                }
            }
            withRig(Rig(tmp, atomic)) {
                put("thing=$thing/day=2026-09-17/raw.parquet", board)
                assertEquals(1, deriver.deriveStale().daysRebuilt)
                assertEquals(105, days.dayPm25Rows())
                assertNull(days.rows.single().dailyFile)
                assertTrue(failureStage, days.rows.single().sourceSignature.endsWith(":no-daily-file"))
                failing = false
                assertEquals(1, deriver.deriveStale().daysRebuilt)
                assertTrue(isDayFile(SEP_17))
                assertTrue(days.rows.single().dailyFile != null)
                assertEquals(0, deriver.deriveStale().daysRebuilt)
            }
        }
    }

    @Test
    fun aDayWithASourceThatFailsAfterItsRowsIsNeverCurrentAndTheNextPassReadsItAgain() = runTest {
        withRig(Rig()) {
            val first = "thing=$thing/year=2026/month=09/day=17/data_0930.parquet"
            put(first, board, 1)
            store.failsOnClose = first
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertNull("the day shows no row of a file that failed", days.dayPm25Rows())
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 2)
            repeat(2) {
                // The later file holds the same rows, and each counts once.
                assertEquals("every pass reads the day again", 1, deriver.deriveStale().daysRebuilt)
                assertEquals(105, days.dayPm25Rows())
                val day = days.rows.single()
                assertNull(day.dailyFile)
                assertFalse(day.sourceSignature == deriver.signature(index.rows.value))
                assertFalse(isDayFile(SEP_17))
                assertNull(DerivedDayReader(derived, days, CoreS3Files).open(thing, SEP_17, index.rows.value))
            }
            val partial = days.buckets.toList()

            store.failsOnClose = null
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertEquals(partial, days.buckets)
            assertTrue(isDayFile(SEP_17))
            assertEquals(deriver.signature(index.rows.value), days.rows.single().sourceSignature)
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    @Test
    fun aFailedRebuildOfAChangedDayLeavesNoOlderFileAndTheExportBringsItCurrent() = runTest {
        val tmp = newTestDir("changed-day")
        var failing = false
        val delegate = platformAtomicFiles("$tmp/${AtomicFiles.TEMP_DIR}")
        val atomic = object : AtomicFiles by delegate {
            override fun commitReplace(from: String, to: String, cls: StorageClass) {
                if (failing) throw IllegalStateException("commit unavailable")
                delegate.commitReplace(from, to, cls)
            }
        }
        withRig(Rig(tmp, atomic)) {
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertTrue(isDayFile(SEP_17))

            // A new file changes the day and its rebuild fails. The file of the older source set is gone.
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 2)
            failing = true
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertFalse(isDayFile(SEP_17))
            assertNull(text(derived.manifestFile(thing, SEP_17)))
            assertNull(days.rows.single().dailyFile)

            // The export brings the day current, with its tiers, before it lists the tree.
            failing = false
            assertEquals(1, deriver.ensureDailyFiles())
            assertTrue(isDayFile(SEP_17))
            assertEquals(2, days.rows.single().sourceFiles)
            assertEquals(2, manifest(SEP_17).sources.size)
            assertEquals(0, deriver.ensureDailyFiles())
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    @Test
    fun theExportRebuildsADayWhoseSourcesChangedAfterItsFileWasEvicted() = runTest {
        withRig(Rig()) {
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertTrue(derived.files.delete(derived.dayFile(thing, SEP_17)))
            // A new source arrives and no derive pass runs before the export.
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 2)
            assertEquals(1, deriver.ensureDailyFiles())
            assertTrue(isDayFile(SEP_17))
            assertEquals(2, manifest(SEP_17).sources.size)
            assertEquals(deriver.signature(index.rows.value), days.rows.single().sourceSignature)
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    @Test
    fun aDroppedDayKeepsItsRecordUntilItsFilesAreGone() = runTest {
        val tmp = newTestDir("drop-day")
        var refuse = false
        val delegate = derivedFileSystem(tmp)
        val files = object : DerivedFileSystem by delegate {
            override fun delete(path: String): Boolean = if (refuse && path.endsWith(".manifest.json")) false else delegate.delete(path)
        }
        withRig(Rig(tmp, derivedFiles = files)) {
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            index.rows.value = emptyList()

            refuse = true
            assertEquals(0, deriver.deriveStale().daysRebuilt)
            assertEquals(listOf(SEP_17), days.rows.map { it.epochDay })

            refuse = false
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertTrue(days.rows.isEmpty())
            assertFalse(isDayFile(SEP_17))
            assertNull(text(derived.manifestFile(thing, SEP_17)))
        }
    }

    @Test
    fun theExportBuildsADayIndexedAfterTheLastPass() = runTest {
        withRig(Rig()) {
            // A thing no pass has derived yet, right after its first sync (#395).
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            assertEquals(1, deriver.ensureDailyFiles())
            assertTrue(isDayFile(SEP_17))
            assertEquals(1, manifest(SEP_17).sources.size)
            // Built with its tiers, as a pass would.
            assertEquals(listOf(SEP_17), days.rows.map { it.epochDay })
            assertTrue(days.buckets.isNotEmpty())

            // A thing with derived days gains a new day before the next pass.
            put("thing=$thing/year=2026/month=09/day=08/data_2015.parquet", "device/v2-lz4-4rows-dated.parquet", 2)
            assertEquals(1, deriver.ensureDailyFiles())
            assertTrue(isDayFile(SEP_08))
            assertEquals("the pass finds both days current", 0, deriver.deriveStale().daysRebuilt)
        }
    }

    @Test
    fun theExportDropsADayWithNoSourceLeft() = runTest {
        withRig(Rig()) {
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            // Every source of the day leaves the index and no pass runs before the export (#395).
            index.rows.value = emptyList()

            assertEquals(0, deriver.ensureDailyFiles())
            assertFalse(isDayFile(SEP_17))
            assertNull(text(derived.manifestFile(thing, SEP_17)))
            assertTrue(days.rows.isEmpty())
            assertTrue(days.buckets.isEmpty())
        }
    }

    @Test
    fun aRebuildOverTheQuotaEvictsTheOldestDayFile() = runTest {
        withRig(Rig()) {
            put("thing=$thing/year=2026/month=09/day=08/data_2015.parquet", "device/v2-lz4-4rows-dated.parquet", 1)
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 2)
            assertEquals(2, deriver.deriveStale().daysRebuilt)
            val total = listOf(SEP_08, SEP_17).sumOf { derived.files.readBytes(derived.dayFile(thing, it), MAX_READ)!!.size.toLong() }

            // Both days go stale and the quota now holds one byte less than their files.
            for (day in days.rows.toList()) days.upsert(day.copy(sourceSignature = "old"))
            quotaBytes = total - 1
            assertEquals(2, deriver.deriveStale().daysRebuilt)

            // The pass trims the quota, and the day written first goes. Its manifest stays, so a read rebuilds it.
            assertFalse(isDayFile(SEP_08))
            assertTrue(isDayFile(SEP_17))
            assertNotNull(text(derived.manifestFile(thing, SEP_08)))
        }
    }

    /** A rule change makes every day stale. The quota is applied after each batch, and a waiting pass runs before the next. */
    @Test
    fun aLongRebuildTrimsTheQuotaAndLetsOtherPassesInBetweenItsBatches() = runTest {
        var trims = 0
        var rebuiltWhenLetIn = -1
        var other: Job? = null
        var rig: Rig? = null
        val one = Rig(onQuota = {
            trims++
            val r = rig
            if (r != null && other == null) {
                other = launch(Dispatchers.Default, start = CoroutineStart.UNDISPATCHED) {
                    r.orchestrator.derivePass { rebuiltWhenLetIn = r.days.rows.count { it.sourceSignature != "old" } }
                }
            }
        })
        withRig(one) {
            put("thing=$thing/year=2026/month=09/day=08/data_2015.parquet", "device/v2-lz4-4rows-dated.parquet", 1)
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 2)
            assertEquals(2, deriver.deriveStale().daysRebuilt)
            for (day in days.rows.toList()) days.upsert(day.copy(sourceSignature = "old"))
            trims = 0
            rig = one
            val result = deriver.deriveStale()
            other?.join()
            assertEquals(2, result.daysChecked)
            assertEquals(2, result.daysRebuilt)
            assertEquals(2, trims)
            assertEquals("the other pass ran after one day, not after both", 1, rebuiltWhenLetIn)
        }
    }

    @Test
    fun deriverRebuildsADayOnlyWhenItsSourceSetChanges() = runTest {
        withRig(Rig()) {
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            put("thing=$thing/unsynced/boot=x/data_unsynced_x_0-89-0.parquet", "device/v2-none-90rows-unsynced.parquet", 2)

            val first = deriver.deriveStale()
            assertEquals(1, first.daysChecked)
            assertEquals(1, first.daysRebuilt)
            assertEquals(105L, first.rowsAggregated)
            // 2 x 15 min + 1 h + 1 day.
            assertEquals(4, days.buckets.map { it.resolution to it.startEpochS }.distinct().size)
            val metrics = days.buckets.flatMap { it.metrics.keys }.toSet()
            assertTrue(AirMetrics.PM25.id in metrics && "light_ch0_raw" in metrics && AirMetrics.HUMIDITY.id !in metrics)
            assertEquals(1, days.rows.size)
            // The derived daily file exists, reads back with our own reader and carries the manifest index column.
            assertTrue(isDayFile(SEP_17))
            assertTrue(derived.dayFile(thing, SEP_17).endsWith("/day=2026-09-17.parquet"))
            val daily = dayFile(SEP_17)
            assertEquals(105L, daily.numRows)
            assertEquals(1, daily.rowGroupCount) // 09:42 to 09:59Z is one UTC hour
            assertEquals(37, daily.leaves.size) // 35 + source_file_index + qc_flags
            // The air check of #91 read the rows, its flags sit beside the raw columns.
            assertEquals(105, daily.readColumn(RowChecks.FLAGS_COLUMN).size)
            assertEquals(AirQc.ID_PREFIX + QcRules.VERSION, daily.metadata.keyValueMetadata[RowChecks.CHECKS_KEY])
            assertEquals(ParquetLogicalType.TimeUnit.MICROS, daily.leaf("event_time_utc_us").timestampUtcUnit)
            // A day file never carries the contract key an indexer reads.
            assertTrue(OpenSensorFooter.KEY !in daily.metadata.keyValueMetadata)
            assertTrue(daily.metadata.keyValueMetadata.keys.none(LegacyFooterKeys::isLegacy))
            assertTrue(daily.metadata.keyValueMetadata["complete"] in setOf("true", "false"))
            assertTrue(text(derived.manifestFile(thing, SEP_17))!!.contains("\"rows_used\":105"))
            assertEquals("day=2026-09-17.parquet", days.rows.single().dailyFile?.substringAfterLast('/'))
            saveSample("derived-day", SEP_17)

            assertEquals(0, deriver.deriveStale().daysRebuilt)

            // An evicted day file is a cache miss (#61). A derive pass does not rebuild it, so the quota
            // never makes passes churn, and the export rebuilds it when it reads the tree.
            assertTrue(derived.files.delete(derived.dayFile(thing, SEP_17)))
            assertEquals(0, deriver.deriveStale().daysRebuilt)
            assertFalse(isDayFile(SEP_17))
            assertEquals(1, deriver.ensureDailyFiles())
            assertEquals(105L, dayFile(SEP_17).numRows)
            assertEquals(0, deriver.ensureDailyFiles())
            assertEquals(0, deriver.deriveStale().daysRebuilt)

            // A second file for the same day, the same bytes under another name and CRC, changes the signature.
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 3)
            val third = deriver.deriveStale()
            assertEquals(1, third.daysRebuilt)
            assertEquals(210L, third.rowsAggregated) // rows read
            // Rows counted skip duplicates of the same boot and sequence, like the daily file.
            assertEquals(105, days.dayPm25Rows())
            assertEquals(2, days.rows.single().sourceFiles)
            assertEquals(105L, dayFile(SEP_17).numRows)
            assertTrue(text(derived.manifestFile(thing, SEP_17))!!.contains("\"rows_used\":0"))

            // A second real file (the full 10:00 to 10:29Z window, 180 rows) joins the day. 285 rows in two UTC hours, two row groups.
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", "device/v3-board-2rg-180rows.parquet", 4)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            val twoWindows = dayFile(SEP_17)
            assertEquals(285L, twoWindows.numRows)
            assertEquals(2, twoWindows.rowGroupCount)
            assertEquals(listOf(105L, 180L), twoWindows.metadata.rowGroups.map { it.numRows })
            val seq = twoWindows.readColumn("sequence") as ColumnValues.Int32
            for (i in 1 until seq.size) assertEquals("contiguous across the two device files", seq.values[i - 1] + 1, seq.values[i])
            assertEquals(285, days.dayPm25Rows())
            saveSample("derived-day-two-windows", SEP_17)

            // Removing every dated file removes the day's tiers.
            index.rows.value = index.rows.value.filter { "day=17" !in it.name }
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertTrue(days.buckets.isEmpty())
            assertTrue(days.rows.isEmpty())
            assertFalse(isDayFile(SEP_17))
        }
    }

    @Test
    fun aPostSyncPassRebuildsOnlyTouchedDaysAndHandsOlderStaleDaysToTheBackfill() = runTest {
        var backfills = 0
        withRig(Rig(backfill = { backfills++ })) {
            put("thing=$thing/year=2026/month=09/day=08/data_2015.parquet", "device/v2-lz4-4rows-dated.parquet", 1)
            put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 2)
            assertEquals(2, deriver.deriveStale().daysRebuilt)

            // The 09-08 tiers go stale without a sync (an older derive version), then a sync adds a 09-17 file.
            days.upsert(days.rows.single { it.epochDay == SEP_08 }.copy(sourceSignature = "old"))
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 3, syncedAt = 100)

            val afterSync = deriver.deriveAfterSync(sinceEpochMs = 100)
            assertEquals(1, afterSync.daysRebuilt)
            assertEquals(1, afterSync.daysDeferred)
            assertEquals(1, backfills)
            assertEquals(2, days.rows.single { it.epochDay == SEP_17 }.sourceFiles)
            assertEquals("old", days.rows.single { it.epochDay == SEP_08 }.sourceSignature)

            // Nothing arrived since. No work and no backfill request.
            assertEquals(0, deriver.deriveAfterSync(sinceEpochMs = 200).daysChecked)
            assertEquals(1, backfills)

            // The backfill pass picks up the deferred day.
            val backfill = deriver.deriveStale()
            assertEquals(1, backfill.daysRebuilt)
            assertEquals(0, backfill.daysDeferred)
            assertTrue(days.rows.single { it.epochDay == SEP_08 }.sourceSignature != "old")
        }
    }

    /** The thing check of the index reads an older footer too, though History trusts nothing else in it. */
    @Test
    fun anOlderFileOfAnotherThingStaysOutOfHistory() = runTest {
        withRig(Rig()) {
            val old = oldFixtureBytes("parquet/$board")
            assertEquals(null, ParquetFile.wrap(old).metadata.footer)
            suspend fun errorAs(owner: String): String? =
                repair.indexed(ArchiveRecord(owner, "readings.parquet", 1, 1, "s", 1, "d"), { ByteArrayReader(old) }).indexError
            assertEquals(null, errorAs(fixtureThing("parquet/$board")))
            assertTrue(errorAs("other").orEmpty().contains("another thing"))
        }
    }

    /** History keeps a day an older app built while a file waits for its index, but no export shares it. */
    @Test
    fun aKeptDayOfAnOlderBuilderIsNotShared() = runTest {
        withRig(Rig()) {
            val indexed = put("thing=$thing/day=2026-09-17/raw.parquet", board)
            deriver.deriveStale()
            index.put(indexed.copy(indexedAtEpochMs = null))
            deriver.ensureDailyFiles()
            assertTrue(isDayFile(SEP_17))
            val day = ArchiveLayout.derivedDayPath(thing, SEP_17)
            val listed = listOf(day, ArchiveLayout.derivedManifestPath(thing, SEP_17), ArchiveLayout.derivedDayPath(thing, SEP_08))
                .map { ExportEntry(it, 1) { error("not opened") } }
            assertEquals("a current day is shared, with or without a manifest", listed, derived.shareable(listed))

            writeManifest(SEP_17, manifest(SEP_17).copy(builder = "opensensor.space shared derived-v4"))
            assertEquals(listOf(listed.last()), derived.shareable(listed))
            assertTrue(isDayFile(SEP_17))
        }
    }

    /** A file still waiting for its index keeps the days it held, a file that failed to index gives them up. */
    @Test
    fun aDayAWaitingFileHoldsStaysAndAFailedFileDropsIt() = runTest {
        withRig(Rig()) {
            val indexed = put("thing=$thing/day=2026-09-17/raw.parquet", board)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            index.put(indexed.copy(indexedAtEpochMs = null))
            // The export path keeps a day a waiting file holds, by the same rule as the pass (#395).
            deriver.ensureDailyFiles()
            assertEquals(listOf(SEP_17), days.rows.map { it.epochDay })
            assertTrue(isDayFile(SEP_17))
            deriver.deriveStale()
            assertEquals(listOf(SEP_17), days.rows.map { it.epochDay })
            assertTrue(isDayFile(SEP_17))
            index.put(indexed.copy(indexError = "unreadable"))
            deriver.deriveStale()
            assertTrue(days.rows.isEmpty())
            assertFalse(isDayFile(SEP_17))
        }
    }

    /** After a phone transfer that brought the database without the files, the averages can be the last copy. */
    @Test
    fun theAveragesOfADayStayWhileItsRecordingIsMissing() = runTest {
        withRig(Rig()) {
            val alone = put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            val averages = days.buckets.toList()
            store.files.clear()

            assertEquals(1, sweep().dropped)
            assertTrue(index.rows.value.isEmpty())
            deriver.deriveStale()
            deriver.ensureDailyFiles()
            assertEquals(averages, days.buckets)
            assertTrue(isDayFile(SEP_17))

            // Another recording of that day arrives. A build without the missing one would lose its readings.
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 2)
            deriver.deriveStale()
            deriver.ensureDailyFiles()
            assertEquals(averages, days.buckets)

            // The sensor still had it. The day is built from both and is an ordinary day again.
            put(alone.name, board, 1)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertEquals(2, days.rows.single().sourceFiles)
            assertEquals(deriver.signature(index.rows.value), days.rows.single().sourceSignature)
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    @Test
    fun aDayWithOneOfItsRecordingsMissingKeepsTheReadingsOfBoth() = runTest {
        withRig(Rig()) {
            val gone = put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 2)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            val averages = days.buckets.toList()
            store.files.remove(gone.key)

            assertEquals(1, sweep().dropped)
            assertEquals(0, deriver.deriveStale().daysRebuilt)
            assertEquals(0, deriver.ensureDailyFiles())
            assertEquals(averages, days.buckets)
            assertEquals(2, days.rows.single().sourceFiles)
        }
    }

    /** A sync can start a pass before the sweep saw the missing file, and an app update makes every day stale. */
    @Test
    fun aStaleDayIsNotBuiltWithoutARecordingThatIsMissing() = runTest {
        for (pass in listOf("pass", "export")) {
            withRig(Rig()) {
                val gone = put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
                assertEquals(1, deriver.deriveStale().daysRebuilt)
                val averages = days.buckets.toList()
                days.upsert(days.rows.single().copy(sourceSignature = "old"))
                val bytes = store.files.remove(gone.key)!!

                if (pass == "pass") deriver.deriveStale() else deriver.ensureDailyFiles()
                assertEquals(pass, averages, days.buckets)
                assertTrue(pass, isDayFile(SEP_17))

                store.files[gone.key] = bytes
                assertEquals(pass, 1, deriver.deriveStale().daysRebuilt)
                assertEquals(pass, deriver.signature(index.rows.value), days.rows.single().sourceSignature)
            }
        }
    }

    /** Files 0930 and 1000 of one day, the first gone from the phone and swept. */
    private suspend fun Rig.lostOne(): List<Bucket> {
        val gone = put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
        put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 2)
        assertEquals(1, deriver.deriveStale().daysRebuilt)
        store.files.remove(gone.key)
        assertEquals(1, sweep().dropped)
        return days.buckets.toList()
    }

    private fun Rig.names() = index.rows.value.mapTo(HashSet()) { it.name }

    @Test
    fun newReadingsBuildTheDayOnceTheSensorNoLongerHasItsMissingRecording() = runTest {
        for (pass in listOf("pass", "export")) {
            withRig(Rig()) {
                val averages = lostOne()
                put("thing=$thing/year=2026/month=09/day=17/data_1100.parquet", board, 3, syncedAt = Long.MAX_VALUE)
                // The sensor still names it, so it is fetched again and the day waits.
                deriver.releaseUnlisted(thing, names() + "thing=$thing/year=2026/month=09/day=17/data_0930.parquet")
                assertEquals(pass, 0, deriver.deriveStale().daysRebuilt)
                assertEquals(pass, averages, days.buckets)

                deriver.releaseUnlisted(thing, names())
                assertEquals(pass, 1, if (pass == "pass") deriver.deriveStale().daysRebuilt else deriver.ensureDailyFiles())
                assertEquals(pass, deriver.signature(index.rows.value), days.rows.single().sourceSignature)
                assertEquals(pass, 2, days.rows.single().sourceFiles)
                assertEquals(pass, 0, deriver.deriveStale().daysRebuilt)
            }
        }
    }

    @Test
    fun aDayWithoutNewReadingsKeepsItsLastCopyWhenTheSensorLostTheRecording() = runTest {
        withRig(Rig()) {
            val averages = lostOne()
            deriver.releaseUnlisted(thing, names())
            assertEquals(0, deriver.deriveStale().daysRebuilt)
            assertEquals(0, deriver.ensureDailyFiles())
            assertEquals(averages, days.buckets)
            assertEquals(2, days.rows.single().sourceFiles)
        }
    }

    /** A family raises its version, as the air family did. No signature may cost a day its last copy. */
    @Test
    fun aChangedSignatureAloneNeverBuildsADayWhoseRecordingIsMissing() = runTest {
        fun install(version: Int) = Metrics.install(listOf(AirFamily, Doubled(LIGHT, derivedVersion = version)))
        try {
            install(1)
            withRig(Rig()) {
                val name = "thing=$thing/year=2026/month=09/day=17/data_0930.parquet"
                val averages = lostOne()
                val before = deriver.signature(index.rows.value)
                suspend fun assertKept() {
                    assertEquals(0, deriver.deriveStale().daysRebuilt)
                    assertEquals(0, deriver.ensureDailyFiles())
                    assertEquals(averages, days.buckets)
                    assertEquals(2, days.rows.single().sourceFiles)
                }

                install(2)
                assertFalse(before == deriver.signature(index.rows.value))
                assertKept()
                // Also once the sensor lost the recording, while nothing newer came.
                deriver.releaseUnlisted(thing, names())
                assertKept()

                // Back on the phone, the day is built by the new version.
                put(name, board, 1, syncedAt = Long.MAX_VALUE)
                assertEquals(1, deriver.deriveStale().daysRebuilt)
                assertEquals(deriver.signature(index.rows.value), days.rows.single().sourceSignature)
                assertEquals(0, deriver.deriveStale().daysRebuilt)
            }
        } finally {
            AirFamily.install()
        }
    }

    /** As before, a removal in Settings that leaves a day with no recording takes its averages too. */
    @Test
    fun aRemovalThatEmptiesAWaitingDayDropsIt() = runTest {
        withRig(Rig()) {
            val averages = lostOne()
            val left = index.rows.value.single()
            assertEquals(0, deriver.deriveAfterRemoval(mapOf(thing to setOf(SEP_17))).daysRebuilt)
            assertEquals(averages, days.buckets)

            index.remove(left.key)
            store.files.remove(left.key)
            assertEquals(0, deriver.deriveStale().daysRebuilt)
            assertEquals(1, deriver.deriveAfterRemoval(mapOf(thing to setOf(SEP_17))).daysRebuilt)
            assertTrue(days.rows.isEmpty())
            assertTrue(days.buckets.isEmpty())
            assertFalse(isDayFile(SEP_17))
        }
    }

    /** An app update can open a row for a new index pass, and then it no longer says which days it is on. */
    @Test
    fun aMissingRecordingWithoutATimeHoldsNoDay() = runTest {
        withRig(Rig()) {
            val gone = put("thing=$thing/year=2026/month=09/day=17/data_0930.parquet", board, 1)
            put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 2)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            index.put(gone.copy(indexedAtEpochMs = null, utcRows = null, firstUtcNs = null, lastUtcNs = null))
            store.files.remove(gone.key)

            assertEquals(1, sweep().dropped)
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertEquals(1, days.rows.single().sourceFiles)
        }
    }

    @Test
    fun aClockReceiptIsKeptAndDatesNoFile() = runTest {
        withRig(Rig()) {
            val before = put("thing=$thing/unsynced/boot=e452563e96c72ca057a48924550779b6/raw.parquet", "device/v1-none-64rows-unsynced.parquet")
            val original = store.files.values.single().copyOf()
            deriver.persistClockAnchor(thing, "e452563e96c72ca057a48924550779b6", MIDNIGHT_NS, 7_000_000L)

            val anchor = anchors.anchors(thing).single()
            assertEquals("e452563e96c72ca057a48924550779b6", anchor.boot)
            assertEquals(MIDNIGHT_NS, anchor.utcNs)
            assertEquals(7_000_000L, anchor.monoUs)
            // A file without UTC is in no day. Only the board dates a row (firmware decision 0008).
            assertEquals(0, deriver.deriveStale().daysChecked)
            assertEquals(before, index.rows.value.single())
            assertTrue(days.rows.isEmpty())
            assertTrue(days.buckets.isEmpty())
            assertTrue(store.files.values.single().contentEquals(original))
        }
    }

    /**
     * The update to the lean columns on a phone that holds a day of an older firmware. The tier rows under
     * the old column names are a cache, so the day rebuilds without them, and none of their values comes
     * back under a new name. The file itself, the only copy of the readings, stays as it was.
     */
    @Test
    fun tierRowsUnderOldColumnNamesGoAndTheirFileStays() = runTest {
        withRig(Rig(templates = FileTemplates.BUNDLED)) {
            val old = oldFixtureBytes("parquet/$board")
            val name = "thing=$thing/year=2026/month=09/day=17/data_0930.parquet"
            put(name, board, bytes = old.copyOf())
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            val current = days.rows.single()
            // What the app before this version left in Room.
            val stale = days.buckets.map { it.copy(metrics = mapOf("pm25_atmospheric_ug_m3" to MetricAgg(105, 9f, 1f, 20f, 0))) }
            days.buckets.clear()
            days.buckets += stale
            days.upsert(current.copy(sourceSignature = signatureOf(DeriveSignature.VERSION - 1, listOf("$name:1:e::t-"))))

            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertEquals(emptySet<String>(), days.buckets.flatMap { it.metrics.keys }.toSet())
            assertEquals("the rows still count", 105, days.buckets.first { it.resolution == Resolution.DAY }.rows)
            assertEquals(105L, dayFile(SEP_17).numRows)
            assertTrue(store.files.values.single().contentEquals(old))
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    /** A file of [rows] rows on [epochDay] with [columns] float columns behind its time. */
    private fun plainFile(epochDay: Long, rows: Int, columns: Int, lastSecond: Long = (rows - 1L) % 3_600L, firstSequence: Long = 1L, text: Int = 0): ByteArray {
        val sink = MemorySink()
        val header = listOf(ParquetWriter.Column(ParquetIndexer.SEQ, ParquetType.INT64), ParquetWriter.Column(UtcColumns.EVENT_US, ParquetType.INT64, timestampUtc = ParquetLogicalType.TimeUnit.MICROS))
        val note = if (text > 0) listOf(ParquetWriter.Column("note", ParquetType.BYTE_ARRAY, utf8 = true)) else emptyList()
        val writer = ParquetWriter(sink, header + List(columns) { ParquetWriter.Column("c$it", ParquetType.FLOAT) } + note, keyValueMetadata = coreS3Footer(thing = thing))
        // Many rows share a second, so all of them stay in one hour.
        val seconds = LongArray(rows) { if (it == rows - 1) lastSecond else it % 3_600L }
        val one = ColumnValues.Float32(FloatArray(rows), null)
        writer.begin()
        writer.rowGroup(
            listOf(ColumnValues.Int64(LongArray(rows) { firstSequence + it }, null), ColumnValues.Int64(LongArray(rows) { (epochDay * DAY_S + seconds[it]) * 1_000_000L }, null)) + List(columns) { one } +
                note.map { ColumnValues.Binary(IntArray(rows + 1) { it * text }, ByteArray(rows * text) { 'a'.code.toByte() }, null) },
        )
        writer.finish()
        return sink.toByteArray()
    }

    /** The time of the tiers is spent once, and the day is refused before its hour is built. */
    private suspend fun Rig.assertRefusedOnce() {
        assertEquals(1, deriver.deriveStale().daysRebuilt)
        assertTrue(days.get(thing, SEP_08)!!.isTooLarge)
        assertFalse(isDayFile(SEP_08))
        assertEquals(0, deriver.deriveStale().daysRebuilt)
    }

    /** Under the limits of rows and of columns, and 495 MB as one table. */
    @Test
    fun manyRowsInOneFileAndManyColumnsInAnotherAreRefused() = runTest {
        withRig(Rig()) {
            put("rows.parquet", board, bytes = plainFile(SEP_08, rows = 100_000, columns = 0))
            put("wide.parquet", board, bytes = plainFile(SEP_08, rows = 1, columns = 990, lastSecond = 1, firstSequence = 200_000))
            assertRefusedOnce()
        }
    }

    /** Two reads, the second one without the damaged file. Asking whether the rest is too large would take two more. */
    @Test
    fun aSmallDayWithAnUnreadableSourceIsNotReadOnceMore() = runTest {
        withRig(Rig()) {
            val good = put("good.parquet", board, bytes = plainFile(SEP_08, rows = 50, columns = 5))
            store.failsOnClose = put("bad.parquet", board, bytes = plainFile(SEP_08, rows = 5, columns = 1, lastSecond = 9, firstSequence = 300_000)).name
            deriver.deriveStale()
            assertFalse(days.get(thing, SEP_08)!!.isTooLarge)
            assertEquals(50, days.get(thing, SEP_08)!!.rows)
            assertEquals(2, store.opened.count { it == good.name })
        }
    }

    @Test
    fun theLargestRealDaysAreClearlySmall() {
        assertTrue(DayLimits.clearlySmall(rows = 8_640, columns = 88, files = 97))
        assertFalse(DayLimits.clearlySmall(rows = 86_400, columns = 88, files = 97))
        assertFalse(DayLimits.clearlySmall(rows = 1, columns = 1_001, files = 1))
        assertFalse(DayLimits.clearlySmall(rows = Long.MAX_VALUE / 100, columns = 1, files = 1))
    }

    /** The day is named as too large although a source fails, and only that source is read again. */
    @Test
    fun aRefusedDayWithAnUnreadableSourceIsMarkedAndComesBackWithIt() = runTest {
        withRig(Rig()) {
            put("rows.parquet", board, bytes = plainFile(SEP_08, rows = 100_000, columns = 0))
            val wide = put("wide.parquet", board, bytes = plainFile(SEP_08, rows = 1, columns = 990, lastSecond = 1, firstSequence = 200_000))
            val bad = put("bad.parquet", board, bytes = plainFile(SEP_08, rows = 5, columns = 1, lastSecond = 9, firstSequence = 300_000))
            store.failsOnClose = bad.name
            assertRefusedOnce()
            assertEquals(100_001, days.get(thing, SEP_08)!!.rows)
            store.opened.clear()
            assertEquals(0, deriver.deriveStale().daysRebuilt)
            assertEquals(0, deriver.ensureDailyFiles())
            assertEquals(setOf(bad.name), store.opened.toSet())

            store.failsOnClose = null
            assertRefusedOnce()
            assertEquals("its rows are in the averages now", 100_006, days.get(thing, SEP_08)!!.rows)
            store.opened.clear()
            assertEquals(0, deriver.deriveStale().daysRebuilt)
            assertTrue(store.opened.isEmpty())

            // A day under the limits with an unreadable source is still retried as before.
            index.remove(wide.key)
            store.failsOnClose = bad.name
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertFalse(days.get(thing, SEP_08)!!.isTooLarge)
            store.failsOnClose = null
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertTrue(isDayFile(SEP_08))
        }
    }

    /** Each file is a few KB and holds 2 MB of text, so only the decoded size tells. */
    @Test
    fun manySmallFilesOfTextInOneSlotAreRefused() = runTest {
        withRig(Rig()) {
            repeat(99) { n ->
                val bytes = plainFile(SEP_08, rows = 1_000, columns = 0, firstSequence = 1L + n * 1_000L, text = 2_000)
                assertTrue("${bytes.size}", bytes.size < 40_000)
                put("text-$n.parquet", board, bytes = bytes)
            }
            assertRefusedOnce()
        }
    }

    /** Each hour is small, but its longest text stays for the footer of the day. */
    @Test
    fun oneLongTextInEachHourIsRefused() = runTest {
        withRig(Rig()) {
            repeat(24) { n -> put("long-$n.parquet", board, bytes = plainFile(SEP_08, rows = 1, columns = 0, lastSecond = n * 3_600L, firstSequence = 1L + n, text = 1_000_000)) }
            assertRefusedOnce()
        }
    }

    /** Two small files, one with many rows and one with many columns, give more than the limit in one hour. */
    @Test
    fun aDayTooLargeToGatherKeepsItsTiersAndIsNotTriedAgain() = runTest {
        withRig(Rig()) {
            put("thing=$thing/day=2026-09-17/raw.parquet", board)
            put("rows.parquet", board, bytes = plainFile(SEP_08, rows = 50_000, columns = 0))
            put("wide.parquet", board, bytes = plainFile(SEP_08, rows = 1, columns = 1_990, lastSecond = 1))

            assertEquals(2, deriver.deriveStale().daysRebuilt)
            val refused = days.get(thing, SEP_08)!!
            assertTrue(refused.isTooLarge)
            assertNull(refused.dailyFile)
            assertFalse(isDayFile(SEP_08))
            assertTrue(days.buckets.any { it.startEpochS >= SEP_08 * DAY_S && it.startEpochS < (SEP_08 + 1) * DAY_S })
            assertTrue("the other day is built", isDayFile(SEP_17))

            assertEquals(0, deriver.deriveStale().daysRebuilt)
            assertEquals(0, deriver.ensureDailyFiles())
            assertEquals("the export does not try it again either", refused, days.get(thing, SEP_08))

            index.remove(ArchiveKey(thing, "wide.parquet"))
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertFalse(days.get(thing, SEP_08)!!.isTooLarge)
            assertTrue(isDayFile(SEP_08))
        }
    }

    @Test
    fun aDayWithTooManyRowsOpensNoFileAndLosesItsOldTiers() = runTest {
        withRig(Rig()) {
            put("thing=$thing/day=2026-09-17/raw.parquet", board)
            put("a.parquet", board, bytes = plainFile(SEP_08, rows = 5, columns = 1))
            assertEquals(2, deriver.deriveStale().daysRebuilt)
            assertTrue(isDayFile(SEP_08))

            // A read of it would fail, and a day with a source that failed is not marked as too large.
            val more = put("b.parquet", board, bytes = plainFile(SEP_08, rows = 5, columns = 1))
            index.put(more.copy(rows = DayLimits.MAX_ROWS))
            store.failsOnClose = more.name
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertTrue(days.get(thing, SEP_08)!!.isTooLarge)
            assertFalse(isDayFile(SEP_08))
            assertTrue(days.buckets.none { it.startEpochS < SEP_17 * DAY_S })
            assertTrue(isDayFile(SEP_17))
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    @Test
    fun countsThatOverflowDoNotHideATooLargeDay() = runTest {
        withRig(Rig()) {
            for (name in listOf("a.parquet", "b.parquet")) index.put(put(name, board, bytes = plainFile(SEP_08, rows = 5, columns = 1)).copy(rows = Long.MAX_VALUE))
            assertEquals(1, deriver.deriveStale().daysRebuilt)
            assertTrue(days.get(thing, SEP_08)!!.isTooLarge)
            assertEquals(0, deriver.deriveStale().daysRebuilt)
        }
    }

    /** The limits came without a new derive version, so only a day above them is looked at again. */
    @Test
    fun aDayBuiltBeforeTheRowLimitIsRefusedWithoutReadingAFile() = runTest {
        for (export in listOf(false, true)) {
            withRig(Rig()) {
                put("thing=$thing/day=2026-09-17/raw.parquet", board)
                val large = put("a.parquet", board, bytes = plainFile(SEP_08, rows = 5, columns = 1))
                assertEquals(2, deriver.deriveStale().daysRebuilt)
                val other = days.get(thing, SEP_17)
                // The count is not part of the signature, so the record stays that of a built day.
                index.put(large.copy(rows = DayLimits.MAX_ROWS + 1))
                store.failsOnClose = large.name
                if (export) deriver.ensureDailyFiles() else assertEquals(1, deriver.deriveStale().daysRebuilt)
                assertTrue(days.get(thing, SEP_08)!!.isTooLarge)
                assertFalse(isDayFile(SEP_08))
                assertTrue(days.buckets.none { it.startEpochS < SEP_17 * DAY_S })
                assertEquals("the other day stays as it was", other, days.get(thing, SEP_17))
                assertEquals(0, deriver.deriveStale().daysRebuilt)
            }
        }
    }

    @Test
    fun aDayBuiltBeforeAnotherLimitIsRefusedOnceItsFileIsGone() = runTest {
        withRig(Rig()) {
            put("thing=$thing/day=2026-09-17/raw.parquet", board)
            put("a.parquet", board, bytes = plainFile(SEP_08, rows = 1, columns = DayLimits.MAX_COLUMNS + 1, lastSecond = 1))
            deriver.deriveStale()
            val refused = days.get(thing, SEP_08)!!
            if (!refused.isTooLarge) error("the test needs a day over a limit")
            // As an app without the limits left it, and the files of both days evicted since.
            assertTrue(derived.files.delete(derived.dayFile(thing, SEP_17)))
            val sources = index.observeThing(thing).first().filter { it.name == "a.parquet" }
            days.upsert(refused.copy(sourceSignature = deriver.signature(sources), dailyFile = "derived/v1/$thing/day=2026-09-08.parquet"))
            // A database error on that day is logged, and the export goes on with the next one.
            days.failsOnReplace = SEP_08
            assertEquals(1, deriver.ensureDailyFiles())
            assertTrue(isDayFile(SEP_17))
            assertFalse(days.get(thing, SEP_08)!!.isTooLarge)
            assertTrue(lines.any { it.startsWith("daily file retry needed") })

            days.failsOnReplace = null
            assertEquals(0, deriver.ensureDailyFiles())
            assertTrue(days.get(thing, SEP_08)!!.isTooLarge)
        }
    }

    /** A sync takes any verified file, so one with a wrong time must not stand for each day of centuries. */
    @Test
    fun aFileOfCenturiesBuildsOnlyItsTwoEnds() = runTest {
        withRig(Rig()) {
            val centuries = 85_000L
            put("long.parquet", board, bytes = plainFile(SEP_08, rows = 2, columns = 1, lastSecond = centuries * DAY_S))
            val result = deriver.deriveStale()
            assertEquals(2, result.daysChecked)
            assertEquals(listOf(SEP_08, SEP_08 + centuries), days.rows.map { it.epochDay }.sorted())
            assertEquals(listOf(1, 1), days.rows.map { it.rows })
            assertEquals(0, deriver.deriveStale().daysRebuilt)
            deriver.ensureDailyFiles()
            assertEquals(listOf("a file spans 85001 days, only its first and last day are in History"), lines.filter { "spans" in it })
        }
    }

    private companion object {
        const val DAY_S = 86_400L
        const val LIGHT = "light_ch0_raw"
        const val MAX_READ = 64L * 1024 * 1024
        const val WAIT_MS = 2_000L
        const val SEP_08 = 20_704L // 2026-09-08
        const val SEP_17 = 20_713L // 2026-09-17

        /** Midnight UTC of 2026-09-09 plus a submillisecond fraction. */
        const val MIDNIGHT_NS = 1_788_912_000_123_456_000L
    }

    /** The recording at [first], under a footer of [version]. */
    private fun ofVersion(version: String, first: ByteArray = fixtureBytes("parquet/$board")): ByteArray = withCoreS3Dict(first, edit = {
        it.replace("\"version\":\"0.2.0\"", "\"version\":\"$version\"").replace("\"id\":\"thing-a\"", "\"id\":\"$thing\"")
    })

    @Test
    fun aRecordingOfAnotherFooterVersionStaysOutOfHistoryAndInTheArchive() = runTest {
        for (version in listOf("0.1.0", "0.3.0")) {
            withRig(Rig()) {
                val old = put("old.parquet", board, bytes = ofVersion(version))
                assertTrue(version, old.isOtherFormat)
                assertFalse(old.isIndexed || old.awaitsIndex || old.needsIndex)

                deriver.deriveStale()
                assertTrue(version, days.rows.isEmpty())
                assertTrue(version, days.buckets.isEmpty())
                // The file and its record are still there, and nothing opens it again.
                assertEquals(setOf(old.key), store.files.keys)
                assertEquals(listOf(old), index.rows.value)
                store.opened.clear()
                assertEquals(0, repair.backfill())
                deriver.deriveStale()
                assertEquals(0, deriver.ensureDailyFiles())
                assertEquals(listOf(old), index.rows.value)
            }
        }
    }

    @Test
    fun anOldRecordingNeverStopsTheOthersOfItsSensor() = runTest {
        withRig(Rig()) {
            put("old.parquet", board, bytes = ofVersion("0.1.0"))
            val current = put("current.parquet", board, bytes = ofVersion("0.2.0"))
            assertTrue(current.isIndexed)
            deriver.deriveStale()
            val day = days.rows.single()
            assertEquals(105, day.rows)
            assertEquals(105, days.dayPm25Rows())
            assertEquals(2, store.files.size)
        }
    }

    /** An older app indexed the recording and built its day. The step to this version reopens the record ([ArchiveRecord.awaitsIndex]). */
    @Test
    fun whatAnOlderAppDerivedFromAnOldRecordingStays() = runTest {
        withRig(Rig()) {
            val bytes = ofVersion("0.2.0")
            val before = put("old.parquet", board, bytes = bytes)
            deriver.deriveStale()
            val day = days.rows.single()
            val buckets = days.buckets.toList()
            assertTrue(buckets.isNotEmpty())

            store.files[before.key] = ofVersion("0.1.0")
            index.put(before.copy(indexedAtEpochMs = null))
            repair.backfillAll()
            val after = index.rows.value.single()
            assertTrue(after.isOtherFormat)
            assertEquals(before.firstUtcNs, after.firstUtcNs)
            assertNull(after.templateSha256)

            deriver.deriveStale()
            deriver.ensureDailyFiles()
            assertEquals(listOf(day), days.rows)
            assertEquals(buckets, days.buckets)
            assertTrue(isDayFile(day.epochDay))
        }
    }

    /** The app before could not read the footer of a new recording, so its record names no template. The same step brings the readings. */
    @Test
    fun aRecordingTheOlderAppCouldNotReadGetsItsReadings() = runTest {
        withRig(Rig(templates = FileTemplates.BUNDLED)) {
            val record = put("new.parquet", board, bytes = ofVersion("0.2.0"))
            index.put(record.copy(dictionarySha256 = null, templateSha256 = null))
            deriver.deriveStale()
            // What the older app left, a day signed without a template and without a value.
            days.buckets.clear()
            deriver.deriveStale()
            assertNull(days.dayPm25Rows())

            index.put(index.rows.value.single().copy(indexedAtEpochMs = null))
            repair.backfillAll()
            deriver.deriveStale()
            assertEquals(105, days.dayPm25Rows())
        }
    }

    /** A record that failed for another reason takes the answer, so it is not tried at every pass. */
    @Test
    fun aFailedRecordThatIsOfAnotherFormatSaysSo() = runTest {
        withRig(Rig()) {
            val old = put("old.parquet", board, bytes = ofVersion("0.1.0"))
            index.put(old.copy(indexError = ArchiveRecord.FILE_MISSING))
            repair.backfillAll()
            assertTrue(index.rows.value.single().isOtherFormat)
        }
    }

    /** The averages are all that is left of such a recording, so they stay when its file is lost too. */
    @Test
    fun theDayOfAnOldRecordingStaysWhenItsFileIsLost() = runTest {
        withRig(Rig()) {
            val before = put(data0930, board, bytes = ofVersion("0.2.0"))
            deriver.deriveStale()
            val averages = days.buckets.toList()
            assertTrue(averages.isNotEmpty())
            store.files[before.key] = ofVersion("0.1.0")
            index.put(before.copy(indexedAtEpochMs = null))
            repair.backfillAll()
            assertTrue(index.rows.value.single().isOtherFormat)

            store.files.clear()
            assertEquals(1, sweep().dropped)
            assertTrue(index.rows.value.isEmpty())
            deriver.deriveStale()
            deriver.ensureDailyFiles()
            assertEquals(averages, days.buckets)
            assertEquals(setOf(data0930), days.rows.single().waitsFor)
        }
    }

    /** The app can never read what came back, so the day goes on like one whose recording the sensor lost. */
    @Test
    fun aDayDoesNotWaitForARecordingThatCameBackInAnOldFormat() = runTest {
        for (pass in listOf("pass", "export")) {
            withRig(Rig()) {
                val averages = lostOne()
                assertTrue(put(data0930, board, 4, syncedAt = Long.MAX_VALUE, bytes = ofVersion("0.1.0")).isOtherFormat)
                assertEquals(pass, 0, deriver.deriveStale().daysRebuilt)
                assertEquals(pass, 0, deriver.ensureDailyFiles())
                assertEquals("$pass, nothing newer can be read, so the last copy stays", averages, days.buckets)

                put("thing=$thing/year=2026/month=09/day=17/data_1100.parquet", board, 3, syncedAt = Long.MAX_VALUE)
                // The sensor still names the old recording.
                deriver.releaseUnlisted(thing, names())
                assertEquals(pass, 1, if (pass == "pass") deriver.deriveStale().daysRebuilt else deriver.ensureDailyFiles())
                assertEquals(pass, 2, days.rows.single().sourceFiles)
                assertEquals(pass, 0, deriver.deriveStale().daysRebuilt)
            }
        }
    }

    @Test
    fun theOnlyRecordingOfADayBackInAnOldFormatLeavesItsAverages() = runTest {
        withRig(Rig()) {
            put(data0930, board)
            deriver.deriveStale()
            val averages = days.buckets.toList()
            store.files.clear()
            assertEquals(1, sweep().dropped)
            put(data0930, board, 4, syncedAt = Long.MAX_VALUE, bytes = ofVersion("0.1.0"))
            deriver.deriveStale()
            deriver.ensureDailyFiles()
            assertEquals(averages, days.buckets)
        }
    }

    /** An update reopens every record, and the start sweep, which marks the days of a lost file, can fail before the index pass. */
    @Test
    fun aLostFileTheSweepDidNotSeeKeepsItsDay() = runTest {
        for (pass in listOf("pass", "export")) {
            for (alone in listOf(true, false)) {
                withRig(Rig()) {
                    val case = "$pass, alone $alone"
                    val gone = put(data0930, board, 1)
                    if (!alone) put("thing=$thing/year=2026/month=09/day=17/data_1000.parquet", board, 2)
                    assertEquals(case, 1, deriver.deriveStale().daysRebuilt)
                    val averages = days.buckets.toList()
                    val bytes = store.files.remove(gone.key)!!
                    index.rows.value.forEach { index.put(it.copy(indexedAtEpochMs = null)) }
                    repair.backfillAll()
                    assertTrue(case, index.get(gone.key)!!.isFileMissing)

                    suspend fun assertKept() {
                        if (pass == "pass") deriver.deriveStale() else deriver.ensureDailyFiles()
                        assertEquals(case, averages, days.buckets)
                        assertEquals(case, if (alone) 1 else 2, days.rows.single().sourceFiles)
                    }
                    assertKept()
                    // The next start sweeps, and the day waits for the file.
                    assertEquals(case, 1, sweep().dropped)
                    assertKept()
                    assertEquals(case, setOf(data0930), days.rows.single().waitsFor)

                    store.files[gone.key] = bytes
                    index.put(gone)
                    assertEquals(case, 1, deriver.deriveStale().daysRebuilt)
                    assertEquals(case, deriver.signature(index.rows.value), days.rows.single().sourceSignature)
                }
            }
        }
    }

    private val data0930 = "thing=$thing/year=2026/month=09/day=17/data_0930.parquet"
}
