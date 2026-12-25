package space.opensensor.usb

import kotlinx.coroutines.CancellationException
import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.coroutineScope
import kotlinx.coroutines.delay
import kotlinx.coroutines.launch
import kotlinx.coroutines.sync.Mutex
import kotlinx.coroutines.sync.withLock
import kotlinx.coroutines.withContext
import kotlinx.coroutines.withTimeoutOrNull
import space.opensensor.archive.ArchiveLayout
import space.opensensor.data.protocol.Frame
import space.opensensor.data.protocol.ParquetVerify
import space.opensensor.data.protocol.ProtocolError
import space.opensensor.data.sync.FileProgress
import space.opensensor.data.sync.FileProgressReporter
import space.opensensor.data.sync.WholeRead
import space.opensensor.link.DisconnectCause
import space.opensensor.link.LinkClosedException
import space.opensensor.link.TimeoutPhase
import kotlin.time.ComparableTimeMark
import kotlin.time.Duration
import kotlin.time.TimeSource

/**
 * What the console says about the sensor on the cable. [thing] is the id its files are kept under,
 * the same one Bluetooth and Wi-Fi report. [schema] names the board's column set, and the two digests
 * resolve its board template (`TemplateIndex.resolve`), or are null when the board did not say them.
 * The console does not say the hardware id, the firmware version or the protocol version.
 */
data class SerialIdentity(
    val thing: String,
    val schema: String,
    val dictionarySha256: String? = null,
    val templateSha256: String? = null,
)

/**
 * The finished files the board printed. [outOfBounds] names files too small or too large for the
 * board to serve. [damagedLines] counts lines that could not be read or name no archive file. The board prints no
 * file count, so a listing never proves that it is complete.
 */
class SerialListing(val files: List<Frame.File>, val outOfBounds: List<String>, val damagedLines: Int)

/**
 * The read only half of the firmware's serial console (`parquet status`, `schema`, `list` and `get`).
 * It asks one command at a time and finds the answer between the log lines the board keeps printing.
 *
 * - Lines may end anywhere in a chunk, and other text may stand before a reply on its line.
 * - A damaged file is read to its end, so its rest never mixes with the next answer, and then asked
 *   again. A command can be repeated freely, since every one of them only reads.
 * - A busy board is asked again after a pause and then ends the run as [DisconnectCause.Busy]. A lost
 *   cable, a silent board and a refused command end it as a [LinkClosedException] too.
 * - No message, outcome or exception holds text the board printed, except checked file names.
 *
 * Make one with [use].
 */
