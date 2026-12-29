package space.opensensor.web

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.Job
import kotlinx.coroutines.delay
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asStateFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.conflate
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flowOf
import kotlinx.coroutines.launch
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ClockAnchor
import space.opensensor.archive.ClockAnchorStore
import space.opensensor.archive.ExportRun
import space.opensensor.archive.ExportSpace
import space.opensensor.data.archive.RoomDerivedDays
import space.opensensor.data.archive.RoomHistoryTiers
import space.opensensor.data.history.ArchiveIndexRepair
import space.opensensor.data.history.CellTrackReader
import space.opensensor.data.history.DerivedDayReader
import space.opensensor.data.history.DerivedStore
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.HistoryDeriver
import space.opensensor.data.history.HistoryOrchestrator
import space.opensensor.data.history.HistorySeriesReader
import space.opensensor.data.history.HistoryStartup
import space.opensensor.data.history.MetricCatalog
import space.opensensor.data.local.database.DatabaseEra
import space.opensensor.data.local.database.DeleteResult
import space.opensensor.data.local.database.WebArchiveDeleter
import space.opensensor.data.local.database.WebDatabase
import space.opensensor.data.sync.ArchiveCollector
import space.opensensor.data.sync.ArchiveRecordIndexer
import space.opensensor.data.sync.DeviceCoordinator
import space.opensensor.data.sync.StorageJanitor
import space.opensensor.data.sync.SyncEngine
import space.opensensor.files.FileMetricsController
import space.opensensor.files.FilesController
import space.opensensor.history.HistoryController
import space.opensensor.imports.ArchiveImporter
import space.opensensor.imports.ImportProgress
import space.opensensor.imports.ImportResult
import space.opensensor.imports.ImportSource
import space.opensensor.storage.DatabaseAnswer
import space.opensensor.storage.DatabaseProblem
import space.opensensor.storage.DatabaseState
import space.opensensor.storage.DerivedQuota
import space.opensensor.storage.MemoryAtomicFiles
import space.opensensor.storage.MemoryStorageTree
import space.opensensor.storage.OpfsFiles
import space.opensensor.storage.QuotaEnforcer
import space.opensensor.storage.StorageClass
import space.opensensor.storage.StorageException
import space.opensensor.storage.StorageRole
import space.opensensor.storage.StorageRoots
import space.opensensor.storage.WebStorageBudget
import space.opensensor.storage.WebStorageException
import space.opensensor.storage.WebStorageProblem
import kotlin.time.TimeMark
import kotlin.time.TimeSource

/** Whether this page can use the recordings, and why not. */
internal sealed interface ArchiveDoor {
    data object Opening : ArchiveDoor

    /** Like [Opening] for so long that the person may want another try. The first one goes on, since a slow line looks the same. */
    data object StillOpening : ArchiveDoor

    data object Open : ArchiveDoor

    /** Another tab of the app has them. This page asks again by itself. */
    data object InUse : ArchiveDoor

    /**
     * [damaged] is the database this page has read and found damaged. Then only a new one helps, which deleting everything makes, so
     * the door offers that, for this one and no other. Null offers nothing.
     */
    data class Failed(val problem: ArchiveProblem, val damaged: DatabaseEra? = null) : ArchiveDoor
}

internal enum class ArchiveProblem { FULL, REFUSED, NOT_LOADED, NEWER_VERSION, OTHER }

/**
 * The recordings of this browser, wired from the parts the phones use. Make one for the page. Making it opens nothing, and
 * so does everything else here until [watch] runs, so a tab that only shows Discover keeps no other tab out.
 *
 * Files come in only through [importer], which checks each one. The day files lie in memory and are built again after a reload.
 */
