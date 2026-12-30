package space.opensensor.data.sync

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineDispatcher
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import space.opensensor.archive.ArchiveIndex
import space.opensensor.archive.ArchiveKey
import space.opensensor.archive.ArchiveLayout
import space.opensensor.archive.ArchiveRecord
import space.opensensor.archive.ArchiveStore
import space.opensensor.archive.ArchiveVerifier
import space.opensensor.archive.PartialMeta
import space.opensensor.data.ble.AuthFailedException
import space.opensensor.data.ble.DeviceBusyException
import space.opensensor.data.ble.DeviceErrorException
import space.opensensor.data.ble.DeviceSession
import space.opensensor.data.ble.ProtocolViolationException
import space.opensensor.data.ble.WindowLostException
import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.protocol.Sha256
import space.opensensor.data.protocol.toHex
import space.opensensor.link.LinkTimeoutException
import space.opensensor.link.TimeoutPhase
import space.opensensor.storage.AlreadyCommitted
import space.opensensor.storage.StorageException
import space.opensensor.storage.ioDispatcher
import space.opensensor.sync.nowEpochMs

/**
 * Fills a record's index columns (rows, time span) from the committed file, in the same write as the
 * record itself. Android reads the Parquet footer here. A platform without a history index keeps the
 * record as it is. Never throws: a file the reader refuses gets `indexError` and stays archived.
 */
fun interface ArchiveRecordIndexer {
    suspend fun indexed(record: ArchiveRecord): ArchiveRecord

    companion object {
        /** Stores the receipt columns only. */
        val None: ArchiveRecordIndexer = ArchiveRecordIndexer { it }
    }
}

/** What a link that reads one whole file at once brought back, for [SyncEngine.storeWhole]. */
sealed interface WholeRead {
    /** Every byte the device sent, with the CRC-32 it stated for the file. Not checked yet. */
    class Bytes(val bytes: ByteArray, val crc32: Long) : WholeRead

    /** The device answered that it cannot send this file. [message] never quotes device output. */
    class Refused(val message: String, val error: ProtocolError? = null) : WholeRead

    /** The file kept arriving damaged or incomplete. [message] never quotes device output. */
    class Broken(val message: String) : WholeRead
}

/**
 * The per-file half of the phone sync algorithm in the firmware repository's
 * `docs/shared/ble-sync-protocol.md`, shared by Android and iOS:
 *
 * ```
 * OPEN name → OPENED handle,size,crc32
 * loop offset < size: READ handle, offset, window ≤ max_read → CHUNK × n, READ_END next_offset
 * verify size, CRC-32, PAR1 magic; write under original Hive path; record SHA-256
 * CLOSE handle
 * ```
 *
 * Chunks are written at their absolute offsets into the [ArchiveStore] partial so an interrupted
 * transfer resumes after re-`OPEN` as long as `size` and `crc32` still match. A file is synced only
 * after [ArchiveVerifier] passed, the store committed it and the [ArchiveIndex] holds its record.
 *
 * A window that arrives incomplete ([WindowLostException]: notifications were lost between the
 * device and this code) is re-read from the last good offset (`READ` is idempotent on an immutable
 * file) up to [WINDOW_RETRIES] times with a short backoff. Only when the same window keeps failing is
 * the *file* marked [FileOutcome.Failed]. The sync goes on with the next file. Each lost window
 * halves the link's [AdaptiveReadWindow] and clean windows grow it back toward `max_read`.
 */
