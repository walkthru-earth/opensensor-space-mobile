package space.opensensor.data.history.parquet

import space.opensensor.storage.MemoryFiles

/** A file of this browser tab, by its [path] in [MemoryFiles.shared]. It is gone once the tab closes. */
actual class LocalFile(val path: String)

internal actual fun LocalFile.openReader(): ByteReader = LocalFileReader(path)

internal actual val LocalFile.displayName: String get() = path.substringAfterLast('/')

/**
 * A [ByteReader] over the bytes the file held when it was opened. A later write does not show.
 *
 * @throws ParquetFormatException when there is no file at [path].
 */
class LocalFileReader(private val path: String) : ByteReader {
    /** From the same moment as the bytes. */
    internal val revision: Long = MemoryFiles.shared.revision(path) ?: throw ParquetFormatException("cannot open $path: no such file")
    private var bytes: ByteArrayReader? = ByteArrayReader(checkNotNull(MemoryFiles.shared.read(path)))

    override val size: Long = checkNotNull(bytes).size

    override fun read(offset: Long, length: Int): ByteArray = open().read(offset, length)

    override fun view(offset: Long, length: Int): ByteView = open().view(offset, length)

    private fun open(): ByteArrayReader = checkNotNull(bytes) { "$path is closed" }

    override fun close() {
        bytes = null
    }
}