internal class WebArchive(workerUrl: String, private val scope: CoroutineScope, private val slowMs: Long = SLOW_MS, private val log: (String) -> Unit = {}) {
    private val files = OpfsFiles(workerUrl)
    private val database = WebDatabase(files, log)
    private val deleter: WebArchiveDeleter = WebArchiveDeleter(files, database, "/${ArchiveLayout.DERIVED}", { orchestrator }, log)
    private val store = deleter.store
    val index: ArchiveIndex = deleter.index
    private val tiers = RoomHistoryTiers(database.daos.metricBuckets)
    private val days = RoomDerivedDays(database.daos.metricBuckets, database.daos.derivedDays)
    private val coordinator = DeviceCoordinator()
    private val repair = ArchiveIndexRepair(store, index, log = log, writers = coordinator)
    private val indexer = ArchiveRecordIndexer { record -> repair.indexed(record, { store.reader(record.key) }) }
    private val roots = StorageRoots(mapOf(StorageRole.Derived to "/${ArchiveLayout.DERIVED}"))
    private val derived = DerivedStore.of(roots, MemoryAtomicFiles("/tmp"))
    private val quota = DerivedQuota(QuotaEnforcer(roots, MemoryStorageTree(), log)) { DAY_FILES_BYTES }
    private val orchestrator: HistoryOrchestrator = HistoryOrchestrator(repair, index, log)
    private val deriver = HistoryDeriver(store, index, days, derived, repair, NoAnchors, quota, orchestrator, log = log)

    // The worker of OpfsFiles removes old partials itself, so the janitor is given no folder of theirs.
    private val janitor = StorageJanitor(roots, MemoryStorageTree(), store, index, Dispatchers.Default, indexer = indexer, log = log, quota = quota, coordinator = coordinator, keepDays = deriver::keepDaysOf)
    private val janitorEnded = CompletableDeferred<Unit>()
    private val startup = HistoryStartup(orchestrator, ::runJanitor, {}, log)

    private val importer: ArchiveImporter by lazy {
        val budget = WebStorageBudget(files, mapOf(ArchiveLayout.ARCHIVE to StorageClass.Durable))
        ArchiveImporter(ArchiveCollector(store, index, SyncEngine(store, index, indexer, coordinator = coordinator, log = log), budget), index, log = log)
    }

    /** The sensors of the last import. */
    private val imported = MutableStateFlow<Set<String>>(emptySet())

    /** The one with the newest reading last, where History looks for the current one. */
    private val things: Flow<List<String>> get() = combine(index.observeAll(), index.observeLatestTimed()) { records, latest ->
        records.map { it.thing }.distinct().sortedWith(compareBy(nullsFirst()) { latest[it] })
    }.distinctUntilChanged()

    /** No sensor is connected here, so History opens on the one with the newest reading, of the last import when there was one. */
    private val currentThing: Flow<String?> get() = combine(imported, things, ::currentThing)

    val history: HistoryController by lazy {
        val reader = HistorySeriesReader(store, index, tiers, derived = DerivedDayReader(derived, days), gate = database.gate)
        val tracks = CellTrackReader(store, index, gate = database.gate)
        HistoryController(scope, reader, tiers, index, MetricCatalog.shared, FileTemplates.SERVED, currentThing, things, trackWindow = tracks::observeWindow, severalSensors = true)
    }
    val filesOfAll: FilesController by lazy { FilesController(scope, store, index, NoExports, owner = flowOf(null)) }

    fun metricsIn(scope: CoroutineScope): FileMetricsController = FileMetricsController(scope, store)

    /** Throws an [ImportNotStarted] when the files are not open or an earlier deletion cannot be finished. */
    suspend fun import(chosen: List<ImportSource>, onProgress: (ImportProgress) -> Unit = {}): ImportResult {
        var began = false
        return try {
            deleter.whileWriting {
                began = true
                deletionFinished()
                importer.import(chosen, onProgress)
            }
        } catch (e: StorageException) {
            throw if (began) e else ImportNotStarted(e, unfinished = e !is WebStorageException)
        }
    }

