package space.opensensor.imports

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.flow.first
import kotlinx.coroutines.withContext
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveRecord
import space.opensensor.data.history.FileTemplates
import space.opensensor.data.history.ParquetIndexer
import space.opensensor.data.history.ThingDays
import space.opensensor.data.history.UtcColumns
import space.opensensor.data.history.parquet.DecodeBudget
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.sync.ArchiveCollector
import space.opensensor.data.sync.FileOutcome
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
 * also decode, every column of it, before it is stored, because nothing here can fetch it again and History reads it
 * later without a limit of its own. A stored file is never replaced.
 *
 * At most one recording is in memory at a time, never more than [MAX_FILE_BYTES] of it, and its columns may
 * decode to [MAX_DECODED_BYTES]. A single file is read once to place it and once to store it, so the bytes of
 * the others are not held meanwhile.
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
        val pauses = Pauses()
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
            // Asked once. A file that grows later is refused and never read at its new size.
            val size = source.size
            val head = source.exactly(0, minOf(size, MAGIC_BYTES).toInt())
            when {
                StoredZip.isZip(head) -> return findInZip(source, StoredZip.open(source, run.pauses), found, run)
                ParquetVerify.hasMagic(head, head) -> findSingle(source.name, null, source.name, size, { source.whole(size) }, found, run.pauses)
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

    private suspend fun ImportSource.whole(size: Long): ByteArray = if (this.size == size) exactly(0, size.toInt()) else throw ShortReadException()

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
            run.pauses.before(Pauses.ENTRY)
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
                null -> findSingle(source.name, entry.path, entry.path, entry.size, { zip.read(entry) }, found, run.pauses, entry.crc32)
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
        pauses: Pauses,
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
        var key: ArchiveKey? = null
        refusal(bytes, pauses) { file ->
            when (val place = ImportPlace.ofSingle(name, file)) {
                is Place.Nowhere -> place.reason
                is Place.At -> null.also { key = place.key }
            }
        }?.let { return it }
        found += Found(source, path, checkNotNull(key), size, crc32, undecoded = false, read)
        return null
    }

    /**
     * Why the recording in [bytes] is not taken, or null. [misplaced] looks at its place first. Then every
     * column is decoded and the file is indexed, within the limits below, whatever its sizes claim.
     */
    private suspend fun refusal(bytes: ByteArray, pauses: Pauses, misplaced: (ParquetFile) -> NotAddedReason?): NotAddedReason? {
        val budget = DecodeBudget(MAX_DECODED_BYTES)
        return try {
            ParquetFile.wrap(bytes, SOURCE, budget = budget).use { file ->
                if (file.numRows > MAX_ROWS || file.leaves.size > MAX_COLUMNS) return NotAddedReason.TOO_LARGE
                misplaced(file)?.let { return it }
                val eventTime = UtcColumns.eventLeaf(file.metadata)
                var times: ParquetIndexer.Range? = null
                for (leaf in file.leaves) {
                    pauses.before(file.numRows)
                    val values = file.readColumn(leaf)
                    if (leaf == eventTime) times = ParquetIndexer.rangeByDecoding(UtcColumns.toNs(values, UtcColumns.nanosPerUnit(leaf)))
                }
                val first = times?.min
                val last = times?.max
                val index = ParquetIndexer.index(file, templates)
                when {
                    // The index goes on without a column it could not read.
                    budget.exhausted -> NotAddedReason.TOO_LARGE
                    // The rows of one recording lie minutes apart. History builds each day from the first to the last.
                    first != null && last != null && ThingDays.moreThanADay(first, last) -> NotAddedReason.OTHER_TIME
                    // The index takes the times of the footer, so a footer that lies would put the rows on other days.
                    index.firstUtcNs != first || index.lastUtcNs != last -> NotAddedReason.DAMAGED
                    else -> null
                }
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed("chosen file does not decode", e)
            if (budget.exhausted) NotAddedReason.TOO_LARGE else NotAddedReason.DAMAGED
        }
    }

    private suspend fun store(found: List<Found>, run: Run, onDone: (Int) -> Unit) {
        var done = 0
        onDone(0)
        var stop: NotAddedReason? = null
        for ((thing, files) in found.groupBy { it.key.thing }) {
            val fates = Fates(files, run.pauses) { onDone(done + it) }
            stop = storeThing(thing, fates, stop) ?: stop
            fates.tell(run)
            done += files.size
        }
    }

    /** What became of the files of one sensor. */
    private class Fates(val files: List<Found>, val pauses: Pauses, private val onSettled: (Int) -> Unit) {
        private val fates = HashMap<Found, Fate>()

        /** The names with a record and no file, as the last comparison saw them. */
        var gone: Set<String> = emptySet()

        /** [reason] is null for a file that is in the archive now, [added] by this import or not. */
        private class Fate(val reason: NotAddedReason?, val added: Boolean)

        fun added(file: Found) = settle(file, Fate(null, added = true))
        fun alreadyHere(file: Found) = settle(file, Fate(null, added = false))
        fun notAdded(file: Found, reason: NotAddedReason) = settle(file, Fate(reason, added = false))

        fun reasonOf(file: Found): NotAddedReason? = fates[file]?.reason

        /** Whether the archive holds one of the files. */
        fun anyHere(): Boolean = fates.values.any { it.reason == null }

        /** The files without a fate. */
        fun open(): List<Found> = files.filter(::isOpen)

        fun isOpen(file: Found): Boolean = file !in fates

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
     * first has its fate. If the first was stored, the second is the same or a conflict. If it was bad, the
     * others are checked one after another until a good one is found, so many bad files of one name do not take
     * a round each. With [stop], the full disk that ended the import, it only tells which files are here
     * already. Returns the reason that also ends the import for the other sensors, or null. Any other failure
     * is one of this sensor.
     */
    private suspend fun storeThing(thing: String, fates: Fates, stop: NotAddedReason?): NotAddedReason? {
        val coordinator = collector.coordinator
        if (!coordinator.tryAdmit(thing)) {
            fates.rest(NotAddedReason.BUSY)
            return null
        }
        try {
            var first = true
            while (true) {
                val waiting = compare(thing, fates)
                // An import that was stopped after its first file may have left this sensor without its source.
                if (first && waiting.isEmpty() && fates.anyHere()) collector.noteSource(thing)
                if (stop != null) fates.rest(stop)
                if (stop != null || waiting.isEmpty()) return null
                val next = LinkedHashMap<String, Found>()
                for ((name, files) in waiting) (if (first || files.size == 1) files[0] else firstGood(files, fates))?.let { next[name] = it }
                first = false
                if (next.isNotEmpty()) storeRound(thing, next, fates)
                // The storage refused a good file, so another copy of it would fail the same way.
                for ((name, file) in next) if (fates.reasonOf(file) == NotAddedReason.STORAGE) fates.rest(NotAddedReason.STORAGE, waiting.getValue(name))
            }
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            failed("import stopped", e)
            val reason = if (e is InsufficientSpaceException) NotAddedReason.NO_SPACE else NotAddedReason.STORAGE
            if (reason == NotAddedReason.NO_SPACE) fates.full()
            tellWhatIsHere(thing, fates)
            fates.rest(reason)
            return reason.takeIf { it == NotAddedReason.NO_SPACE }
        } finally {
            coordinator.release(thing)
        }
    }

    /** The first of [files] that passes its check. The ones before it have their fate afterwards. */
    private suspend fun firstGood(files: List<Found>, fates: Fates): Found? {
        for (file in files) {
            currentCoroutineContext().ensureActive()
            try {
                checkedBytes(file, fates.pauses)
                return file
            } catch (e: FileRefused) {
                fates.notAdded(file, e.reason)
            }
        }
        return null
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
        collector.collectWhole(
            thing,
            SOURCE,
            waiting.values.map { Frame.File(it.size, it.key.name) },
            gone = fates.gone,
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
                checkedBytes(file, fates.pauses)
            } catch (e: FileRefused) {
                refused[entry.name] = e.reason
                return@collectWhole WholeRead.Refused("the chosen file failed its check")
            }
            WholeRead.Bytes(bytes, file.crc32)
        }
        // The plan drops a file only when the archive changed after the comparison, as when the janitor takes in a
        // file without a record. The same bytes are here then, anything else is a conflict.
        if (waiting.values.any(fates::isOpen)) compare(thing, fates)
        fates.rest(NotAddedReason.CONFLICT, waiting.values)
    }

    /**
     * Sorts out what the archive holds. The plan of the collector counts an equal size as the same file, which
     * is right for a board whose files never change. Here only the CRC-32 says so, for a zip the one its directory
     * states, so a second import of a large zip reads none of the files that are here. Returns the files that
     * are not here, by name.
     */
    private suspend fun compare(thing: String, fates: Fates): Map<String, List<Found>> {
        val here = index.observeThing(thing).first().associateBy { it.name }
        // A record alone does not bring its readings back, so a file that is gone may come in again.
        fates.gone = collector.missing(thing, fates.open().mapNotNullTo(HashSet()) { file -> file.key.name.takeIf { it in here } })
        val removed = collector.coordinator.pruned.forThing(thing).mapTo(HashSet()) { it.name to it.bytes }
        val waiting = LinkedHashMap<String, ArrayList<Found>>()
        for (file in fates.open()) {
            fates.pauses.before(Pauses.ENTRY)
            val record = here[file.key.name].takeIf { file.key.name !in fates.gone }
            when {
                record != null -> if (record.matches(file.size, file.crc32)) fates.alreadyHere(file) else fates.notAdded(file, NotAddedReason.CONFLICT)
                (file.key.name to file.size) in removed -> fates.notAdded(file, NotAddedReason.REMOVED)
                else -> waiting.getOrPut(file.key.name) { ArrayList(1) } += file
            }
        }
        return waiting
    }

    private class FileRefused(val reason: NotAddedReason) : Exception("file refused, $reason")

    /** The bytes of [file], which match its CRC-32, belong to its place and decode. Throws [FileRefused] otherwise. */
    private suspend fun checkedBytes(file: Found, pauses: Pauses): ByteArray {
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
        if (file.undecoded) refusal(bytes, pauses) { ImportPlace.disagreement(file.key, it) }?.let { throw FileRefused(it) }
        return bytes
    }

    private fun failed(what: String, e: Exception) = log("$what, ${e::class.simpleName}")

    companion object {
        /** `ArchiveRecord.sourceDevice` of an imported file. */
        const val SOURCE: String = ArchiveRecord.IMPORTED

        /** A quarter hour of rows is far below one MiB on every board. */
        const val MAX_FILE_BYTES: Long = 16L * 1024 * 1024

        /**
         * What reading one recording may cost ([DecodeBudget]). The largest of the 3,432 recordings measured on
         * 2026-12-26 has 87,654 bytes, 180 rows of 77 columns and 74 KB of pages. Another one has 88 columns.
         */
        const val MAX_DECODED_BYTES: Long = 32L * 1024 * 1024
        const val MAX_ROWS: Long = 100_000
        const val MAX_COLUMNS: Int = 1_000

        private const val MAGIC_BYTES = 4L
        private const val PARQUET = ".parquet"
        private const val ZIP = ".zip"
    }
}
