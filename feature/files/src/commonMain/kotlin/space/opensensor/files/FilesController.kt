package space.opensensor.files

import kotlinx.coroutines.CompletableDeferred
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.ExperimentalCoroutinesApi
import kotlinx.coroutines.IO
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.BufferOverflow
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.Flow
import kotlinx.coroutines.flow.MutableSharedFlow
import kotlinx.coroutines.flow.MutableStateFlow
import kotlinx.coroutines.flow.SharedFlow
import kotlinx.coroutines.flow.SharingStarted
import kotlinx.coroutines.flow.StateFlow
import kotlinx.coroutines.flow.asSharedFlow
import kotlinx.coroutines.flow.combine
import kotlinx.coroutines.flow.distinctUntilChanged
import kotlinx.coroutines.flow.filterNotNull
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.flow.flatMapLatest
import kotlinx.coroutines.flow.map
import kotlinx.coroutines.flow.stateIn
import kotlinx.coroutines.launch
import kotlinx.coroutines.withContext
import space.opensensor.archive.ArchiveExport
import space.opensensor.archive.ArchiveFileMissingException
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ExportEntry
import space.opensensor.archive.ExportRun
import space.opensensor.archive.ExportRuns
import space.opensensor.archive.ExportSink
import space.opensensor.archive.ExportSpace
import space.opensensor.archive.HivePartition
import space.opensensor.archive.StagedFile
import space.opensensor.data.history.DerivedStore
import space.opensensor.data.history.OpenSensorFooter
import space.opensensor.data.history.footer
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.sync.FileSyncState
import space.opensensor.data.sync.ManifestEntry
import space.opensensor.storage.StorageException
import space.opensensor.storage.isOutOfSpace
import kotlin.coroutines.cancellation.CancellationException
import kotlin.time.Clock

/** What the share sheet or the save picker is asked to show. Android titles its chooser by it. */
enum class ShareKind { FILE, FILES, ARCHIVE }

/**
 * The platform share sheet and save picker. Each call returns once the sheet closed, true when the
 * staged copies may be removed now. Android returns false from [share], its chooser gives no close
 * signal and a target may still be reading, so the run is released to the age sweep instead.
 */
interface ExportPresenter {
    suspend fun share(files: List<StagedFile>, kind: ShareKind): Boolean

    suspend fun save(file: StagedFile): Boolean

    /**
     * Saves a zip named [name] by handing [write] the picked document as a sink, so nothing is staged
     * first. Returns false when the picker was dismissed, true once written. Null, the default, means
     * the platform saves a staged copy through [save] instead (iOS exports an existing file URL).
     */
    suspend fun saveStreaming(name: String, write: suspend (ExportSink) -> Unit): Boolean? = null
}

/**
 * The [ExportPresenter] of whichever screen shows now. An export can wait for an answer while Android
 * recreates the activity, and the old activity can no longer open a picker. Without a screen a call
 * waits for the next one, and ends with the export's scope when none comes.
 */
class ScreenPresenter : ExportPresenter {
    private val current = MutableStateFlow<ExportPresenter?>(null)

    fun attach(presenter: ExportPresenter) {
        current.value = presenter
    }

    /** Detaches [presenter], unless a newer screen already took its place. */
    fun detach(presenter: ExportPresenter) {
        current.compareAndSet(presenter, null)
    }

    private suspend fun screen(): ExportPresenter = current.filterNotNull().first()

    override suspend fun share(files: List<StagedFile>, kind: ShareKind): Boolean = screen().share(files, kind)

    override suspend fun save(file: StagedFile): Boolean = screen().save(file)

    override suspend fun saveStreaming(name: String, write: suspend (ExportSink) -> Unit): Boolean? = screen().saveStreaming(name, write)
}

/** One-off notices for the snackbar. */
sealed interface FilesMessage {
    data object NoDaily : FilesMessage
    data object ExportFailed : FilesMessage
    data object NoSpace : FilesMessage

    /** A zip went out without [count] listed files that were gone by then (#168). */
    data class Skipped(val count: Int) : FilesMessage
}

/** Why an export asks before its files leave the phone. */
enum class TrackQuestion {
    /** A file was recorded in moving mode, so its rows are a dated track of areas. */
    HOLDS,

    /** A file does not say that the sensor was fixed, or cannot be read, so it may hold one. */
    MAY_HOLD,
}

