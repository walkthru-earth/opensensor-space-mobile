package space.opensensor.usb

import kotlinx.coroutines.CoroutineScope
import kotlinx.coroutines.Job
import kotlinx.coroutines.NonCancellable
import kotlinx.coroutines.SupervisorJob
import kotlinx.coroutines.async
import kotlinx.coroutines.cancel
import kotlinx.coroutines.channels.Channel
import kotlinx.coroutines.channels.ReceiveChannel
import kotlinx.coroutines.currentCoroutineContext
import kotlinx.coroutines.delay
import kotlinx.coroutines.ensureActive
import kotlinx.coroutines.isActive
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
import kotlin.coroutines.CoroutineContext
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
 * The finished files the board printed. [damagedLines] counts lines that could not be read or name no
 * archive file. The board prints no file count, so a listing never proves that it is complete.
 */
class SerialListing(val files: List<Frame.File>, val damagedLines: Int)

/**
 * The read only half of the firmware's serial console (`parquet status`, `schema`, `list` and `get`).
 * It asks one command at a time and finds the answer between the log lines the board keeps printing.
 *
 * - Lines may end anywhere in a chunk, and other text may stand before a reply on its line.
 * - A damaged file is read to its end and then asked again. A command can be repeated freely, since
 *   every one of them only reads.
 * - The board answers in order but does not say which command an answer belongs to. So after a command
 *   whose end was not seen, and for a new session, `parquet status` goes first. The answer to a status sent
 *   after a command proves that the command is done. Answers that can belong to an earlier status are
 *   skipped. Without that proof the run ends.
 * - A busy board is asked again after a pause and then ends the run as [DisconnectCause.Busy]. A lost
 *   cable, a silent board and a refused command end it as a [LinkClosedException] too.
 * - No message, outcome or exception holds text the board printed, except checked file names.
 *
 * Make one with [use].
 */