class SerialArchiveClient private constructor(
    private val port: SerialPort,
    private val chunks: ReceiveChannel<ByteArray>,
    private val limits: SerialLimits,
    private val time: TimeSource.WithComparableMarks,
) {
    private val oneCommand = Mutex()
    private val lines = SerialLines(limits.lineBytes)
    private val replies = ArrayDeque<SerialReply>()

    /** Asks which Thing and which board template is on the cable. */
    suspend fun identify(): SerialIdentity = oneCommand.withLock {
        val status = repeated(SerialCommand.Status) { readStatus() }.orThrow()
        // The template only helps to name the board before its first file, so a board that does not
        // print it is still collected. Each file footer names its template too.
        val schema = (repeated(SerialCommand.Schema) { readSchema() } as? Attempt.Done)?.value
        SerialIdentity(status.thing, status.schema, schema?.dictionarySha256, schema?.templateSha256)
    }

    private suspend fun readStatus(): Attempt<SerialReply.Status> {
        val answers = Answers(limits.oneAnswer)
        while (true) {
            when (val reply = answers.next()) {
                null -> return Attempt.Silent
                is SerialReply.Status -> return Attempt.Done(reply)
                SerialReply.Damaged, SerialReply.Restarted -> return Attempt.Damaged
                else -> commandFailure(reply)?.let { return it }
            }
        }
    }

    private suspend fun readSchema(): Attempt<SerialReply.SchemaBegin> {
        var begin: SerialReply.SchemaBegin? = null
        val answers = Answers(limits.oneAnswer)
        while (true) {
            when (val reply = answers.next()) {
                null -> return Attempt.Silent
                is SerialReply.SchemaBegin -> begin = reply
                SerialReply.SchemaEnd -> return begin?.let { Attempt.Done(it) } ?: Attempt.Damaged
                SerialReply.Restarted -> return Attempt.Damaged
                else -> commandFailure(reply)?.let { return it }
            }
        }
    }

    /** Every finished file the board has on its card and flash. */
    suspend fun list(): SerialListing = oneCommand.withLock { repeated(SerialCommand.ListFiles) { readList() }.orThrow() }

    private suspend fun readList(): Attempt<SerialListing> {
        val files = LinkedHashMap<String, Frame.File>()
        val outOfBounds = LinkedHashSet<String>()
        var damaged = 0
        val answers = Answers(limits.listing)
        while (true) {
            when (val reply = answers.next()) {
                null -> return if (files.isEmpty() && damaged == 0) Attempt.Silent else Attempt.Damaged
                is SerialReply.FileEntry -> if (!ArchiveLayout.isArchiveName(reply.name)) {
                    damaged++
                } else {
                    if (reply.bytes in SERVED) files[reply.name] = Frame.File(reply.bytes, reply.name) else outOfBounds += reply.name
                    if (files.size + outOfBounds.size > limits.listedFiles) {
                        throw LinkClosedException(DisconnectCause.FramingViolation("too many files listed"))
                    }
                }
                SerialReply.Damaged -> damaged++
                SerialReply.ListEnd -> return Attempt.Done(SerialListing(files.values.toList(), outOfBounds.toList(), damaged))
                SerialReply.Restarted -> return Attempt.Damaged
                is SerialReply.Failed -> when {
                    reply.operation == SerialReply.Operation.LIST && reply.reason == SerialReply.Reason.BUSY_LIST -> return Attempt.Busy
                    reply.operation == SerialReply.Operation.LIST -> throw LinkClosedException(DisconnectCause.Rejected("the board could not list its files"))
                    else -> commandFailure(reply)?.let { return it }
                }
                else -> Unit
            }
        }
    }

    /**
     * Reads the finished file [name] into memory, with the CRC-32 the board states for it. A copy whose
     * own CRC-32 differs is asked again, and the last one is returned as it is, since the check that
     * decides is [space.opensensor.data.sync.SyncEngine.storeWhole]. Throws only when the link itself failed.
     */
    suspend fun get(name: String, onProgress: (FileProgress) -> Unit = {}): WholeRead {
        if (!SerialCommand.isReadable(name)) return WholeRead.Refused("refusing unsafe name", ProtocolError.INVALID_NAME)
        return oneCommand.withLock {
            var unproven: WholeRead.Bytes? = null
            val result = repeated(SerialCommand.Get(name)) {
                val attempt = readFile(name, onProgress)
                val bytes = (attempt as? Attempt.Done)?.value as? WholeRead.Bytes
                if (bytes != null && ParquetVerify.crc32(bytes.bytes) != bytes.crc32) {
                    unproven = bytes
                    Attempt.Damaged
                } else {
                    attempt
                }
            }
            if (result == Attempt.Damaged) unproven ?: WholeRead.Broken("the file kept arriving damaged") else result.orThrow()
        }
    }

    private suspend fun readFile(name: String, onProgress: (FileProgress) -> Unit): Attempt<WholeRead> {
        var file: Incoming? = null
        // The rest of a file that was asked before and given up may still arrive first.
        var answers = Answers(limits.oneAnswer)
        while (true) {
            val reply = answers.next() ?: return if (file == null) Attempt.Silent else Attempt.Damaged
            val open = file
            when {
                reply is SerialReply.Begin && open == null -> if (reply.name == name) {
                    if (reply.bytes !in SERVED) return Attempt.Done(WholeRead.Refused("the board states a size it cannot serve"))
                    file = Incoming(reply.bytes.toInt(), FileProgressReporter(name, reply.bytes, 0, onProgress))
                    answers = Answers(limits.wholeFile(reply.bytes))
                }
                reply is SerialReply.Data -> open?.add(reply)
                reply is SerialReply.End && open != null -> return open.finish(reply, name)
                reply is SerialReply.Begin || reply == SerialReply.Damaged -> open?.damaged = true
                reply == SerialReply.Restarted -> return Attempt.Damaged
                reply is SerialReply.Failed && reply.operation == SerialReply.Operation.GET -> return getFailure(reply.reason, open != null)
                else -> commandFailure(reply)?.let { return it }
            }
        }
    }

    private fun getFailure(reason: SerialReply.Reason, started: Boolean): Attempt<WholeRead> = when {
        reason == SerialReply.Reason.POWER_CRITICAL -> Attempt.Busy
        started -> Attempt.Damaged
        reason == SerialReply.Reason.INVALID_NAME -> Attempt.Done(WholeRead.Refused("the board refused the name", ProtocolError.INVALID_NAME))
        reason == SerialReply.Reason.OPEN -> Attempt.Done(WholeRead.Refused("the board could not open the file", ProtocolError.OPEN_FAILED))
        else -> Attempt.Done(WholeRead.Refused("the board says the file is not finished", ProtocolError.NOT_FINALIZED_PARQUET))
    }

    /** One file on its way in. Once [damaged] it only waits for its end. */
    private class Incoming(size: Int, private val progress: FileProgressReporter) {
        private val bytes = ByteArray(size)
        private var received = 0
        var damaged = false

        fun add(data: SerialReply.Data) {
            if (damaged) return
            if (data.offset != received.toLong() || data.bytes.size > bytes.size - received) {
                damaged = true
                return
            }
            data.bytes.copyInto(bytes, received)
            received += data.bytes.size
            progress.report(received.toLong(), 0)
        }

        fun finish(end: SerialReply.End, name: String): Attempt<WholeRead> {
            val whole = !damaged && end.name == name && end.bytes == bytes.size.toLong() && received == bytes.size
            return if (whole) Attempt.Done(WholeRead.Bytes(bytes, end.crc32)) else Attempt.Damaged
        }
    }

    /**
     * A refusal of the command line itself. The board answers "unknown" when text another program left
     * without a newline stood before the command, and that text is gone afterwards, so it is sent again.
     */
    private fun commandFailure(reply: SerialReply): Attempt<Nothing>? {
        if (reply !is SerialReply.Failed || reply.operation != SerialReply.Operation.COMMAND) return null
        return if (reply.reason == SerialReply.Reason.TOO_LONG_OR_BUSY) Attempt.Busy else Attempt.Unknown
    }

    /** How one try of a command ended. */
    private sealed interface Attempt<out T> {
        class Done<T>(val value: T) : Attempt<T>
        data object Damaged : Attempt<Nothing>
        data object Silent : Attempt<Nothing>
        data object Busy : Attempt<Nothing>
        data object Unknown : Attempt<Nothing>
    }

    private fun <T> Attempt<T>.orThrow(): T = when (this) {
        is Attempt.Done -> value
        Attempt.Silent -> throw LinkClosedException(DisconnectCause.Timeout(TimeoutPhase.FIRST_FRAME, 0))
        Attempt.Damaged -> throw LinkClosedException(DisconnectCause.Timeout(TimeoutPhase.INTER_FRAME, 0))
        Attempt.Busy -> throw LinkClosedException(DisconnectCause.Busy)
        Attempt.Unknown -> throw LinkClosedException(DisconnectCause.Rejected("the board does not know the serial command"))
    }

    /** Sends [command] and [read]s its answer, up to [SerialLimits.attempts] times. */
    private suspend fun <T> repeated(command: SerialCommand, read: suspend () -> Attempt<T>): Attempt<T> {
        var tries = 0
        while (true) {
            send(command)
            val result = read()
            if (result is Attempt.Done || ++tries >= limits.attempts) return result
            delay(if (result == Attempt.Busy) limits.busyDelay else limits.retryDelay)
        }
    }

    /** Drops what arrived since the last answer and writes [command], the one place this client writes. */
    private suspend fun send(command: SerialCommand) {
        while (chunks.tryReceive().isSuccess) Unit
        lines.reset()
        replies.clear()
        val written = try {
            withTimeoutOrNull(limits.port) { port.write(command.encode()) }
        } catch (e: CancellationException) {
            throw e
        } catch (_: Exception) {
            throw lost()
        }
        if (written == null) throw LinkClosedException(DisconnectCause.Timeout(TimeoutPhase.SEND, 0))
    }

    /**
     * The answers to one command, for at most [total]. Each one moves the wait for the next, also one
     * that belongs to an earlier command the board still works off. Log lines never do.
     */
    private inner class Answers(total: Duration) {
        private val last = time.markNow() + total
        private var due = time.markNow() + limits.firstReply

        /** The next answer, or null when none came in time. */
        suspend fun next(): SerialReply? = await(minOf(due, last))?.also { due = maxOf(due, time.markNow() + limits.nextReply) }
    }

    /** The next answer of the board, or null at [deadline]. Log lines are read past. */
    private suspend fun await(deadline: ComparableTimeMark): SerialReply? {
        while (true) {
            replies.removeFirstOrNull()?.let { return it }
            val line = lines.next()
            if (line != null) {
                replies += SerialReply.parse(line)
                continue
            }
            val left = -deadline.elapsedNow()
            if (!left.isPositive()) return null
            val chunk = withTimeoutOrNull(left) { chunks.receiveCatching() } ?: return null
            lines.offer(chunk.getOrNull() ?: throw lost())
        }
    }

    companion object {
        private val SERVED = ParquetVerify.MIN_SIZE.toLong()..SerialLimits.MAX_FILE_BYTES

        private fun lost() = LinkClosedException(DisconnectCause.PeerClosed())

        /**
         * Opens [port], runs [block] with a client on it, and closes the port however [block] ends. A port
         * that does not open is [DisconnectCause.Unreachable].
         */
        suspend fun <T> use(
            port: SerialPort,
            limits: SerialLimits = SerialLimits(),
            time: TimeSource.WithComparableMarks = TimeSource.Monotonic,
            block: suspend (SerialArchiveClient) -> T,
        ): T = coroutineScope {
            try {
                open(port, limits)
                val chunks = Channel<ByteArray>(limits.queuedChunks)
                val reader = launchReader(port, chunks)
                try {
                    block(SerialArchiveClient(port, chunks, limits, time))
                } finally {
                    reader.cancel()
                }
            } finally {
                withContext(NonCancellable) {
                    try {
                        withTimeoutOrNull(limits.port) { port.close() }
                    } catch (e: CancellationException) {
                        throw e
                    } catch (_: Exception) {
                        // The port is gone already.
                    }
                }
            }
        }

        private suspend fun open(port: SerialPort, limits: SerialLimits) {
            val opened = try {
                withTimeoutOrNull(limits.port) { port.open(SerialSettings.CONSOLE) }
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                null
            }
            if (opened == null) throw LinkClosedException(DisconnectCause.Unreachable)
        }

        /** Reads on its own, so a wait that times out never cancels a read and loses its bytes. */
        private fun CoroutineScope.launchReader(port: SerialPort, chunks: Channel<ByteArray>) = launch {
            try {
                while (true) chunks.send(port.read() ?: break)
            } catch (e: CancellationException) {
                throw e
            } catch (_: Exception) {
                // A pulled cable. The client sees the closed queue.
            } finally {
                chunks.close()
            }
        }
    }
}