data class FilesState(
    /** The verified files of [owner] when known, else of every thing. */
    val records: List<ArchiveRecord> = emptyList(),
    /** The connected sensor's thing, from its INFO or enrolment. Null when there is none. */
    val owner: String? = null,
    val exporting: Boolean = false,
    /** Share daily files is offered, true when the entry point gave [FilesController] a daily lister. */
    val dailyAvailable: Boolean = false,
    /** Set while an export waits for [FilesController.answerTrack]. */
    val trackQuestion: TrackQuestion? = null,
) {
    val archivedBytes: Long get() = shown.sumOf { it.bytes }

    /** The records the list shows without a device listing, the owner's when known, else all. */
    val shown: List<ArchiveRecord> get() = owner?.let { o -> records.filter { it.thing == o } } ?: records
}

/**
 * The archive side of the Files screen, the same on Android and iOS. Lists the verified files and
 * stages every share through `:core:archive` ([ArchiveExport]) into a fresh run of [space]. A zip save
 * streams into the picked document when the platform allows ([ExportPresenter.saveStreaming]), else it
 * is staged too. Exports only read the archive. A staged run is removed once the sheet closed (B7), or
 * released to the age sweep of [ExportRuns] when the sheet gives no close signal (#161).
 */
class FilesController(
    private val scope: CoroutineScope,
    private val store: ArchiveStore,
    index: ArchiveIndex,
    private val space: ExportSpace,
    owner: Flow<String?>,
    /** Lists the derived daily files, or null on a platform that has none. */
    private val daily: (suspend () -> List<ExportEntry>)? = null,
    /** Runs the daily listing and zip with the cache quota paused, so no listed day file is evicted. */
    private val holdDaily: suspend (suspend () -> Unit) -> Unit = { it() },
    private val now: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val io: CoroutineDispatcher = Dispatchers.IO,
) {
    private val exporting = MutableStateFlow(false)

    /** The owner's records only when there is an owner, so another thing's write does not reach the list. */
    @OptIn(ExperimentalCoroutinesApi::class)
    private val listed: Flow<Pair<String?, List<ArchiveRecord>>> = owner.distinctUntilChanged().flatMapLatest { o ->
        (if (o == null) index.observeAll() else index.observeThing(o)).map { records -> o to records }
    }

    /** The open track question, null when none is. */
    private val trackAnswer = MutableStateFlow<OpenQuestion?>(null)

    private class OpenQuestion(val question: TrackQuestion) {
        val answer = CompletableDeferred<Boolean>()
    }

    /** What the screen's exports go through. It outlives the activity, as this controller does. */
    val presenter = ScreenPresenter()

    val state: StateFlow<FilesState> = combine(listed, exporting, trackAnswer) { (o, records), busy, open ->
        FilesState(records, o, busy, daily != null, open?.question)
    }.stateIn(scope, SharingStarted.Eagerly, FilesState(dailyAvailable = daily != null))

    private val _messages = MutableSharedFlow<FilesMessage>(extraBufferCapacity = 4, onBufferOverflow = BufferOverflow.DROP_OLDEST)
    val messages: SharedFlow<FilesMessage> = _messages.asSharedFlow()

    /**
     * The verified copy of a listed [name]. A relative path can occur on several sensors or thing
     * generations, so without a known owner this fails closed.
     */
    fun archived(name: String): ArchiveRecord? {
        val s = state.value
        val o = s.owner ?: return null
        return s.records.firstOrNull { it.thing == o && it.name == name }
    }

    /** The user's answer to [FilesState.trackQuestion]. False ends the export with nothing staged. */
    fun answerTrack(go: Boolean) {
        trackAnswer.value?.answer?.complete(go)
    }

    /**
     * Whether [records] may leave the phone. The rows of a file recorded in moving mode are a dated track
     * of areas, so the user is asked first. The footer says the mode (a change of mobility starts a new
     * file). Only a footer that says fixed goes without a question.
     */
    private suspend fun mayLeave(records: List<ArchiveRecord>): Boolean = agreed(trackQuestion(records.map { it.key }, gone = null))

    /** Asks [question] and waits for the answer. Without a question the files may leave. */
    private suspend fun agreed(question: TrackQuestion?): Boolean {
        val open = OpenQuestion(question ?: return true)
        trackAnswer.value = open
        return try {
            open.answer.await()
        } finally {
            trackAnswer.value = null
        }
    }

    /** The strongest question any of [keys] raises. [gone] is the one for a file that is no longer there. */
    private suspend fun trackQuestion(keys: Collection<ArchiveKey>, gone: TrackQuestion?): TrackQuestion? {
        val check = cancelCheck()
        return withContext(io) {
            var strongest: TrackQuestion? = null
            for (key in keys) {
                check()
                when (trackQuestion(key, gone)) {
                    TrackQuestion.HOLDS -> return@withContext TrackQuestion.HOLDS
                    TrackQuestion.MAY_HOLD -> strongest = TrackQuestion.MAY_HOLD
                    null -> Unit
                }
            }
            strongest
        }
    }

    private fun trackQuestion(key: ArchiveKey, gone: TrackQuestion?): TrackQuestion? = try {
        when (ParquetFile.open(store.reader(key), key.name).use { it.metadata.footer?.mobility }) {
            OpenSensorFooter.Mobility.FIXED -> null
            OpenSensorFooter.Mobility.MOVING -> TrackQuestion.HOLDS
            null -> TrackQuestion.MAY_HOLD
        }
    } catch (e: CancellationException) {
        throw e
    } catch (_: ArchiveFileMissingException) {
        gone
    } catch (_: Exception) {
        TrackQuestion.MAY_HOLD
    }

    fun shareFile(record: ArchiveRecord, presenter: ExportPresenter) = run(presenter) {
        if (!mayLeave(listOf(record))) return@run null
        present(it, stage { ArchiveExport.stageCopies(space, ArchiveExport.recordEntries(store, listOf(record))) }, ShareKind.FILE)
    }

    fun shareAll(presenter: ExportPresenter) = run(presenter) {
        val records = state.value.shown
        if (records.isEmpty() || !mayLeave(records)) return@run null
        present(it, stage { ArchiveExport.stageCopies(space, ArchiveExport.recordEntries(store, records)) }, ShareKind.FILES)
    }

    fun shareZip(presenter: ExportPresenter) = run(presenter) {
        // One list for the check and the zip. A file synced meanwhile waits for the next export.
        val records = state.value.shown
        if (!mayLeave(records)) return@run null
        val zip = archiveZip(records) ?: return@run null
        present(it, listOf(zip), ShareKind.ARCHIVE).also { reportSkipped(zip.skipped) }
    }

    /**
     * Streams the zip straight into the picked document where the platform can, so a save needs no
     * cache copy as large as the archive. Otherwise stages it and saves the copy.
     */
    fun saveZip(presenter: ExportPresenter) = run(presenter) { p ->
        val records = state.value.shown
        if (!mayLeave(records)) return@run null
        val entries = ArchiveExport.archiveEntries(store, records)
        if (entries.isEmpty()) return@run null
        val name = ArchiveExport.archiveZipName(now())
        var skipped = 0
        val streamed = p.saveStreaming(name) { sink -> skipped = withContext(io) { ArchiveExport.writeZip(sink, entries, cancelCheck()) } }
        if (streamed != null) return@run streamed.also { reportSkipped(skipped) }
        val check = cancelCheck()
        val zip = stage { listOf(ArchiveExport.stageZip(space, entries, name, check)) }.single()
        removingRun(zip.run) { p.save(zip) }.also { reportSkipped(zip.skipped) }
    }

    fun shareDaily(presenter: ExportPresenter) = run(presenter) {
        val list = daily ?: return@run null
        // A day file is built from the listed files, so they tell whether it holds a track. It keeps the
        // rows of a file that is gone, and then nothing says how they were recorded.
        val checked = state.value.shown
        if (!agreed(trackQuestion(checked.map { it.key }, gone = TrackQuestion.MAY_HOLD))) return@run null
        // The things the archive zip covers, the owner's alone when there is one (#156).
        val things = checked.mapTo(HashSet()) { it.thing }
        var zip: StagedFile? = null
        var sources: Set<ArchiveKey>? = null
        try {
            holdDaily {
                val entries = withContext(io) { ArchiveExport.dailyEntries(list(), things) }
                if (entries != null) {
                    val check = cancelCheck()
                    val before = withContext(io) { DerivedStore.sourcesOf(entries) }
                    zip = stage { listOf(ArchiveExport.stageZip(space, entries, ArchiveExport.dailyZipName(now()), check)) }.single()
                    // A day built again while the zip was written leaves its sources unknown.
                    sources = before?.takeIf { it == withContext(io) { DerivedStore.sourcesOf(entries) } }
                }
            }
        } catch (e: Throwable) {
            discard(zip?.run)
            throw e
        }
        val staged = zip
        if (staged == null) {
            _messages.tryEmit(FilesMessage.NoDaily)
            return@run null
        }
        // The manifests in the zip name every file its days were built from. Those can be newer than the
        // check, or files the list no longer holds, whichever sensor is on screen by now.
        val go = try {
            val late = sources?.let { it - checked.mapTo(HashSet()) { r -> r.key } }
            agreed(if (late == null) TrackQuestion.MAY_HOLD else trackQuestion(late, gone = TrackQuestion.MAY_HOLD))
        } catch (e: Throwable) {
            discard(staged.run)
            throw e
        }
        if (!go) {
            discard(staged.run)
            return@run null
        }
        present(it, listOf(staged), ShareKind.ARCHIVE).also { reportSkipped(staged.skipped) }
    }

    /** Says after the sheet or picker how many listed files a zip left out, when any. */
    private fun reportSkipped(count: Int) {
        if (count > 0) _messages.tryEmit(FilesMessage.Skipped(count))
    }

    /**
     * Stages on [io]. A run staged just as this export is cancelled is removed, since nothing will
     * show it and nothing else would end its lease.
     */
    private suspend fun stage(block: () -> List<StagedFile>): List<StagedFile> {
        var staged: List<StagedFile> = emptyList()
        try {
            return withContext(io) { block().also { staged = it } }
        } catch (e: Throwable) {
            discard(staged.firstOrNull()?.run)
            throw e
        }
    }

    private suspend fun discard(run: ExportRun?) {
        if (run != null) withContext(NonCancellable + io) { run.delete() }
    }

    /** A zip write checkpoint that stops the blocking copy once this export is cancelled. */
    private suspend fun cancelCheck(): () -> Unit {
        val context = currentCoroutineContext()
        return { context.ensureActive() }
    }

    private suspend fun archiveZip(records: List<ArchiveRecord>): StagedFile? {
        val check = cancelCheck()
        return stage {
            val entries = ArchiveExport.archiveEntries(store, records)
            if (entries.isEmpty()) emptyList() else listOf(ArchiveExport.stageZip(space, entries, ArchiveExport.archiveZipName(now()), check))
        }.firstOrNull()
    }

    /**
     * Runs one export. [block] stages and presents, and returns whether the run may go now, or null
     * when nothing was staged. Staging happens on [io]. Only one export runs at a time.
     */
    private fun run(presenter: ExportPresenter, block: suspend (ExportPresenter) -> Boolean?) {
        if (exporting.value) return
        exporting.value = true
        scope.launch {
            try {
                block(presenter)
            } catch (e: CancellationException) {
                throw e
            } catch (_: StorageException) {
                _messages.tryEmit(FilesMessage.NoSpace)
            } catch (e: Exception) {
                // A full disk while the platform flushes or closes the document is a plain I/O error.
                _messages.tryEmit(if (isOutOfSpace(e)) FilesMessage.NoSpace else FilesMessage.ExportFailed)
            } finally {
                exporting.value = false
            }
        }
    }

    /** Shows [files] and removes their run when the sheet says it is safe, else releases it. */
    private suspend fun present(presenter: ExportPresenter, files: List<StagedFile>, kind: ShareKind): Boolean =
        removingRun(files.firstOrNull()?.run) { presenter.share(files, kind) }

    /**
     * Runs [show] while [run] stays leased and removes the run once it returns true, the close signal.
     * A sheet that fails, or a wait for it that is cancelled, removes the run too, since nothing still
     * reads it and it can be as large as the archive. An explicit false (Android's chooser, whose
     * targets read by URI later) releases the run, which the age sweep of [ExportRuns] removes after
     * [ExportRuns.MAX_AGE_MS]. A later export removes it only by that age.
     */
    private suspend fun removingRun(run: ExportRun?, show: suspend () -> Boolean): Boolean {
        val done = try {
            show()
        } catch (e: Throwable) {
            discard(run)
            throw e
        }
        withContext(NonCancellable + io) { if (done) run?.delete() else run?.release() }
        return done
    }

    companion object {
        /** The archive alone as list entries, every one synced, for the screen without a device listing. */
        fun archiveItems(records: List<ArchiveRecord>): List<Pair<ManifestEntry, String?>> = records.map { r ->
            ManifestEntry(r.name, r.bytes, HivePartition.of(r.name), FileSyncState.SYNCED) to r.thing
        }
    }
}
