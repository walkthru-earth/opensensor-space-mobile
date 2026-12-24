package space.opensensor.data.archive

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.emitAll
import kotlinx.coroutines.flow.flow
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.FileIdentity
import space.opensensor.archive.IosArchiveStore
import space.opensensor.archive.LegacyReceiptImport
import space.opensensor.archive.PrunedFile
import space.opensensor.archive.PrunedFiles
import space.opensensor.data.history.DaySpan
import space.opensensor.data.history.DerivedDays
import space.opensensor.data.history.HistoryTiers
import space.opensensor.data.history.Resolution
import space.opensensor.data.history.TierBucket
import space.opensensor.data.local.database.AppDatabase
import space.opensensor.data.local.database.KnownDeviceDao
import space.opensensor.data.local.database.ThingEpochDao
import space.opensensor.data.local.database.buildAppDatabase
import space.opensensor.data.local.database.checkpointDurably
import space.opensensor.data.local.database.databaseGate
import space.opensensor.data.local.database.prepareDatabaseDirectory
import space.opensensor.data.local.database.volumeFreeBytes
import space.opensensor.data.sync.ListCursorState
import space.opensensor.data.sync.ListCursors
import space.opensensor.data.sync.ThingPlace
import space.opensensor.data.sync.ThingPlaces
import space.opensensor.data.sync.ThingSource
import space.opensensor.data.sync.ThingSources
import space.opensensor.storage.DatabaseGate
import space.opensensor.storage.DatabaseState

/**
 * The iOS [index], [pruned] marks, list [cursors], Thing [sources] and derived [tiers], the shared Room tables in `<dir>/opensensor.db`. The database opens
 * on first use, and the first call of any port waits for [LegacyReceiptImport] to finish, so no
 * reader sees the index before the older receipts are in. Only the first pass checkpoints the database,
 * before it writes [IMPORT_MARKER]. Once [IMPORT_SETTLED] exists no launch walks the archive or
 * checkpoints. A failed import throws to that caller and runs again on the next call. A flow does not
 * throw it, it closes the [gate] and goes on after the next open.
 */
class IosArchiveDatabase(store: IosArchiveStore, dir: String) {
    private val path = "$dir/${AppDatabase.FILE_NAME}"
    private val database: AppDatabase by lazy { buildAppDatabase(path) }

    /** Opens the database for every reader. Each flow here waits for it, and a suspend call throws when it cannot open. */
    val gate: DatabaseGate by lazy {
        databaseGate(database, path, freeBytes = { volumeFreeBytes(path) }, log = ::println, prepare = { prepareDatabaseDirectory(path) }, alsoFails = { it is ReceiptImportFailed })
    }
    private val rooms by lazy { RoomArchiveIndex(database.archivedFileDao()) to RoomPrunedFiles(database.prunedFileDao()) }
    private val import = LegacyReceiptImport(store, "$dir/$IMPORT_MARKER", "$dir/$IMPORT_SETTLED")
    private val imported = MutableStateFlow(false)
    private val importLock = Mutex()

    private suspend fun room(): ArchiveIndex = ready().first

    private suspend fun roomPruned(): PrunedFiles = ready().second

