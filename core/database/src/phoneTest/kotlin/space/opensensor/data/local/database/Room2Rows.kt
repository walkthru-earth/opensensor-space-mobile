package space.opensensor.data.local.database

import kotlinx.coroutines.flow.first

/**
 * The rows of the two database files in `fixtures/room2`, one session after the other, all invented.
 * Room 2.8.5 wrote both files with this same code, see `fixtures/room2/README.md`. A change here no
 * longer matches the files.
 */
internal object Room2Rows {
    private const val BOARD = "11111111-1111-4111-8111-111111111111"
    private const val WALKER = "22222222-2222-4222-8222-222222222222"
    private const val OLD = "33333333-3333-4333-8333-333333333333"
    private const val KITCHEN = "AA:00:00:00:00:01"
    private const val PORCH = "AA:00:00:00:00:02"

    private fun file(id: Long, thing: String, day: Int, slot: String) = ArchivedFile(
        id = id,
        thing = thing,
        name = "year=2026/month=10/day=${day.toString().padStart(2, '0')}/data_$slot.parquet",
        bytes = 40_000L + id,
        crc32 = 0xFFFFFFFFL - id,
        sha256 = id.toString(16).padStart(64, 'a'),
        syncedAtEpochMs = 1_790_000_000_000L + id,
        sourceDevice = KITCHEN,
    )

    private val indexed = file(1, BOARD, 1, "0000").copy(
        indexedAtEpochMs = 1_790_000_100_000L, rows = 180, rowGroups = 2, bootId = "00ff", purpose = "telemetry", utcRows = 179,
        firstUtcNs = 1_790_000_000_123_456_789L, lastUtcNs = 1_790_001_790_987_654_321L, firstMonoUs = 5, lastMonoUs = 1_790_000_005, firstSeq = 7, lastSeq = 186,
        dictionarySha256 = "b".repeat(64), templateSha256 = "c".repeat(64), uploadedAtEpochMs = 1_790_000_200_000L,
    )
    private val estimated = file(2, BOARD, 1, "0030").copy(
        indexedAtEpochMs = 1_790_000_100_001L,
        rows = 10,
        utcRows = 0,
        estFirstUtcNs = 1,
        estLastUtcNs = 2,
        estAnchorFile = "anchor",
    )
    private val refused = file(3, BOARD, 2, "0100").copy(indexedAtEpochMs = 1_790_000_100_002L, indexError = "no PAR1 at the end, naïve μg/m³ حساس")
    private val fresh = file(4, WALKER, 3, "0130")

    /** One session of the app. */
    class Session(
        val devices: List<KnownDevice> = emptyList(),
        val epochs: List<ThingEpoch> = emptyList(),
        val files: List<ArchivedFile> = emptyList(),
        val buckets: List<MetricBucket> = emptyList(),
        val days: List<DerivedDay> = emptyList(),
        val modules: List<SensorInstallation> = emptyList(),
        val pruned: List<PrunedFileEntity> = emptyList(),
        val cursors: List<ListCursorEntity> = emptyList(),
        val sources: List<ThingSourceEntity> = emptyList(),
        val places: List<ThingPlaceEntity> = emptyList(),
    )

    /** What the first session wrote. It then closed the database. */
    val FIRST = Session(
        devices = listOf(KnownDevice(KITCHEN, "OS-6b40", BOARD, "aa0000000001", "1.4.0", 1_790_000_000_002L, 1_790_000_000_001L, "enc1:aXY=:Y2lwaGVydGV4dA==", 47390, true, 7)),
        epochs = listOf(ThingEpoch(KITCHEN, OLD, null, 1, false), ThingEpoch(KITCHEN, BOARD, "aa0000000001", 2, true)),
        files = listOf(indexed, estimated),
        buckets = listOf(MetricBucket(1, BOARD, "pm25_epa", 86_400, 1_790_035_200, 180, 179, 0, 12.345679f, 0.1f, 98.75f, 10_000)),
        days = listOf(DerivedDay(1, BOARD, 20_718, "d".repeat(64), 2, 190, 1_790_000_300_000L, "derived/day=2026-10-01.parquet")),
        modules = listOf(SensorInstallation(1, KITCHEN, BOARD, "aa0000000001", "Plantower", "PMS5003T", "SN-1", "B-1", 100, 200, "barcode")),
        pruned = listOf(PrunedFileEntity(BOARD, "year=2026/month=09/day=30/data_2330.parquet", 39_000, 4_294_967_295, 9)),
        cursors = listOf(ListCursorEntity(BOARD, ByteArray(32) { (it * 8 - 1).toByte() }, 11, 3)),
        sources = listOf(ThingSourceEntity(BOARD, "opensensor-board", 1, "{}")),
        places = listOf(ThingPlaceEntity(BOARD, "8828308281fffff", 42)),
    )