    /**
     * Deletes what the person confirmed, and all that was made from it. What they saw decides, never the [door] of this moment. By the
     * time it runs that can be open on the new archive of another tab.
     */
    suspend fun delete(what: ToDelete): DeleteResult {
        val thing = (what as? ToDelete.Sensor)?.thing
        val result = try {
            when (what) {
                is ToDelete.Sensor -> deleter.deleteThing(what.thing, what.files)
                is ToDelete.All -> deleter.deleteEverything(asked = what.files)
                is ToDelete.Damaged -> deleter.deleteEverything(only = what.era)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            // Nobody knows how far it came. The next try tells.
            log("a deletion failed, ${e::class.simpleName}")
            DeleteResult.UNFINISHED
        }
        if (result == DeleteResult.DONE || result == DeleteResult.TRACES_LEFT || result == DeleteResult.UNFINISHED) {
            settle(thing, result)
            // The sensor History shows may be gone.
            imported.value = emptySet()
            history.selectThing(null)
            // A database that did not open may be a new one now.
            tryAgain()
            // What did not open is gone, so its door is not shown beside the words of the deletion until [watch] asks.
            // An offer goes with every deletion that began, since it was for the files from before it.
            (_door.value as? ArchiveDoor.Failed)?.let { _door.value = if (result == DeleteResult.UNFINISHED) it.copy(damaged = null) else ArchiveDoor.Opening }
        }
        return result
    }

    /** The end of one sensor says nothing about an earlier deletion of another one, so the storage is asked for what is still noted. */
    private suspend fun settle(thing: String?, result: DeleteResult) {
        val earlier = thing != null && result != DeleteResult.UNFINISHED && _left.value == DeleteResult.UNFINISHED
        if (!earlier) _left.value = result.takeIf { it != DeleteResult.DONE }
        if (earlier || (thing != null && result == DeleteResult.DONE)) finishDeletion()
    }

    /** History shows a sensor of [result] next, also when all of it was here before and another sensor was chosen there. */
    fun showInHistory(result: ImportResult) {
        val things = (result.added + result.alreadyHere).mapTo(HashSet()) { it.thing }
        if (things.isEmpty()) return
        imported.value = things
        history.selectThing(null)
    }

    /** Called first in each [WebArchiveDeleter.whileWriting], which finishes a deletion before it runs anything. */
    private fun deletionFinished() {
        if (_left.value != DeleteResult.UNFINISHED) return
        _left.value = null
        clearTraces()
    }

    private suspend fun runJanitor() {
        try {
            deleter.whileWriting {
                deletionFinished()
                janitor.run()
            }
        } finally {
            janitorEnded.complete(Unit)
        }
    }

    /**
     * Ends what an earlier deletion left in the file of the database. It can take much memory, so it waits until the list is
     * there and the janitor is done, and goes on after an import. The deleter counts the tries.
     */
    private fun clearTraces() {
        if (clearing?.isActive == true) return
        clearing = scope.launch {
            janitorEnded.await()
            index.observeAll().first()
            var result = deleter.clearTraces()
            while (result == DeleteResult.BUSY) {
                delay(BUSY_AGAIN_MS)
                result = deleter.clearTraces()
            }
            _left.value = when (result) {
                DeleteResult.DONE -> null
                DeleteResult.UNFINISHED -> result
                else -> DeleteResult.TRACES_LEFT
            }
        }
    }

    private var clearing: Job? = null

    private val _left = MutableStateFlow<DeleteResult?>(null)

    /**
     * What a deletion left behind, of this visit or an earlier one. [DeleteResult.UNFINISHED] or [DeleteResult.TRACES_LEFT], and null
     * when nothing is known to be left. While the files do not open nobody can tell about an earlier visit.
     */
    val left: StateFlow<DeleteResult?> = _left.asStateFlow()

    /** True when [finishDeletion] found traces of a deletion, which [clearTraces] tries to clear before [left] names them. */
    private var traces = false

    /** [OpfsFiles.opened] when [finishDeletion] last had an answer. Another tab may have begun a deletion before a later one. */
    private var settled = 0

    private suspend fun finishDeletion() {
        val opened = files.opened
        val result = deleter.finish()
        if (result == DeleteResult.BUSY || result == DeleteResult.IN_USE || result == DeleteResult.NOT_OPEN) return
        settled = opened
        traces = result == DeleteResult.TRACES_LEFT
        if (result == DeleteResult.UNFINISHED) _left.value = result
        if (result == DeleteResult.DONE || (traces && _left.value == DeleteResult.UNFINISHED)) _left.value = null
    }

    private val _door = MutableStateFlow<ArchiveDoor>(ArchiveDoor.Opening)
    val door: StateFlow<ArchiveDoor> = _door.asStateFlow()

    /**
     * Opens the recordings and keeps [door] right, while a page that needs them is shown. A page that slept gave them back, so
     * it asks again when it wakes, and one that waits for another tab gets them once that one closes.
     */
    suspend fun watch() {
        while (true) {
            if (_door.value == ArchiveDoor.Opening && openingSince == null) openingSince = TimeSource.Monotonic.markNow()
            val answer = ask()
            if (answer != ArchiveDoor.Opening) openingSince = null
            _door.value = if (openingSince.let { it != null && it.elapsedNow().inWholeMilliseconds >= slowMs }) ArchiveDoor.StillOpening else answer
            if (_door.value == ArchiveDoor.Open) {
                start()
                if (traces) clearTraces()
                traces = false
            }
            delay(ASK_AGAIN_MS)
        }
    }

    private var openingSince: TimeMark? = null

    /**
     * The person asked for another try after a failure, which [watch] does not repeat by itself, or no longer waits for an open
     * that takes long. That one ends, and [watch] starts the next.
     */
    fun tryAgain() {
        if (_door.value == ArchiveDoor.StillOpening) {
            openingSince = null
            _door.value = ArchiveDoor.Opening
            database.endWorker()
            return
        }
        retry = true
    }

    private var retry = false

    /** The files the database last answered about. */
    private var answered: DatabaseEra? = null

    private suspend fun ask(): ArchiveDoor {
        val before = _door.value
        val damaged = (before as? ArchiveDoor.Failed)?.damaged
        // Damage was found with the files open, and they are asked again once this page gave them back or made a new database.
        val isOld = damaged != null && (!files.isOpen || damaged != database.era)
        if (before is ArchiveDoor.Failed && !retry && !isOld) return before
        // The offer holds only for what was read last, so it does not stand while the files are read again.
        if (damaged != null) _door.value = ArchiveDoor.Opening
        val again = retry
        retry = false
        try {
            files.open()
        } catch (e: WebStorageException) {
            return when (e.problem) {
                WebStorageProblem.IN_USE -> ArchiveDoor.InUse
                WebStorageProblem.CLOSED -> if (before is ArchiveDoor.Failed || before == ArchiveDoor.StillOpening) ArchiveDoor.Opening.also { openingSince = null } else before
                WebStorageProblem.FULL -> ArchiveDoor.Failed(ArchiveProblem.FULL)
                WebStorageProblem.REFUSED -> ArchiveDoor.Failed(ArchiveProblem.REFUSED)
                WebStorageProblem.NOT_LOADED -> ArchiveDoor.Failed(ArchiveProblem.NOT_LOADED)
                WebStorageProblem.FAILED -> ArchiveDoor.Failed(ArchiveProblem.OTHER)
            }
        }
        val gate = database.gate
        var era = database.era
        // A failed read closes the gate too, and only a try at the whole file proves damage.
        val asks = again || era != answered || gate.state.value == DatabaseState.Opening || (gate.state.value is DatabaseState.Failed && gate.isDamaged)
        answered = null
        // Without an answer about the files of now the next round asks again.
        var answer = if (asks) lookAt(era) ?: return ArchiveDoor.Opening else null
        if (gate.state.value is DatabaseState.Failed) {
            // It can make the new database after a deletion of everything, and else tells whether a deletion is not finished.
            finishDeletion()
            if (database.era != era) {
                era = database.era
                answer = lookAt(era) ?: return ArchiveDoor.Opening
            }
        }
        answered = era
        return when (val state = database.gate.state.value) {
            DatabaseState.Open -> {
                // Before a list is shown, so that nothing of it comes back for a moment.
                if (before != ArchiveDoor.Open || settled != files.opened) finishDeletion()
                ArchiveDoor.Open
            }
            DatabaseState.Opening -> ArchiveDoor.Opening
            // Only the answer of this look proves damage. A busy database, one that takes long and what an earlier try found do not.
            is DatabaseState.Failed -> failedDoor(state.problem, era.takeIf { answer?.isDamaged == true })
        }
    }

    /** What a try to open the database found, or null when it found nothing out about the files of [era]. */
    private suspend fun lookAt(era: DatabaseEra): DatabaseAnswer? = database.gate.look()?.takeIf { it.era == era && database.era == era }

    /** The start of the phones, once for the page. The janitor first, then the index and the averages, and again after each change. */
    private fun start() {
        if (startup.started) return
        startup.start(scope, deriveThings = { deriver.deriveStale(it) }) { deriver.deriveStale() }
        scope.launch {
            index.observeAll().conflate().collect {
                try {
                    deriver.deriveStale()
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    // The recordings are untouched. The next change or start tries again.
                    log("averages wait, ${e::class.simpleName}")
                }
            }
        }
    }

    /** Ends the workers and gives the files back, as a closed tab does. */
    internal fun close() {
        files.close()
        database.close()
    }

    private companion object {
        const val ASK_AGAIN_MS = 1_000L
        const val BUSY_AGAIN_MS = 5_000L

        /** The browser may still download SQLite on a slow line, so nothing ends by itself then, see [ArchiveDoor.StillOpening]. */
        const val SLOW_MS = 60_000L

        /** They lie in memory here, so fewer than on a phone. A day that was dropped is read from its recordings. */
        const val DAY_FILES_BYTES = 16L * 1024 * 1024
    }
}

/** Every other failure can pass, and the recordings are there again. So nothing but damage offers to delete them. */
internal fun failedDoor(problem: DatabaseProblem, damaged: DatabaseEra?): ArchiveDoor.Failed = when (problem) {
    DatabaseProblem.STORAGE_FULL -> ArchiveDoor.Failed(ArchiveProblem.FULL)
    DatabaseProblem.NEWER_VERSION -> ArchiveDoor.Failed(ArchiveProblem.NEWER_VERSION)
    DatabaseProblem.STORAGE_REFUSED -> ArchiveDoor.Failed(ArchiveProblem.REFUSED)
    DatabaseProblem.NOT_LOADED -> ArchiveDoor.Failed(ArchiveProblem.NOT_LOADED)
    DatabaseProblem.OTHER -> ArchiveDoor.Failed(ArchiveProblem.OTHER, damaged)
}

/** Nothing of an import was added, since an earlier deletion cannot be finished ([unfinished]) or the files are not open. */
internal class ImportNotStarted(cause: Throwable, val unfinished: Boolean) : Exception(cause)

/** The sensor History opens on, the one with the newest reading, which is the last of [things]. One of [imported] goes first. */
internal fun currentThing(imported: Set<String>, things: List<String>): String? = things.lastOrNull { it in imported } ?: things.lastOrNull()

/** Clock receipts come from a connected sensor, and none connects here. */
private object NoAnchors : ClockAnchorStore {
    override suspend fun anchors(thing: String): List<ClockAnchor> = emptyList()
    override suspend fun put(anchor: ClockAnchor) = Unit
}

/** The browser offers no export, so nothing asks for a run (`rememberExportPresenter`). */
private object NoExports : ExportSpace {
    override fun freeBytes(): Long = 0
    override fun newRun(): ExportRun = error("the web app exports nothing")
}
