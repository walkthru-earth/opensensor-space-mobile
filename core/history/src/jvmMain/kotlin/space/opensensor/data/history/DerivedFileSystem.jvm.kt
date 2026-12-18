package space.opensensor.data.history

import space.opensensor.data.history.parquet.LocalRangeSource
import space.opensensor.data.history.parquet.RangeSource
import java.io.File
import java.io.FileOutputStream

actual fun derivedFileSystem(root: String): DerivedFileSystem = JvmDerivedFileSystem

/** The derived layer's files through `java.io`, as Android stores them under `cacheDir`. */
internal object JvmDerivedFileSystem : DerivedFileSystem {
    override fun isFile(path: String): Boolean = File(path).isFile

    override fun size(path: String): Long? = File(path).takeIf { it.isFile }?.length()

    override fun readBytes(path: String, maxBytes: Long): ByteArray? {
        val file = File(path)
        if (!file.isFile || file.length() > maxBytes) return null
        return file.readBytes()
    }

    override fun makeDirs(dir: String) {
        val file = File(dir)
        check(file.isDirectory || file.mkdirs()) { "cannot create derived directory" }
    }

    override fun delete(path: String): Boolean {
        val file = File(path)
        return !file.exists() || file.delete()
    }

    override fun openWrite(path: String): DerivedSink = FileSink(FileOutputStream(path))

    override fun openRange(path: String): RangeSource? = File(path).takeIf { it.isFile }?.let { LocalRangeSource(it) }

    private class FileSink(private val output: FileOutputStream) : DerivedSink {
        private val buffered = output.buffered()
        override var written = 0L
            private set

        override fun write(bytes: ByteArray) {
            buffered.write(bytes)
            written += bytes.size
        }

        override fun flush() {
            buffered.flush()
            output.fd.sync()
        }

        override fun close() = buffered.close()
    }
}