    /** What the second session wrote. The app was stopped while it was open, so these rows are only in the `-wal` file. */
    val SECOND = Session(
        devices = listOf(KnownDevice(PORCH, null, null, null, null, 5, null)),
        epochs = listOf(ThingEpoch(PORCH, WALKER, null, 3, true)),
        files = listOf(refused, fresh),
        buckets = listOf(MetricBucket(2, BOARD, "temperature", 3_600, 1_790_035_200, 60, 0, 0, -3.5f, -40f, 0f, 0)),
        days = listOf(DerivedDay(2, BOARD, 20_719, "e".repeat(64), 1, 0, 1_790_000_300_001L, null)),
        modules = listOf(SensorInstallation(2, KITCHEN, BOARD, null, "Plantower", "PMS5003T", null, null, 200, null, "manual")),
        pruned = listOf(PrunedFileEntity(WALKER, "year=2026/month=10/day=02/data_0000_02.parquet", 1, 0, 10)),
        cursors = listOf(ListCursorEntity(WALKER, ByteArray(32), 0, 0)),
        sources = listOf(ThingSourceEntity(WALKER, "opensensor-board", 1, "{\"a\":\"ب\"}")),
        places = listOf(ThingPlaceEntity(WALKER, "", 43, moving = true)),
    )

    suspend fun write(db: AppDatabase, session: Session) {
        session.devices.forEach { check(db.knownDeviceDao().insertIfAbsent(it) != -1L) }
        session.epochs.forEach { check(db.thingEpochDao().recordIfAbsent(it) != -1L) }
        session.files.forEach { db.archivedFileDao().upsert(it) }
        db.metricBucketDao().insertAll(session.buckets)
        db.derivedDayDao().upsertAll(session.days)
        session.modules.forEach { db.sensorInstallationDao().insert(it) }
        session.pruned.forEach { db.prunedFileDao().upsert(it) }
        session.cursors.forEach { db.listCursorDao().upsert(it) }
        session.sources.forEach { check(db.thingSourceDao().insertIfAbsent(it) != -1L) }
        session.places.forEach { db.thingPlaceDao().put(it) }
    }

    /** Every table through the DAOs, in key order, in a form that compares by value. */
    suspend fun read(db: AppDatabase): Map<String, List<Any?>> = mapOf(
        "known_device" to db.knownDeviceDao().observeAll().first().sortedBy { it.address },
        // toString redacts the token, so a failure message never shows one. This compares it.
        "tokens" to db.knownDeviceDao().observeAll().first().sortedBy { it.address }.map { it.lanToken },
        "thing_epoch" to listOf(KITCHEN, PORCH).flatMap { db.thingEpochDao().forDevice(it) },
        "archived_file" to db.archivedFileDao().observeAll().first().sortedBy { it.id },
        "metric_bucket" to listOf(
            db.metricBucketDao().observeAllDays("pm25_epa").first(),
            db.metricBucketDao().observe(BOARD, "temperature", 3_600, 0, Long.MAX_VALUE).first(),
        ).flatten(),
        "derived_day" to db.derivedDayDao().forThing(BOARD).sortedBy { it.id },
        "sensor_installation" to db.sensorInstallationDao().observeHistory(KITCHEN).first().sortedBy { it.id },
        "pruned_file" to db.prunedFileDao().observeAll().first(),
        "list_cursor" to listOf(BOARD, WALKER).mapNotNull { db.listCursorDao().get(it) }.map(::values),
        "thing_source" to db.thingSourceDao().all().map(::values),
        "thing_place" to db.thingPlaceDao().observeAll().first().map(::values),
    )

    /**
     * What [read] gives for a database that holds [sessions] and nothing else. Version 9 reopened every file that
     * was indexed without error, and every other value is as it was written.
     */
    fun expected(vararg sessions: Session): Map<String, List<Any?>> = mapOf(
        "known_device" to sessions.flatMap { it.devices },
        "tokens" to sessions.flatMap { it.devices }.map { it.lanToken },
        "thing_epoch" to sessions.flatMap { it.epochs },
        "archived_file" to sessions.flatMap { it.files }.map { if (it.indexError == null) it.copy(indexedAtEpochMs = null) else it },
        "metric_bucket" to sessions.flatMap { it.buckets },
        "derived_day" to sessions.flatMap { it.days },
        "sensor_installation" to sessions.flatMap { it.modules },
        "pruned_file" to sessions.flatMap { it.pruned },
        "list_cursor" to sessions.flatMap { it.cursors }.map(::values),
        "thing_source" to sessions.flatMap { it.sources }.map(::values),
        "thing_place" to sessions.flatMap { it.places }.map(::values),
    )

    private fun values(row: ListCursorEntity) = listOf(row.thing, row.cursor.toList(), row.wholeAtEpochMs, row.sinceWhole)
    private fun values(row: ThingSourceEntity) = listOf(row.thing, row.kind, row.kindVersion, row.configJson)
    private fun values(row: ThingPlaceEntity) = listOf(row.thing, row.cell, row.updatedEpochMs, row.moving)
}