    private suspend fun ready(): Pair<RoomArchiveIndex, RoomPrunedFiles> {
        // The first open also makes the directory. Room's own error reaches the caller when it failed.
        if (gate.state.value == DatabaseState.Opening) gate.tryOpen()
        if (!imported.value) {
            importLock.withLock {
                if (!imported.value) {
                    try {
                        import.run(rooms.first, rooms.second) { database.checkpointDurably() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (e: Exception) {
                        throw ReceiptImportFailed(e)
                    }
                    imported.value = true
                }
            }
        }
        return rooms
    }

    private fun <T> after(select: (ArchiveIndex) -> Flow<T>): Flow<T> = gate.whileOpen(flow { emitAll(select(room())) })

    val index: ArchiveIndex = object : ArchiveIndex {
        override fun observeAll(): Flow<List<ArchiveRecord>> = after { it.observeAll() }
        override fun observeThing(thing: String): Flow<List<ArchiveRecord>> = after { it.observeThing(thing) }
        override fun observeNeverIndexed(): Flow<Boolean> = after { it.observeNeverIndexed() }
        override fun observeLatestTimed(): Flow<Map<String, Long?>> = after { it.observeLatestTimed() }
        override fun observeUploadedThings(): Flow<Set<String>> = after { it.observeUploadedThings() }
        override suspend fun get(key: ArchiveKey): ArchiveRecord? = room().get(key)
        override suspend fun anyIndexedNames(descs: Set<String>, dicts: Set<String>, pinned: Set<String>): Boolean =
            room().anyIndexedNames(descs, dicts, pinned)
        override suspend fun put(record: ArchiveRecord) = room().put(record)
        override suspend fun putIfAbsent(record: ArchiveRecord): Boolean = room().putIfAbsent(record)
        override suspend fun update(key: ArchiveKey, transform: (ArchiveRecord) -> ArchiveRecord) = room().update(key, transform)
        override suspend fun remove(key: ArchiveKey) = room().remove(key)
        override suspend fun unindexed(limit: Int): List<ArchiveRecord> = room().unindexed(limit)
        override suspend fun timeline(thing: String, fromNs: Long, toNs: Long): List<ArchiveRecord> = room().timeline(thing, fromNs, toNs)
        override suspend fun indexedForThing(thing: String): List<ArchiveRecord> = room().indexedForThing(thing)
        override suspend fun things(): List<String> = room().things()
        override suspend fun withSha256(thing: String, sha256: String): List<ArchiveRecord> = room().withSha256(thing, sha256)
        override suspend fun markUploaded(identity: FileIdentity, atEpochMs: Long): Boolean = room().markUploaded(identity, atEpochMs)
    }

    val pruned: PrunedFiles = object : PrunedFiles {
        override fun observeAll(): Flow<List<PrunedFile>> = gate.whileOpen(flow { emitAll(roomPruned().observeAll()) })
        override suspend fun forThing(thing: String): List<PrunedFile> = roomPruned().forThing(thing)
        override suspend fun put(file: PrunedFile) = roomPruned().put(file)
        override suspend fun remove(key: ArchiveKey) = roomPruned().remove(key)
        override suspend fun clear(): Int = roomPruned().clear()
    }

    private val roomCursors by lazy { RoomListCursors(database.listCursorDao()) }

    val cursors: ListCursors = object : ListCursors {
        override suspend fun get(thing: String): ListCursorState? = ready().let { roomCursors.get(thing) }
        override suspend fun put(state: ListCursorState) = ready().let { roomCursors.put(state) }
    }

    private val roomSources by lazy { RoomThingSources(database.thingSourceDao()) }

    /** Where each Thing's data comes from, by Thing UUID (#223). */
    val sources: ThingSources = object : ThingSources {
        override suspend fun get(thing: String): ThingSource? = ready().let { roomSources.get(thing) }
        override suspend fun all(): List<ThingSource> = ready().let { roomSources.all() }
        override suspend fun recordIfAbsent(source: ThingSource): Boolean = ready().let { roomSources.recordIfAbsent(source) }
    }

    private val roomPlaces by lazy { RoomThingPlaces(database.thingPlaceDao()) }

    /** Each own fixed Thing's saved cell, for its pin on Discover (#226). */
    val places: ThingPlaces = object : ThingPlaces {
        override fun observeAll(): Flow<List<ThingPlace>> = gate.whileOpen(flow { ready(); emitAll(roomPlaces.observeAll()) })
        override suspend fun put(place: ThingPlace) = ready().let { roomPlaces.put(place) }
        override suspend fun remove(thing: String) = ready().let { roomPlaces.remove(thing) }
    }

    /**
     * The known sensors of My devices, the table Android keeps (#303). The LAN token column stays
     * empty, the token stays in the Keychain. Read without waiting for the receipt import, so the
     * bridge that starts the app never blocks on it. Its reader waits for [gate] first.
     */
    val knownDevices: KnownDeviceDao get() = database.knownDeviceDao()

    /** Each known sensor's thing generations, beside [knownDevices]. */
    val thingEpochs: ThingEpochDao get() = database.thingEpochDao()

    /**
     * The derived day bookkeeping and tiers, caches that [space.opensensor.data.history.HistoryDeriver]
     * rebuilds from the archive. They do not wait for the receipt import, the derive reads [index] first.
     */
    val derivedDays: DerivedDays by lazy { RoomDerivedDays(database.metricBucketDao(), database.derivedDayDao()) }

    /** The History tiers over `metric_bucket`, the same table Android reads. */
    val tiers: HistoryTiers by lazy {
        val room = RoomHistoryTiers(database.metricBucketDao())
        object : HistoryTiers {
            override fun observe(thing: String, metricId: String, tier: Resolution, fromS: Long, toS: Long): Flow<List<TierBucket>> =
                gate.whileOpen(room.observe(thing, metricId, tier, fromS, toS))
            override fun observeDays(thing: String): Flow<DaySpan> = gate.whileOpen(room.observeDays(thing))
            override fun observeMetricsWithData(thing: String): Flow<Set<String>> = gate.whileOpen(room.observeMetricsWithData(thing))
        }
    }

    /** Closes the database, for tests. The app keeps it open for the life of the process. */
    fun close() {
        database.close()
    }

    private class ReceiptImportFailed(cause: Exception) : Exception(cause)

    companion object {
        /**
         * Beside the database. Its presence means the first import pass finished and its rows were
         * checkpointed into the database file, so a later launch deletes the old files.
         */
        const val IMPORT_MARKER = "receipts-imported"

        /** Beside the database. Its presence means every old file is gone and the import does nothing. */
        const val IMPORT_SETTLED = "receipts-settled"
    }
}
