package space.opensensor.data.history

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.Dispatchers
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import space.opensensor.archive.ArchiveGates
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ArchiveWriters
import space.opensensor.archive.HivePartition
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.history.parquet.ParquetFile
import space.opensensor.data.history.parquet.ParquetFormatException
import kotlin.time.Clock

/**
 * Fills and repairs the history columns of the [ArchiveIndex] from the verified files themselves, the
 * same pass on both phones. Android runs it at process start and after a sync. iOS runs it at app
 * start and whenever the engine adds a record without index columns.
 *
 * [indexed] describes one file. [backfill] walks records that were never indexed (or whose last try
 * failed) in small batches, idempotently, safe to interrupt anywhere. [clearEstimates] takes the
 * estimated span an older app gave a file without UTC. A file the reader refuses, or whose footer has
 * another version ([ArchiveRecord.OTHER_FORMAT]), gets `indexError` and stays out of History. It remains in the archive untouched, the raw copy is the
 * source of truth and the index only describes it. Each row update runs under the thing gate of the
 * [writers], so a row the old file cleanup removed is never written back.
 */
class ArchiveIndexRepair(
    private val store: ArchiveStore,
    private val index: ArchiveIndex,
    private val io: CoroutineDispatcher = Dispatchers.Default,
    private val nowEpochMs: () -> Long = { Clock.System.now().toEpochMilliseconds() },
    private val log: (String) -> Unit = {},
    /** The archive's one set of writer gates, shared with sync. Each row update runs under its thing gate. */
    private val writers: ArchiveWriters = ArchiveGates(),
    /** Resolves each file's board template for its valid row count. */
    private val templates: FileTemplates = FileTemplates.SERVED,
    /**
     * Gets the footer `template.sha256` of each file that indexes, `BoardDescriptors.confirm` in the
     * app. Its failure is logged and never fails the index.
     */
    private val onTemplateDigest: suspend (String) -> Unit = {},
    /**
     * Gets the [TemplateLink] of each file that indexes while [templates] resolves nothing for its desc,
     * `TemplateHrefs.request` in the app (#260). It only queues, and its failure is logged and never fails
     * the index.
     */
    private val onTemplateLink: (TemplateLink) -> Unit = {},
) {
    private val mutex = Mutex()

    /**
     * [record] with its index columns filled from [reader]. Hands the footer `template.sha256` of a file
     * that indexes to [onTemplateDigest], and its [TemplateLink] to [onTemplateLink] when no template
     * resolves that desc. Never throws, except to cancel.
     */
    suspend fun indexed(record: ArchiveRecord, reader: suspend () -> ByteReader, nowEpochMs: Long = this.nowEpochMs()): ArchiveRecord {
        var footer: OpenSensorFooter? = null
        val indexed = indexRecord(record, reader, nowEpochMs) { footer = it }
        footer?.let(::unresolvedLink)?.let { link ->
            try {
                onTemplateLink(link)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("template link request failed: ${e::class.simpleName}")
            }
        }
        footer?.templateSha256?.let { digest ->
            try {
                onTemplateDigest(digest)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("template digest check failed: ${e::class.simpleName}")
            }
        }
        return indexed
    }

    /** The link of [footer] when it names a desc no template resolves, else null. */
    private fun unresolvedLink(footer: OpenSensorFooter): TemplateLink? =
        TemplateLink.of(footer)?.takeIf { templates.template(footer.dictionarySha256, footer.templateSha256) == null }

    private suspend fun indexRecord(record: ArchiveRecord, reader: suspend () -> ByteReader, nowEpochMs: Long, seen: (OpenSensorFooter) -> Unit): ArchiveRecord = try {
        val producer = producerThing(record.name)
        if (producer != null && producer != record.thing) {
            record.copy(
                indexedAtEpochMs = nowEpochMs,
                indexError = "file belongs to thing $producer, raw bytes kept, excluded from the history of thing ${record.thing}",
            )
        } else {
            val index = ParquetFile.open(reader(), record.name).use { file ->
                val footer = file.metadata.footer
                val owner = FooterOrigin.of(file.metadata.keyValueMetadata).thingId
                require(owner == null || owner == record.thing) { "file metadata belongs to another thing" }
                if (OpenSensorFooter.isOtherFormat(file.metadata.keyValueMetadata)) return@use null
                ParquetIndexer.index(file, templates).also { footer?.let(seen) }
            }
            // The columns could be read, but not what they mean. The span of an older index stays, for [ThingDays.held].
            index?.let { indexColumns(record, it, nowEpochMs) }
                ?: record.copy(indexedAtEpochMs = nowEpochMs, indexError = ArchiveRecord.OTHER_FORMAT, dictionarySha256 = null, templateSha256 = null)
        }
    } catch (e: CancellationException) {
        throw e
    } catch (e: ParquetFormatException) {
        record.copy(indexedAtEpochMs = nowEpochMs, indexError = e.message ?: "unreadable Parquet")
    } catch (e: Exception) {
        record.copy(indexedAtEpochMs = nowEpochMs, indexError = "I/O: ${e.message}")
    }

    private fun indexColumns(record: ArchiveRecord, index: ParquetIndex, nowEpochMs: Long): ArchiveRecord = record.copy(
        indexedAtEpochMs = nowEpochMs,
        indexError = null,
        rows = index.rows,
        rowGroups = index.rowGroups,
        bootId = index.bootId,
        purpose = index.purpose,
        utcRows = index.utcRows,
        firstUtcNs = index.firstUtcNs,
        lastUtcNs = index.lastUtcNs,
        firstMonoUs = index.firstMonoUs,
        lastMonoUs = index.lastMonoUs,
        firstSeq = index.firstSeq,
        lastSeq = index.lastSeq,
        dictionarySha256 = index.dictionarySha256,
        templateSha256 = index.templateSha256,
    )

    /**
     * Indexes up to [limit] records that need it and returns how many were updated (0 means nothing
     * is left). A record whose previous attempt failed is retried once per call, a newer reader may
     * accept it.
     */
    suspend fun backfill(limit: Int = 100): Int = mutex.withLock {
        withContext(io) {
            val pending = index.unindexed(limit)
            var done = 0
            for (record in pending) {
                val updated = if (store.exists(record.key)) {
                    indexed(record, { store.reader(record.key) })
                } else {
                    record.copy(indexedAtEpochMs = nowEpochMs(), indexError = "file missing from archive")
                }
                // A failed retry of an already failed record changes nothing. Skip the write so the loop ends.
                // One of another format is written, so it is not listed again.
                if (record.indexError != null && updated.indexError != null && (record.isOtherFormat || !updated.isOtherFormat)) continue
                // Only the index columns are repair's. The engine may have changed the rest meanwhile.
                writers.withThing(record.thing) { index.update(record.key) { latest -> withIndexColumns(latest, updated) } }
                done++
            }
            if (done > 0) log("indexed $done files (${pending.size} candidates)")
            done
        }
    }

    /** Runs [backfill] until nothing is left, bounded, then [clearEstimates]. */
    suspend fun backfillAll(maxBatches: Int = 50) {
        var remaining = maxBatches
        while (remaining > 0) {
            if (backfill() == 0) break
            remaining--
        }
        clearEstimates()
    }

    /**
     * Runs [backfillAll] until no record is left that was never indexed, at most [maxPasses] times. A
     * record put while a pass runs is caught by the next pass. Records whose last try failed do not
     * keep it going. A pass that throws ends it, the next trigger or start tries again.
     */
    suspend fun backfillUntilSettled(maxPasses: Int = 5) {
        var passes = 0
        do {
            try {
                backfillAll()
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                log("index repair stopped: ${e.message}")
                return
            }
            passes++
        } while (passes < maxPasses && neverIndexedWaiting())
    }

    /** [ArchiveIndex.unindexed] lists never indexed records first. */
    private suspend fun neverIndexedWaiting(): Boolean = index.unindexed(1).any { it.awaitsIndex }

    /**
     * Takes the estimated UTC span off every record that still has one. An older app dated rows without
     * UTC from their time since power on. No board has written such a row since firmware decision 0005,
     * and decision 0008 dropped the column the estimate read, so a day built from the span would hold no
     * row. The file itself stays in the archive. Returns how many records changed.
     */
    suspend fun clearEstimates(): Int = mutex.withLock {
        withContext(io) {
            var changed = 0
            for (thing in index.things()) {
                for (f in index.indexedForThing(thing)) {
                    if (f.estFirstUtcNs == null && f.estLastUtcNs == null && f.estAnchorFile == null) continue
                    writers.withThing(f.thing) {
                        index.update(f.key) { latest -> latest.copy(estFirstUtcNs = null, estLastUtcNs = null, estAnchorFile = null) }
                    }
                    changed++
                }
            }
            if (changed > 0) log("cleared the estimated time of $changed files")
            changed
        }
    }

    /**
     * The [TemplateLink]s of indexed files whose footer desc no template resolves, one per desc and at
     * most [limit], read from one footer each. Only links on the firmware template host
     * ([TemplateLink.isFirmwareTemplate]) count, so other hrefs never crowd one out. A sweep opens at
     * most [MAX_FOOTER_OPENS] footers whatever they hold, so a board writing many unresolved descs
     * with other hrefs cannot make it read without end. A file that fails to read is skipped. For
     * `TemplateHrefs.run`.
     */
    suspend fun unresolvedTemplateLinks(limit: Int = MAX_LINKS): List<TemplateLink> = withContext(io) {
        val links = LinkedHashMap<String, TemplateLink>()
        val skipped = HashSet<String>()
        var opened = 0
        for (thing in index.things()) {
            for (record in index.indexedForThing(thing)) {
                if (links.size >= limit) return@withContext links.values.toList()
                val desc = record.templateSha256?.lowercase() ?: continue
                if (desc in links || desc in skipped || templates.template(record.dictionarySha256, desc) != null) continue
                if (opened >= MAX_FOOTER_OPENS) return@withContext links.values.toList()
                opened++
                val link = try {
                    if (store.exists(record.key)) {
                        ParquetFile.open(store.reader(record.key), record.name).use { TemplateLink.of(it.metadata.footer) }
                    } else {
                        null
                    }
                } catch (e: CancellationException) {
                    throw e
                } catch (e: Exception) {
                    null
                }
                // Only an href TemplateHrefs would fetch counts toward the limit.
                if (link != null && link.desc == desc && TemplateLink.isFirmwareTemplate(link.href)) links[desc] = link else skipped += desc
            }
        }
        links.values.toList()
    }

    companion object {
        /** The most links one [unresolvedTemplateLinks] sweep returns. */
        const val MAX_LINKS = 16

        /** The most footers one [unresolvedTemplateLinks] sweep opens, as many as one run may fetch descs. */
        const val MAX_FOOTER_OPENS = TemplateLink.MAX_DESCS

        /** The thing inside the Hive path, which can differ from the archive namespace the file was saved under. */
        fun producerThing(name: String): String? = when (val partition = HivePartition.of(name)) {
            is HivePartition.Dated -> partition.thing
            is HivePartition.Unsynced -> partition.thing
            else -> null
        }

        /** [latest] with the index columns of [indexed], which repair filled from the file. Every other column stays as [latest] has it. */
        fun withIndexColumns(latest: ArchiveRecord, indexed: ArchiveRecord): ArchiveRecord = latest.copy(
            indexedAtEpochMs = indexed.indexedAtEpochMs,
            indexError = indexed.indexError,
            rows = indexed.rows,
            rowGroups = indexed.rowGroups,
            bootId = indexed.bootId,
            purpose = indexed.purpose,
            utcRows = indexed.utcRows,
            firstUtcNs = indexed.firstUtcNs,
            lastUtcNs = indexed.lastUtcNs,
            firstMonoUs = indexed.firstMonoUs,
            lastMonoUs = indexed.lastMonoUs,
            firstSeq = indexed.firstSeq,
            lastSeq = indexed.lastSeq,
            dictionarySha256 = indexed.dictionarySha256,
            templateSha256 = indexed.templateSha256,
        )
    }
}
