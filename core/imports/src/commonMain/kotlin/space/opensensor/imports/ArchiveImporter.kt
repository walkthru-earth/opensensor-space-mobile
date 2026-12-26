package space.opensensor.imports

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.ParquetIndexer
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.sync.ArchiveCollector
import space.opensensor.data.sync.FileOutcome
import space.opensensor.data.sync.FileProblem
import space.opensensor.data.sync.InsufficientSpaceException
import space.opensensor.data.sync.WholeRead
import space.opensensor.imports.ImportProgress.Step
import space.opensensor.storage.ioDispatcher

/**
 * Takes files a person chose into the archive, the phone's zip or single recordings, any number at once.
 *
 * It first finds the recordings and their places ([ImportPlace]) and compares them with the archive by size
 * and CRC-32. Then it stores the new ones, one sensor after another, through [ArchiveCollector.collectWhole],
 * so the size, CRC-32 and `PAR1` checks, the lease, the commit and the record are those of any link. A file must
 * also decode before it is stored, because nothing here can fetch it again. A stored file is never replaced.
 *
 * At most one recording is in memory at a time, and never more than [MAX_FILE_BYTES]. A single file is read
 * once to place it and once to store it, so the bytes of the others are not held meanwhile.
 */
class ArchiveImporter(
    private val collector: ArchiveCollector,
    private val index: ArchiveIndex,
    /** The same templates the index uses. */
    private val templates: FileTemplates = FileTemplates.SERVED,
    /** Where files are checked. */
    private val work: CoroutineDispatcher = ioDispatcher,
    /** The failure of a file by its class name only, never a name or a value of the person. */
    private val log: (String) -> Unit = {},
) {
    /** One recording that has a place and waits to be compared and stored. [read] brings bytes that must match [crc32]. */
    private class Found(
        val source: String,
        val path: String?,
        val key: ArchiveKey,
        val size: Long,
        val crc32: Long,
        /** False for a single file, which was decoded to find its place. */
        val undecoded: Boolean,
        val read: suspend () -> ByteArray,
    )

    private class Run {
        val added = ArrayList<ArchiveKey>()
        val alreadyHere = ArrayList<ArchiveKey>()
        val notAdded = ArrayList<NotAdded>()
    }

    /** Runs one import. It throws only to cancel, and what was stored until then stays. */
    suspend fun import(sources: List<ImportSource>, onProgress: (ImportProgress) -> Unit = {}): ImportResult = withContext(work) {
        val run = Run()
        val found = ArrayList<Found>()
        onProgress(ImportProgress(Step.CHECKING, 0, sources.size))
        sources.forEachIndexed { i, source ->
            currentCoroutineContext().ensureActive()
            if (!ImportPlace.isSystemFile(source.name)) find(source, found, run)
            onProgress(ImportProgress(Step.CHECKING, i + 1, sources.size))
        }
        store(found, run) { done -> onProgress(ImportProgress(Step.ADDING, done, found.size)) }
        ImportResult(run.added, run.alreadyHere, run.notAdded)
    }

    /** Adds the recordings of [source] to [found], or says in [run] why it has none. */
    private suspend fun find(source: ImportSource, found: MutableList<Found>, run: Run) {
        val reason = try {
            val head = source.exactly(0, minOf(source.size, MAGIC_BYTES).toInt())
            when {
                StoredZip.isZip(head) -> return findInZip(source, StoredZip.open(source), found, run)
                ParquetVerify.hasMagic(head, head) -> findSingle(source.name, null, source.name, source.size, { source.exactly(0, source.size.toInt()) }, found)
                source.name.endsWith(ZIP, ignoreCase = true) -> NotAddedReason.ZIP_DAMAGED
                source.name.endsWith(PARQUET, ignoreCase = true) -> NotAddedReason.DAMAGED
                else -> NotAddedReason.NOT_A_RECORDING
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: ZipRefused) {
            e.reason
        } catch (e: Exception) {
            failed("chosen file not readable", e)
            NotAddedReason.UNREADABLE
        } ?: return
        run.notAdded += NotAdded(source.name, null, reason)
    }

    private suspend fun findInZip(source: ImportSource, zip: StoredZip, found: MutableList<Found>, run: Run) {
        val entries = zip.entries.filterNot { it.path.endsWith("/") || ImportPlace.isSystemFile(it.path) }
        val recordings = entries.filter { it.path.endsWith(PARQUET) }
        // One sentence for a whole zip of the wrong kind, not one per file in it.
        if (recordings.isEmpty()) {
            run.notAdded += NotAdded(source.name, null, NotAddedReason.ZIP_EMPTY)
            return
        }
        if (recordings.all { ImportPlace.isDaily(it.path) }) {
            run.notAdded += NotAdded(source.name, null, NotAddedReason.DAILY_EXPORT)
            return
        }
        for (entry in entries) {
            currentCoroutineContext().ensureActive()
            val place = when {
                !entry.path.endsWith(PARQUET) -> Place.Nowhere(NotAddedReason.NOT_A_RECORDING)
                ImportPlace.isDaily(entry.path) -> Place.Nowhere(NotAddedReason.DAILY_EXPORT)
                entry.size > MAX_FILE_BYTES -> Place.Nowhere(NotAddedReason.TOO_LARGE)
                else -> ImportPlace.ofPath(entry.path)
            }
            val reason = when (place) {
                is Place.Nowhere -> place.reason
                is Place.At -> {
                    found += Found(source.name, entry.path, place.key, entry.size, entry.crc32, undecoded = true) { zip.read(entry) }
                    null
                }
                // Single files that a person zipped.
                null -> findSingle(source.name, entry.path, entry.path, entry.size, { zip.read(entry) }, found, entry.crc32)
            }
            reason?.let { run.notAdded += NotAdded(source.name, entry.path, it) }
        }
    }

    /**
     * Places a single file by its [name] and its rows, or returns why not. No device stated a checksum for
     * it, so every column is decoded here. The CRC-32 of these bytes is what the second read must match.
     */
    private suspend fun findSingle(
        source: String,
        path: String?,
        name: String,
        size: Long,
        read: suspend () -> ByteArray,
        found: MutableList<Found>,
        statedCrc32: Long? = null,
    ): NotAddedReason? {
        if (size > MAX_FILE_BYTES) return NotAddedReason.TOO_LARGE
        val bytes = try {
            read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ZipRefused) {
            return NotAddedReason.DAMAGED
        } catch (e: Exception) {
            // Told for this file alone, the others of its zip go on.
            failed("chosen file not readable", e)
            return NotAddedReason.UNREADABLE
        }
        val crc32 = ParquetVerify.crc32(bytes)
        if (statedCrc32 != null && statedCrc32 != crc32) return NotAddedReason.DAMAGED
        val place = try {
            ParquetFile.wrap(bytes, SOURCE).use { file ->
                ImportPlace.ofSingle(name, file).also { place ->
                    if (place is Place.At) {
                        for (leaf in file.metadata.leaves) file.readColumn(leaf)
                        ParquetIndexer.index(file, templates)
                    }
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed("chosen file does not decode", e)
            return NotAddedReason.DAMAGED
        }
        return when (place) {
            is Place.Nowhere -> place.reason
            is Place.At -> {
                found += Found(source, path, place.key, size, crc32, undecoded = false, read)
                null
            }
        }
    }

    private suspend fun store(found: List<Found>, run: Run, onDone: (Int) -> Unit) {
        var done = 0
        onDone(0)
        var stop: NotAddedReason? = null
        for ((thing, files) in found.groupBy { it.key.thing }) {
            val fates = Fates(files) { onDone(done + it) }
            stop = storeThing(thing, fates, stop) ?: stop
            fates.tell(run)
            done += files.size
        }
    }

    /** What became of the files of one sensor. */
    private class Fates(val files: List<Found>, private val onSettled: (Int) -> Unit) {
        private val fates = HashMap<Found, Fate>()

        /** [reason] is null for a file that is in the archive now, [added] by this import or not. */
        private class Fate(val reason: NotAddedReason?, val added: Boolean)

        fun added(file: Found) = settle(file, Fate(null, added = true))
        fun alreadyHere(file: Found) = settle(file, Fate(null, added = false))
        fun notAdded(file: Found, reason: NotAddedReason) = settle(file, Fate(reason, added = false))

        /** The files without a fate. */
        fun open(): List<Found> = files.filter { it !in fates }

        /** Gives [reason] to those of [some] without a fate. */
        fun rest(reason: NotAddedReason, some: Collection<Found> = files) = some.forEach { if (it !in fates) notAdded(it, reason) }

        /** The disk was full before the engine could say so. */
        fun full() = fates.entries.forEach { if (it.value.reason == NotAddedReason.STORAGE) it.setValue(Fate(NotAddedReason.NO_SPACE, added = false)) }

        fun tell(run: Run) {
            for (file in files) {
                val fate = fates.getValue(file)
                when {
                    fate.reason != null -> run.notAdded += NotAdded(file.source, file.path, fate.reason)
                    fate.added -> run.added += file.key
                    else -> run.alreadyHere += file.key
                }
            }
            onSettled(files.size)
        }

        private fun settle(file: Found, fate: Fate) {
            fates[file] = fate
            onSettled(fates.size)
        }
    }

    /**
     * Stores the new files of [thing], one per name in each round. A second file of a name waits until the
     * first has its fate. If the first was stored, the second is the same or a conflict, and if it was
     * bad, the second gets its chance. With [stop], the reason that ended the import, it only tells which
     * files are here already. Returns the reason that also ends the import for the other sensors, or null.
     */
    private suspend fun storeThing(thing: String, fates: Fates, stop: NotAddedReason?): NotAddedReason? {
        val coordinator = collector.coordinator
        if (!coordinator.tryAdmit(thing)) {
            fates.rest(NotAddedReason.BUSY)
            return null
        }
        try {
            while (true) {
                val waiting = compare(thing, fates)
                if (stop != null) fates.rest(stop)
                if (stop != null || waiting.isEmpty()) return null
                storeRound(thing, waiting, fates)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed("import stopped", e)
            val reason = if (e is InsufficientSpaceException) NotAddedReason.NO_SPACE else NotAddedReason.STORAGE
            if (reason == NotAddedReason.NO_SPACE) fates.full()
            tellWhatIsHere(thing, fates)
            fates.rest(reason)
            return reason
        } finally {
            coordinator.release(thing)
        }
    }

    /** After a stop, a second copy of a stored file is still here. An archive that cannot be read says nothing more. */
    private suspend fun tellWhatIsHere(thing: String, fates: Fates) {
        try {
            compare(thing, fates)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed("archive not readable", e)
        }
    }

    /** Stores [waiting], the files by their name. Each one has its fate afterwards. */
    private suspend fun storeRound(thing: String, waiting: Map<String, Found>, fates: Fates) {
        val refused = HashMap<String, NotAddedReason>()
        val summary = collector.collectWhole(
            thing,
            SOURCE,
            waiting.values.map { Frame.File(it.size, it.key.name) },
            onOutcome = { outcome ->
                val file = waiting.getValue(outcome.name)
                when (outcome) {
                    is FileOutcome.Synced -> if (outcome.alreadyArchived) fates.alreadyHere(file) else fates.added(file)
                    is FileOutcome.Removed -> fates.notAdded(file, NotAddedReason.REMOVED)
                    // Its own bytes matched before the engine saw them, so another copy was stored meanwhile.
                    is FileOutcome.Mismatch -> fates.notAdded(file, NotAddedReason.CONFLICT)
                    is FileOutcome.DeviceError -> fates.notAdded(file, refused[outcome.name] ?: NotAddedReason.DAMAGED)
                    is FileOutcome.Failed -> fates.notAdded(file, NotAddedReason.STORAGE)
                }
            },
        ) { entry, _ ->
            currentCoroutineContext().ensureActive()
            val file = waiting.getValue(entry.name)
            val bytes = try {
                checkedBytes(file)
            } catch (e: FileRefused) {
                refused[entry.name] = e.reason
                return@collectWhole WholeRead.Refused("the chosen file failed its check")
            }
            WholeRead.Bytes(bytes, file.crc32)
        }
        // The plan drops a file only when the archive changed after the comparison above.
        for ((name, problem) in summary.notSaved) {
            if (problem == FileProblem.LOCAL_CONFLICT) fates.notAdded(waiting.getValue(name), NotAddedReason.CONFLICT)
        }
        fates.rest(NotAddedReason.CONFLICT, waiting.values)
    }

    /**
     * Sorts out what the archive holds. The plan of the collector counts an equal size as the same file, which
     * is right for a board whose files never change. Here only the CRC-32 says so. Returns the first
     * file of each name that is not here, by name.
     */
    private suspend fun compare(thing: String, fates: Fates): Map<String, Found> {
        val here = index.observeThing(thing).first().associateBy { it.name }
        val removed = collector.coordinator.pruned.forThing(thing).mapTo(HashSet()) { it.name to it.bytes }
        val waiting = LinkedHashMap<String, Found>()
        for (file in fates.open()) {
            val record = here[file.key.name]
            when {
                record != null -> if (record.matches(file.size, file.crc32)) fates.alreadyHere(file) else fates.notAdded(file, NotAddedReason.CONFLICT)
                (file.key.name to file.size) in removed -> fates.notAdded(file, NotAddedReason.REMOVED)
                file.key.name !in waiting -> waiting[file.key.name] = file
            }
        }
        return waiting
    }

    private class FileRefused(val reason: NotAddedReason) : Exception("file refused, $reason")

    /** The bytes of [file], which match its CRC-32, belong to its sensor and index. Throws [FileRefused] otherwise. */
    private suspend fun checkedBytes(file: Found): ByteArray {
        val bytes = try {
            file.read()
        } catch (e: CancellationException) {
            throw e
        } catch (e: ZipRefused) {
            throw FileRefused(NotAddedReason.DAMAGED)
        } catch (e: Exception) {
            failed("chosen file not readable", e)
            throw FileRefused(NotAddedReason.UNREADABLE)
        }
        // A single file whose bytes are not those of the first read was changed in between.
        if (ParquetVerify.crc32(bytes) != file.crc32) throw FileRefused(if (file.undecoded) NotAddedReason.DAMAGED else NotAddedReason.UNREADABLE)
        if (!file.undecoded) return bytes
        try {
            ParquetFile.wrap(bytes, SOURCE).use { parquet ->
                ImportPlace.disagreement(file.key, parquet)?.let { throw FileRefused(it) }
                ParquetIndexer.index(parquet, templates)
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: FileRefused) {
            throw e
        } catch (e: Exception) {
            failed("chosen file does not decode", e)
            throw FileRefused(NotAddedReason.DAMAGED)
        }
        return bytes
    }

    private fun failed(what: String, e: Exception) = log("$what, ${e::class.simpleName}")

    companion object {
        /** `ArchiveRecord.sourceDevice` of an imported file. */
        const val SOURCE: String = "import"

        /** A quarter hour of rows is far below one MiB on every board. */
        const val MAX_FILE_BYTES: Long = 16L * 1024 * 1024

        private const val MAGIC_BYTES = 4L
        private const val PARQUET = ".parquet"
        private const val ZIP = ".zip"
    }
}