class SyncEngine(
    private val store: ArchiveStore,
    private val index: ArchiveIndex,
    private val indexer: ArchiveRecordIndexer = ArchiveRecordIndexer.None,
    /** `windowRetryBackoffMs × attempt` between re-reads of a lost window. Tests shorten it. */
    private val windowRetryBackoffMs: Long = WINDOW_RETRY_BACKOFF_MS,
    private val clock: () -> Long = ::nowEpochMs,
    /**
     * The archive's one [DeviceCoordinator], shared with every writer there: its writer lease per file,
     * its thing gate around each index write, and its tombstones of files the user removed.
     */
    val coordinator: DeviceCoordinator = DeviceCoordinator(),
    /**
     * One line per file this phone failed to store, [logName] and error class and message only, and one
     * per change of a link's `READ` window, its old and new length and the reason (#98).
     */
    private val log: (String) -> Unit = {},
    /** Where partial files are written, one file at a time. Tests pass their virtual-time dispatcher. */
    private val io: CoroutineDispatcher = ioDispatcher,
) {
    /**
     * Reports each settled file once to [onSettled], before the cancellable CLOSE. A Synced result
     * means verified bytes are committed and indexed, even when Stop cancels the wait for CLOSED
     * afterwards.
     */
    suspend fun download(
        session: DeviceSession,
        thing: String,
        sourceDevice: String,
        name: String,
        expectedBytes: Long,
        maxRead: Int,
        onSettled: (FileOutcome) -> Unit = {},
        onProgress: (FileProgress) -> Unit,
    ): FileOutcome = leased(thing, name, expectedBytes, onSettled) { key ->
        downloadLocked(session, key, sourceDevice, expectedBytes, maxRead, onSettled, onProgress)
    }

    /**
     * The same file rules for a link that has no `OPEN`, `READ` and resume, such as the serial console,
     * which prints one whole file and gives its CRC-32 last. [read] runs under the writer lease and
     * brings the bytes and that CRC-32. They pass the same size, CRC-32 and `PAR1` check in memory
     * first, so bad bytes never touch a partial another link left, and then take the same partial,
     * check, commit and index path as [download].
     */
    suspend fun storeWhole(
        thing: String,
        sourceDevice: String,
        name: String,
        expectedBytes: Long,
        onSettled: (FileOutcome) -> Unit = {},
        read: suspend ((FileProgress) -> Unit) -> WholeRead,
        onProgress: (FileProgress) -> Unit,
    ): FileOutcome = leased(thing, name, expectedBytes, onSettled) { key ->
        val outcome = when (val whole = read(onProgress)) {
            is WholeRead.Refused -> FileOutcome.DeviceError(name, whole.error, whole.message)
            is WholeRead.Broken -> FileOutcome.Failed(name, whole.message)
            is WholeRead.Bytes -> try {
                storeBytes(key, whole, PartialMeta(expectedBytes, whole.crc32), sourceDevice, onProgress)
            } catch (e: StorageFault) {
                storageFailed(key, e)
            }
        }
        outcome.also(onSettled)
    }

    private suspend fun storeBytes(
        key: ArchiveKey,
        whole: WholeRead.Bytes,
        meta: PartialMeta,
        sourceDevice: String,
        onProgress: (FileProgress) -> Unit,
    ): FileOutcome {
        val received = ArchiveVerifier.verify(ByteArrayReader(whole.bytes), meta)
        if (!received.ok) return FileOutcome.Mismatch(key.name, received.describe())
        if (storage { store.exists(key) }) return storage { adoptExisting(key, meta, sourceDevice, onProgress) }
        // Written from zero even over a partial of the same file, whose own bytes were never checked.
        val partial = storage { store.openPartial(key, meta) }
        coroutineScope {
            val writer = ArchiveWriter(partial, this, io)
            try {
                writer.write(0, whole.bytes)
                writer.finish()
            } finally {
                writer.abandon()
            }
        }
        val (stored, sha256) = storage { store.reader(key, partial = true).use { verifyAndHash(it, meta) } }
        if (!stored.ok) {
            storage { store.discardPartial(key) }
            return FileOutcome.Mismatch(key.name, stored.describe())
        }
        return commitVerified(key, meta, sha256, sourceDevice, onProgress)
    }

    /** Runs [block] under the writer lease of a safe [name] the user has not removed from this phone. */
    private suspend fun leased(
        thing: String,
        name: String,
        expectedBytes: Long,
        onSettled: (FileOutcome) -> Unit,
        block: suspend (ArchiveKey) -> FileOutcome,
    ): FileOutcome {
        if (!ArchiveLayout.isArchiveName(name)) return FileOutcome.Failed(name, "refusing unsafe name").also(onSettled)
        // An unsafe thing is a caller bug (the device identity was validated), so it throws.
        val key = ArchiveKey(thing, name)
        return coordinator.withWriter(key) {
            // The old file cleanup writes its tombstone under this same lease. A run planned before the
            // user removed the file finds it here and opens nothing, the planner's REMOVED rule again.
            val removed = try {
                index.get(key) == null && coordinator.removedByUser(key, expectedBytes)
            } catch (e: CancellationException) {
                throw e
            } catch (e: Exception) {
                return@withWriter FileOutcome.Failed(name, "storage ${e::class.simpleName}", storage = true).also(onSettled)
            }
            if (removed) {
                FileOutcome.Removed(name).also(onSettled)
            } else {
                block(key)
            }
        }
    }

    private suspend fun downloadLocked(
        session: DeviceSession,
        key: ArchiveKey,
        sourceDevice: String,
        expectedBytes: Long,
        maxRead: Int,
        onSettled: (FileOutcome) -> Unit,
        onProgress: (FileProgress) -> Unit,
    ): FileOutcome {
        val name = key.name
        val opened = try {
            session.open(name)
        } catch (e: DeviceErrorException) {
            if (e.endsSession) throw e
            return FileOutcome.DeviceError(name, e.protocolError, e.message ?: "OPEN failed").also(onSettled)
        }
        val handle = opened.handle
        if (opened.size != expectedBytes || (opened.name.isNotEmpty() && opened.name != name)) {
            // Nothing was read, so the handle is closed like any finished file.
            val outcome = if (opened.size != expectedBytes) {
                FileOutcome.Mismatch(name, "LIST said $expectedBytes bytes but OPENED says ${opened.size}; the file is supposed to be immutable")
            } else {
                FileOutcome.Mismatch(name, "OPENED echoed a different name: ${opened.name}")
            }
            try {
                onSettled(outcome)
                return outcome
            } finally {
                closeHandle(session, handle)
            }
        }
        // Set once the file reached an outcome with the link still usable. Anything else (Stop, a
        // lost link, a session error) leaves the CLOSE to the link, so nothing waits for it here.
        var settled = false
        try {
            val outcome = try {
                transfer(session, key, opened, sourceDevice, maxRead, onProgress)
            } catch (e: StorageFault) {
                // The link and the session are fine, so the collector decides whether the next file runs.
                storageFailed(key, e)
            } catch (e: DeviceErrorException) {
                if (e.endsSession) throw e
                FileOutcome.DeviceError(name, e.protocolError, e.message ?: "device error")
            }
            settled = true
            onSettled(outcome)
            return outcome
        } finally {
            if (settled) closeHandle(session, handle) else session.oweClose(handle)
        }
    }

    /**
     * This phone's archive failed for the file of [key]. Only a [StorageException] message is known to
     * be free of paths and thing ids, so any other cause reports its class alone.
     */
    private fun storageFailed(key: ArchiveKey, fault: StorageFault): FileOutcome {
        val cause = fault.cause ?: fault
        val reason = if (cause is StorageException) "storage ${cause::class.simpleName}: ${cause.message}" else "storage ${cause::class.simpleName}"
        log("${logName(key)} not saved, $reason")
        return FileOutcome.Failed(key.name, reason, storage = true)
    }

    /**
     * `CLOSE` as a regular request. Cancelled before it was written, the link owes it. Once written,
     * the link drains its reply. The device also closes on the next `OPEN` or on disconnect.
     */
    private suspend fun closeHandle(session: DeviceSession, handle: Int) {
        try {
            session.close(handle)
        } catch (e: CancellationException) {
            throw e
        } catch (e: Exception) {
            log("CLOSE $handle not confirmed, ${e::class.simpleName}")
        }
    }

    private suspend fun transfer(
        session: DeviceSession,
        key: ArchiveKey,
        opened: Frame.Opened,
        sourceDevice: String,
        maxRead: Int,
        onProgress: (FileProgress) -> Unit,
    ): FileOutcome {
        val name = key.name
        val handle = opened.handle
        val meta = PartialMeta(opened.size, opened.crc32)

        // Another collector may have committed while this caller waited for its writer lease.
        // Verify again against OPENED, and never replace immutable history with different bytes.
        if (storage { store.exists(key) }) return storage { adoptExisting(key, meta, sourceDevice, onProgress) }

        var windowsRecovered = 0
        var retriedWithoutPartial = false
        while (true) {
            val partial = storage { store.openPartial(key, meta) }
            val resumeFrom = partial.resumeFrom
            val progress = FileProgressReporter(name, opened.size, resumeFrom, onProgress)
            progress.report(resumeFrom, windowsRecovered)
            val failed = coroutineScope {
                val writer = ArchiveWriter(partial, this, io)
                try {
                    readAll(session, name, handle, opened.size, maxRead, writer, progress, windowsRecovered) { windowsRecovered = it }
                        ?.let { return@coroutineScope it }
                    storage { writer.finish() }
                    null
                } finally {
                    writer.abandon()
                    // On Stop or failure, show the bytes actually on disk, which is where resume starts.
                    progress.report(writer.written, windowsRecovered, force = true)
                }
            }
            if (failed != null) return failed

            val (verdict, sha256) = storage { store.reader(key, partial = true).use { verifyAndHash(it, meta) } }
            if (!verdict.ok) {
                storage { store.discardPartial(key) }
                // The meta records only the device's size and CRC, not a checksum of the partial
                // prefix. A corrupted prefix can therefore survive resume and fail the final check.
                // Re-read once from zero while this handle is still open, rather than making the
                // owner wait for another scheduled or manual sync.
                if (resumeFrom > 0 && !retriedWithoutPartial) {
                    retriedWithoutPartial = true
                    continue
                }
                return FileOutcome.Mismatch(name, verdict.describe())
            }
            return commitVerified(key, meta, sha256, sourceDevice, onProgress)
        }
    }

    /** Commits the partial of [key], whose bytes were just checked against [meta], and records it. */
    private suspend fun commitVerified(
        key: ArchiveKey,
        meta: PartialMeta,
        sha256: String,
        sourceDevice: String,
        onProgress: (FileProgress) -> Unit,
    ): FileOutcome {
        // A final that appeared since [key] was checked (another process, or a crash after an
        // earlier commit) is never replaced. The waiter's path re-checks it against OPENED.
        val committed = storage {
            dropRecordOfALostFile(key, meta)
            try {
                store.commit(key)
                true
            } catch (_: AlreadyCommitted) {
                false
            }
        }
        if (!committed) return storage { adoptExisting(key, meta, sourceDevice, onProgress) }
        val record = ArchiveRecord(
            thing = key.thing,
            name = key.name,
            bytes = meta.size,
            crc32 = meta.crc32,
            sha256 = sha256,
            syncedAtEpochMs = clock(),
            sourceDevice = sourceDevice,
        )
        // Index the verified bytes now (rows, time span, …) so History never has to re-open the file.
        // A file the reader refuses keeps its record with `indexError`. The archive copy is untouched.
        storage {
            val indexed = indexer.indexed(record)
            coordinator.withThing(key.thing) { index.put(indexed) }
        }
        return FileOutcome.Synced(key.name, meta.size, sha256)
    }

    /**
     * Removes the record of [key] when its file is gone and it does not describe the bytes of [meta], which come next. Else a new
     * record that cannot be written would leave the old one beside bytes it does not match, and no later try could tell.
     * Without a record the next try or the janitor takes the file in.
     */
    private suspend fun dropRecordOfALostFile(key: ArchiveKey, meta: PartialMeta) {
        val old = index.get(key) ?: return
        if ((old.bytes == meta.size && old.crc32 == meta.crc32) || store.exists(key)) return
        coordinator.withThing(key.thing) { index.remove(key) }
    }

    /**
     * `READ` windows from the writer's resume point to [size]. Each chunk is only queued for
     * [writer], so the frames keep flowing while the disk works. Null when every byte was queued,
     * or the outcome that ends this file. A `CHUNK` that ends past [size] is never queued. It is a
     * [ProtocolViolationException], which ends the attempt.
     */
    private suspend fun readAll(
        session: DeviceSession,
        name: String,
        handle: Int,
        size: Long,
        maxRead: Int,
        writer: ArchiveWriter,
        progress: FileProgressReporter,
        recoveredBefore: Int,
        recovered: (Int) -> Unit,
    ): FileOutcome? {
        var offset = writer.written
        var windowsRecovered = recoveredBefore
        // The device's max_read is the cap, the link's AIMD window picks the length under it (#98).
        val window = session.readWindow(maxRead)
        var attempt = 0
        while (offset < size) {
            currentCoroutineContext().ensureActive()
            val before = offset
            val end = try {
                session.read(handle, offset, window.current.toLong()) { chunk ->
                    if (chunk.offset + chunk.payload.size > size) {
                        throw ProtocolViolationException("CHUNK ends at ${chunk.offset + chunk.payload.size}, past the OPENED size $size")
                    }
                    when {
                        chunk.offset == offset -> {
                            writer.write(chunk.offset, chunk.payload)
                            offset += chunk.payload.size
                        }
                        // Duplicate or overlapping chunk: the bytes are identical (immutable file), keep going.
                        chunk.offset < offset -> {
                            val overlap = (offset - chunk.offset).toInt()
                            if (overlap < chunk.payload.size) {
                                writer.write(offset, chunk.payload.copyOfRange(overlap, chunk.payload.size))
                                offset = chunk.offset + chunk.payload.size
                            }
                        }
                        // The session checks continuity before calling us. This is a safety net.
                        else -> throw WindowLostException(offset, "gap in stream: expected offset $offset, got CHUNK at ${chunk.offset}")
                    }
                    progress.report(offset, windowsRecovered)
                }
            } catch (e: WindowLostException) {
                window.change("lost window") { onLost() }
                attempt++
                // Bytes queued before the gap are good (absolute offsets). The next READ starts at
                // our own `offset`, never the device's count (e.receivedUpTo is the session's view of it).
                if (WindowRetryPolicy.givesUp(attempt)) {
                    return FileOutcome.Failed(
                        name,
                        "window at $offset lost $attempt× in a row (last: ${e.message}); " +
                            "notifications keep getting lost on this link, move closer and retry"
                    )
                }
                delay(WindowRetryPolicy.backoffMs(attempt, windowRetryBackoffMs))
                continue
            } catch (e: LinkTimeoutException) {
                // A reply that stalled on a link that is still up (#98). The link has abandoned the
                // READ, sent ABORT and drains what is left before it admits the next request, and the
                // contract resumes a stopped READ from the phone's own offset. So the window halves
                // and the same bytes are asked again, smaller. A timeout is never clean. A send
                // timeout, or one past the retry budget, ends the attempt as before.
                if (e.timeout.phase != TimeoutPhase.FIRST_FRAME && e.timeout.phase != TimeoutPhase.INTER_FRAME) throw e
                window.change("${e.timeout.phase} timeout") { onLost() }
                attempt++
                if (WindowRetryPolicy.givesUp(attempt)) throw e
                delay(WindowRetryPolicy.backoffMs(attempt, windowRetryBackoffMs))
                continue
            }
            if (!end.ok) {
                return FileOutcome.DeviceError(
                    name,
                    ProtocolError.fromCode(end.status),
                    "READ ended with status ${end.status}: ${ProtocolError.describe(end.status)}"
                )
            }
            if (offset == before && offset < size) {
                return FileOutcome.Failed(name, "READ at $offset returned no data before end of file")
            }
            window.change("clean windows") { onClean() }
            if (attempt > 0) {
                windowsRecovered++
                recovered(windowsRecovered)
                attempt = 0
                progress.report(offset, windowsRecovered)
            }
        }
        return null
    }

    /**
     * The file name of [key] for the log, never its folders, since the sensor chose the path and a folder
     * carries its full id. A file name that starts with `thing=` or holds the id has that part redacted.
     */
    private fun logName(key: ArchiveKey): String {
        val file = key.name.substringAfterLast('/')
        return if (file.startsWith("thing=")) "thing=$REDACTED" else file.replace(key.thing, REDACTED)
    }

    /** Runs [step] on this window and logs its length when it changed. A step at the cap or the floor is silent. */
    private inline fun AdaptiveReadWindow.change(reason: String, step: AdaptiveReadWindow.() -> Unit) {
        val before = current
        step()
        if (current != before) log("READ window $before to $current bytes, $reason")
    }

    /** The waiter's path: the file was committed while it waited. Rechecks the bytes and the record. */
    private suspend fun adoptExisting(
        key: ArchiveKey,
        meta: PartialMeta,
        sourceDevice: String,
        onProgress: (FileProgress) -> Unit,
    ): FileOutcome {
        val name = key.name
        // A destination that cannot be opened (a directory, say) is this phone's storage fault, not a
        // conflict with the device: the caller's storage wrapper fails this file and keeps the partial.
        val (verdict, sha256) = store.reader(key).use { verifyAndHash(it, meta) }
        if (!verdict.ok) return FileOutcome.Mismatch(name, "existing archive conflicts with device: ${verdict.describe()}")
        val fresh = ArchiveRecord(
            thing = key.thing,
            name = name,
            bytes = meta.size,
            crc32 = meta.crc32,
            sha256 = sha256,
            syncedAtEpochMs = clock(),
            sourceDevice = sourceDevice,
        )
        // The footer is read before the gate, as on the commit path, so the gate is held only for the row.
        val indexed = if (index.get(key) == null) indexer.indexed(fresh) else null
        val conflict = coordinator.withThing(key.thing) {
            val row = index.get(key)
            // An older iOS receipt holds size and CRC only. Its empty fingerprint is filled, never compared.
            val knownSha = row?.sha256?.takeIf { it.isNotEmpty() }
            if (row != null && (row.bytes != meta.size || row.crc32 != meta.crc32 || (knownSha != null && knownSha != sha256))) {
                return@withThing true
            }
            if (row != null && knownSha == null) {
                index.put(row.copy(sha256 = sha256))
            } else if (row == null) {
                // A row that went in between leaves the record unindexed, and index repair fills it later.
                index.put(indexed ?: fresh)
            }
            false
        }
        if (conflict) return FileOutcome.Mismatch(name, "existing archive conflicts with its recorded fingerprint")
        store.discardPartial(key)
        onProgress(FileProgress(name, meta.size, meta.size, meta.size))
        return FileOutcome.Synced(name, meta.size, sha256, alreadyArchived = true)
    }

    /** Size, CRC-32 and `PAR1` in one streamed pass, with the SHA-256 of the same bytes. */
    private fun verifyAndHash(reader: ByteReader, meta: PartialMeta): Pair<ParquetVerify.Result, String> {
        val sha = Sha256()
        val verdict = ArchiveVerifier.verify(reader, meta) { bytes, n -> sha.update(bytes, 0, n) }
        val hex = sha.digest().toHex()
        return verdict to hex
    }

    /** Runs one [ArchiveStore] or [ArchiveIndex] call. Its failure becomes a [StorageFault] for this file. */
    private inline fun <T> storage(block: () -> T): T = try {
        block()
    } catch (e: CancellationException) {
        throw e
    } catch (e: StorageFault) {
        throw e
    } catch (e: Exception) {
        throw StorageFault(e)
    }

    /**
     * An error about the session, not the file: the LAN token was refused, the sensor is busy, or an
     * `ERROR` for op 0. Every later file would fail the same way, so the run ends with it instead.
     */
    private val DeviceErrorException.endsSession: Boolean
        get() = this is AuthFailedException || this is DeviceBusyException || frame.op == 0

    companion object {
        /** Re-reads of one window before the file is given up ([WindowRetryPolicy.RETRIES]). */
        const val WINDOW_RETRIES = WindowRetryPolicy.RETRIES

        /** Base of the linear backoff between re-reads ([WindowRetryPolicy.BACKOFF_MS]). */
        const val WINDOW_RETRY_BACKOFF_MS = WindowRetryPolicy.BACKOFF_MS

        /** Stands in the log for a sensor id. */
        private const val REDACTED = "[redacted]"
    }
}
