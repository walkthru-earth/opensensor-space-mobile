package space.opensensor.data.history

import space.opensensor.data.history.parquet.LocalFile
import space.opensensor.data.history.parquet.LocalRangeSource
import space.opensensor.data.history.parquet.RangeSource
import space.opensensor.storage.MemoryFiles

actual fun derivedFileSystem(root: String): DerivedFileSystem = MemoryDerivedFileSystem

/** The derived layer in [MemoryFiles.shared]. It is rebuildable, and a browser rebuilds it in every tab. */
internal object MemoryDerivedFileSystem : DerivedFileSystem {
    private val files = MemoryFiles.shared

    override fun isFile(path: String): Boolean = files.isFile(path)

    override fun size(path: String): Long? = files.size(path)

    override fun readBytes(path: String, maxBytes: Long): ByteArray? {
        val size = files.size(path) ?: return null
        return if (size > maxBytes) null else files.read(path)
    }

    override fun makeDirs(dir: String) = files.makeDirs(dir)

    /** Never removes a directory that still holds something, as on the phones. */
    override fun delete(path: String): Boolean {
        if (files.isDirectory(path) && files.list(path).isNotEmpty()) return false
        files.delete(path)
        return true
    }

    override fun openWrite(path: String): DerivedSink = Sink(path)

    override fun openRange(path: String): RangeSource? = if (files.isFile(path)) LocalRangeSource(LocalFile(path)) else null

    private class Sink(private val path: String) : DerivedSink {
        private val chunks = ArrayList<ByteArray>()
        override var written = 0L
            private set
        private var stored = -1L

        override fun write(bytes: ByteArray) {
            chunks += bytes.copyOf()
            written += bytes.size
        }

        override fun flush() {
            if (stored == written) return
            val out = ByteArray(written.toInt())
            var at = 0
            for (chunk in chunks) {
                chunk.copyInto(out, at)
                at += chunk.size
            }
            files.write(path, out)
            stored = written
        }

        override fun close() = flush()
    }
}
