package space.opensensor.data.history

import space.opensensor.data.history.parquet.ParquetSink
import space.opensensor.data.history.parquet.RangeSource

/**
 * The few file operations the derived layer needs beyond [space.opensensor.storage.AtomicFiles], by
 * absolute path. The JVM adapter uses `java.io`. The iOS adapter refuses a symbolic link anywhere
 * under its root and creates directories with the protection class the derived cache uses.
 */
interface DerivedFileSystem {
    fun isFile(path: String): Boolean

    /** The size of a regular file, null when there is none. */
    fun size(path: String): Long?

    /** The bytes of a regular file of at most [maxBytes], null when there is none or it is larger. */
    fun readBytes(path: String, maxBytes: Long): ByteArray?

    /** Creates [dir] and its parents. Throws when it cannot. */
    fun makeDirs(dir: String)

    /** Removes the file at [path]. True when nothing is there afterwards. */
    fun delete(path: String): Boolean

    /** Opens an existing empty file for the daily writer. Its flush syncs to storage. */
    fun openWrite(path: String): DerivedSink

    /** Positional reads of a regular file, null when there is none. The descriptor opens here. */
    fun openRange(path: String): RangeSource?
}

/** A [ParquetSink] over one file, which counts what it was handed. */
interface DerivedSink : ParquetSink {
    /** Bytes handed to the file so far. */
    val written: Long

    fun close()
}

/** The platform [DerivedFileSystem]. [root] is the base the derived layer lives under. */
expect fun derivedFileSystem(root: String): DerivedFileSystem