class SerialArchiveClient private constructor(
    private val port: SerialPort,
    private val calls: PortCalls,
    private val chunks: ReceiveChannel<ByteArray>,
    private val limits: SerialLimits,
    private val time: TimeSource.WithComparableMarks,
) {
    private val oneCommand = Mutex()
    private val lines = SerialLines(limits.lineBytes)
    private val replies = ArrayDeque<SerialReply>()

    /** Every command sent before now is done, so the next answer belongs to the next command. */
    private var settled = false

    /** A command other than `parquet status` was sent and its end was not seen. */
    private var unfinished = false

    /**
     * Status commands whose answer was not seen. It may count one whose answer is lost, which costs one
     * more question. It never counts too few, since a late answer would then pass as proof.
     */
    private var statusOwed = 0

    /** Those of [statusOwed] sent before the [unfinished] command. Their answers prove nothing about it. */
    private var owedBefore = 0

    /** Asks which Thing and which board template is on the cable. */
    suspend fun identify(): SerialIdentity = oneCommand.withLock {
        val status = repeated(SerialCommand.Status) { readStatus() }.orThrow()
        // The template only helps to name the board before its first file, so a board that does not
        // print it is still collected. Each file footer names its template too.
        val schema = (repeated(SerialCommand.Schema) { readSchema() } as? Attempt.Done)?.value
        SerialIdentity(status.thing, status.schema, schema?.dictionarySha256, schema?.templateSha256)
    }

    /** Reads until everything asked before is done, see [settled]. */
    private suspend fun readStatus(): Attempt<SerialReply.Status> {
        var status: SerialReply.Status? = null
        val answers = Answers(limits.oneAnswer)
        while (!settled) {
            when (val reply = answers.next()) {
                null -> return Attempt.Silent
                is SerialReply.Status -> status = reply
                SerialReply.StatusCut -> Unit
                SerialReply.Restarted -> return Attempt.Damaged
                else -> {
                    commandFailure(reply)?.let { return it }
                    continue
                }
            }
            // That answer may be an earlier one, and the one waited for may be lost, so ask again.
            if (!settled) send(SerialCommand.Status)
        }
        return status?.let { Attempt.Done(it) } ?: Attempt.Damaged
    }

    private suspend fun readSchema(): Attempt<SerialReply.SchemaBegin> {
        var begin: SerialReply.SchemaBegin? = null
        val answers = Answers(limits.oneAnswer)
        while (true) {
            when (val reply = answers.next()) {
                null -> return Attempt.Silent
                is SerialReply.SchemaBegin -> begin = reply
                SerialReply.SchemaEnd -> {
                    finished()
                    return begin?.let { Attempt.Done(it) } ?: Attempt.Damaged
                }
                SerialReply.Restarted -> return Attempt.Damaged
                else -> commandFailure(reply)?.let { return it }
            }
        }
    }

    /** Every finished file the board has on its card and flash. */
    suspend fun list(): SerialListing = oneCommand.withLock { repeated(SerialCommand.ListFiles) { readList() }.orThrow() }

    private suspend fun readList(): Attempt<SerialListing> {
        val files = LinkedHashMap<String, Frame.File>()
        var damaged = 0
        val answers = Answers(limits.wholeListing(0))
        while (true) {
            when (val reply = answers.next()) {
                null -> return if (files.isEmpty() && damaged == 0) Attempt.Silent else Attempt.Damaged
                is SerialReply.FileEntry -> if (!ArchiveLayout.isArchiveName(reply.name)) {
                    damaged++
                } else {
                    files[reply.name] = Frame.File(reply.bytes, reply.name)
                    if (files.size > limits.listedFiles) throw LinkClosedException(DisconnectCause.FramingViolation("too many files listed"))
                    answers.total = limits.wholeListing(files.size)
                }
                SerialReply.Damaged -> damaged++
                SerialReply.ListEnd -> {
                    finished()
                    return Attempt.Done(SerialListing(files.values.toList(), damaged))
                }
                SerialReply.Restarted -> return Attempt.Damaged
                is SerialReply.Failed if reply.operation == SerialReply.Operation.LIST -> {
                    // Any other reason is also printed when a listing over Bluetooth or Wi-Fi fails, so it
                    // does not prove that this one is done.
                    if (reply.reason != SerialReply.Reason.BUSY_LIST) return Attempt.Unlisted
                    finished()
                    return Attempt.Busy
                }
                else -> commandFailure(reply)?.let { return it }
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
            val command = SerialCommand.Get(name)
            val result = repeated(command) {
                val attempt = readFile(command, onProgress)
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

    private suspend fun readFile(command: SerialCommand.Get, onProgress: (FileProgress) -> Unit): Attempt<WholeRead> {
        val name = command.name
        var file: Incoming? = null
        val answers = Answers(limits.oneAnswer)
        while (true) {
            val reply = answers.next() ?: return if (file == null) Attempt.Silent else Attempt.Damaged
            val open = file
            when {
                reply is SerialReply.Begin && open == null -> if (reply.name == name) {
                    if (reply.bytes !in SerialLimits.SERVED_BYTES) return Attempt.Done(WholeRead.Refused("the board states a size it cannot serve"))
                    file = Incoming(reply.bytes.toInt(), FileProgressReporter(name, reply.bytes, 0, onProgress))
                    answers.total = limits.wholeFile(reply.bytes)
                }
                reply is SerialReply.Data -> open?.add(reply)
                reply is SerialReply.End && reply.name == name -> {
                    finished()
                    return open?.finish(reply) ?: Attempt.Damaged
                }
                reply is SerialReply.Begin || reply is SerialReply.End || reply == SerialReply.Damaged -> open?.damaged = true
                reply == SerialReply.Restarted -> return Attempt.Damaged
                reply is SerialReply.Failed && reply.operation == SerialReply.Operation.GET -> {
                    finished()
                    return getFailure(reply.reason, open != null)
                }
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

        fun finish(end: SerialReply.End): Attempt<WholeRead> {
            val whole = !damaged && end.bytes == bytes.size.toLong() && received == bytes.size
            return if (whole) Attempt.Done(WholeRead.Bytes(bytes, end.crc32)) else Attempt.Damaged
        }
    }

    /**
     * A refusal of a command line itself. The board answers "unknown" when text another program left
     * without a newline stood before it, and that text is gone afterwards, so it is sent again. It does
     * not say which line it refused, so it settles nothing.
     */
    private fun commandFailure(reply: SerialReply): Attempt.Failure? {
        if (reply !is SerialReply.Failed || reply.operation != SerialReply.Operation.COMMAND) return null
        return if (reply.reason == SerialReply.Reason.TOO_LONG_OR_BUSY) Attempt.Busy else Attempt.Unknown
    }

    /** How one try of a command ended. */
    private sealed interface Attempt<out T> {
        class Done<T>(val value: T) : Attempt<T>
        sealed interface Failure : Attempt<Nothing>
        data object Damaged : Failure
        data object Silent : Failure
        data object Busy : Failure
        data object Unknown : Failure
        data object Unlisted : Failure
    }

    private fun <T> Attempt<T>.orThrow(): T = when (this) {
        is Attempt.Done -> value
        Attempt.Silent -> throw LinkClosedException(DisconnectCause.Timeout(TimeoutPhase.FIRST_FRAME, 0))
        Attempt.Damaged -> throw LinkClosedException(DisconnectCause.Timeout(TimeoutPhase.INTER_FRAME, 0))
        Attempt.Busy -> throw LinkClosedException(DisconnectCause.Busy)
        Attempt.Unknown -> throw LinkClosedException(DisconnectCause.Rejected("the board does not know the serial command"))
        Attempt.Unlisted -> throw LinkClosedException(DisconnectCause.Rejected("the board could not list its files"))
    }

    /** Settles what came before, sends [command] and [read]s its answer, up to [SerialLimits.attempts] times. */
    private suspend fun <T> repeated(command: SerialCommand, read: suspend () -> Attempt<T>): Attempt<T> {
        var tries = 0
        while (true) {
            val result = settle(command) ?: read()
            if (result is Attempt.Done || ++tries >= limits.attempts) return result
            delay(if (result == Attempt.Busy) limits.busyDelay else limits.retryDelay)
        }
    }

    /** Sends [command] once every earlier one is done. Returns how that failed, or null once it is sent. */
    private suspend fun settle(command: SerialCommand): Attempt.Failure? {
        if (!settled && command != SerialCommand.Status) {
            send(SerialCommand.Status)
            val before = readStatus()
            if (!settled) return before as? Attempt.Failure ?: Attempt.Damaged
        }
        send(command)
        return null
    }

    /** The end of the running command was seen, so every status sent before it is answered or lost too. */
    private fun finished() {
        settled = true
        unfinished = false
        statusOwed = 0
        owedBefore = 0
    }

    /** Keeps [settled] with what [reply] proves, whichever command reads it. */
    private fun note(reply: SerialReply) {
        when (reply) {
            is SerialReply.Status, SerialReply.StatusCut -> {
                statusOwed = maxOf(0, statusOwed - 1)
                if (unfinished && owedBefore > 0) {
                    owedBefore--
                } else {
                    settled = true
                    unfinished = false
                }
            }
            // The board forgot its commands, but one it had not read yet may still run.
            SerialReply.Restarted -> settled = false
            else -> Unit
        }
    }

    /** Writes [command], the one place this client writes. */
    private suspend fun send(command: SerialCommand) {
        settled = false
        if (command == SerialCommand.Status) {
            statusOwed++
        } else {
            unfinished = true
            owedBefore = statusOwed
        }
        val written = try {
            calls.bounded(limits.port) { port.write(command.encode()) }
        } catch (_: Exception) {
            currentCoroutineContext().ensureActive()
            throw lost()
        }
        if (written == null) throw LinkClosedException(DisconnectCause.Timeout(TimeoutPhase.SEND, 0))
    }

    /**
     * The answers to one command, for at most [total]. Each one moves the wait for the next, also one
     * that belongs to an earlier command the board still works off. Log lines never do.
     */
    private inner class Answers(var total: Duration) {
        private val started = time.markNow()
        private var due = started + limits.firstReply

        /** The next answer, or null when none came in time. */
        suspend fun next(): SerialReply? = await(minOf(due, started + total))?.also {
            note(it)
            due = maxOf(due, time.markNow() + limits.nextReply)
        }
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
        private fun lost() = LinkClosedException(DisconnectCause.PeerClosed())

        /**
         * Opens [port], runs [block] with a client on it, and closes the port however [block] ends. A port
         * that does not open is [DisconnectCause.Unreachable]. No call of the port can hold this up for
         * longer than its bound, also when it ignores cancellation.
         */
        suspend fun <T> use(
            port: SerialPort,
            limits: SerialLimits = SerialLimits(),
            time: TimeSource.WithComparableMarks = TimeSource.Monotonic,
            block: suspend (SerialArchiveClient) -> T,
        ): T {
            val calls = PortCalls(currentCoroutineContext())
            try {
                open(port, limits, calls)
                val chunks = Channel<ByteArray>(limits.queuedChunks)
                calls.readInto(port, chunks)
                return block(SerialArchiveClient(port, calls, chunks, limits, time))
            } finally {
                withContext(NonCancellable) {
                    try {
                        calls.bounded(limits.port) { port.close() }
                    } catch (_: Exception) {
                        // The port is gone already.
                    }
                }
                calls.end()
            }
        }

        private suspend fun open(port: SerialPort, limits: SerialLimits, calls: PortCalls) {
            val opened = try {
                calls.bounded(limits.port) {
                    port.open(SerialSettings.CONSOLE)
                    // It ignored the cancellation and opened after all, so nobody else will close it.
                    if (!currentCoroutineContext().isActive) withContext(NonCancellable) { port.close() }
                }
            } catch (_: Exception) {
                currentCoroutineContext().ensureActive()
                null
            }
            if (opened == null) throw LinkClosedException(DisconnectCause.Unreachable)
        }
    }
}

/**
 * Runs the calls of a [SerialPort] beside the client rather than inside it, so a call that ignores
 * cancellation is left behind and never waited for.
 */
private class PortCalls(context: CoroutineContext) {
    private val scope = CoroutineScope(context.minusKey(Job) + SupervisorJob())

    /** Runs [call] for at most [wait]. Null when it did not end in time. */
    suspend fun bounded(wait: Duration, call: suspend () -> Unit): Unit? {
        val running = scope.async { call() }
        try {
            return withTimeoutOrNull(wait) { running.await() }
        } finally {
            running.cancel()
        }
    }

    /** Reads on its own, so a wait that times out never cancels a read and loses its bytes. */
    fun readInto(port: SerialPort, chunks: Channel<ByteArray>) {
        // The end of the queue is all the client sees of a pulled cable. Nothing asks for the failure.
        scope.async {
            try {
                while (true) chunks.send(port.read() ?: break)
            } finally {
                chunks.close()
            }
        }
    }

    fun end() = scope.cancel()
}
