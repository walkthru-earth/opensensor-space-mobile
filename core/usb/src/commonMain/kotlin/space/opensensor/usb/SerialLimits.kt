package space.opensensor.usb

import space.opensensor.data.protocol.ParquetVerify
import kotlin.time.Duration
import kotlin.time.Duration.Companion.milliseconds
import kotlin.time.Duration.Companion.minutes
import kotlin.time.Duration.Companion.seconds

/**
 * The bounds of one serial link. Only an answer to a command moves a wait, never the log lines a
 * board prints between them, so a talking board cannot hold a wait open.
 */
data class SerialLimits(
    /** Longest line kept. The longest reply is a data line of 548 characters. */
    val lineBytes: Int = 4096,
    /** Most files one listing may name, about five years of 15 minute files. */
    val listedFiles: Int = 200_000,
    /** Chunks read ahead of the client. A full queue stops the reader. */
    val queuedChunks: Int = 64,
    /** For opening the port, for one write and for closing it. */
    val port: Duration = 10.seconds,
    /** From a command to its first answer. The storage task may be closing a file, or the board starting. */
    val firstReply: Duration = 30.seconds,
    /** Between two answers of one reply. */
    val nextReply: Duration = 20.seconds,
    /** A whole listing has this long, plus its files so far at [slowestFilesPerSecond]. */
    val listing: Duration = 15.minutes,
    /** A listing that keeps coming may go on, at 115200 baud about 100 files fit in a second. */
    val slowestFilesPerSecond: Int = 20,
    /** A whole file has [firstReply] plus its size at this rate, a fifth of what 115200 baud carries. */
    val slowestBytesPerSecond: Int = 1024,
    /** Tries of one command before it is given up. */
    val attempts: Int = 3,
    /** Before a command is sent again. */
    val retryDelay: Duration = 500.milliseconds,
    /** Before a busy board is asked again. */
    val busyDelay: Duration = 5.seconds,
) {
    init {
        require(lineBytes > 0 && listedFiles > 0 && queuedChunks > 0 && slowestBytesPerSecond > 0 && slowestFilesPerSecond > 0 && attempts > 0) { "a limit is not positive" }
    }

    /** The most time one file of [bytes] may take. */
    internal fun wholeFile(bytes: Long): Duration = firstReply + (bytes / slowestBytesPerSecond).seconds

    /** The most time a listing may take that has named [files] different files so far. */
    internal fun wholeListing(files: Int): Duration = listing + (files / slowestFilesPerSecond).seconds

    /** The most time a short answer may take, when the board first works off a file asked before. */
    internal val oneAnswer: Duration get() = wholeFile(MAX_FILE_BYTES)

    companion object {
        /**
         * The largest finished file the board serves, `parquet_complete()` in the firmware's
         * `sync_codec.h`. One file is held in memory until it is checked, so this bounds that too.
         */
        const val MAX_FILE_BYTES: Long = 1_048_576

        /** The sizes of a finished file the board can serve. */
        internal val SERVED_BYTES: LongRange = ParquetVerify.MIN_SIZE.toLong()..MAX_FILE_BYTES
    }
}
