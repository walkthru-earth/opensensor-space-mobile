@file:OptIn(kotlinx.cinterop.ExperimentalForeignApi::class)

package space.opensensor.data.history

import kotlinx.cinterop.addressOf
import kotlinx.cinterop.usePinned
import platform.Foundation.NSFileManager
import platform.Foundation.NSFileProtectionCompleteUntilFirstUserAuthentication
import platform.Foundation.NSFileProtectionKey
import platform.Foundation.NSFileSize
import platform.Foundation.NSFileType
import platform.Foundation.NSFileTypeRegular
import platform.Foundation.NSFileTypeSymbolicLink
import platform.posix.EINVAL
import platform.posix.ENOTSUP
import platform.posix.F_FULLFSYNC
import platform.posix.O_WRONLY
import platform.posix.close
import platform.posix.errno
import platform.posix.fcntl
import platform.posix.fsync
import platform.posix.open
import platform.posix.write
import space.opensensor.data.history.parquet.LocalFile
import space.opensensor.data.history.parquet.LocalFileReader
import space.opensensor.data.history.parquet.LocalRangeSource
import space.opensensor.data.history.parquet.RangeSource

actual fun derivedFileSystem(root: String): DerivedFileSystem = IosDerivedFileSystem(root)

/**
 * The derived layer's files under `Library/Caches` (#61), which iOS may purge and never backs up. A
 * symbolic link anywhere between [root] and a path is refused. Directories get the protection class
 * that keeps a locked phone's background derive working after the first unlock.
 */
internal class IosDerivedFileSystem(root: String) : DerivedFileSystem {
    private val root = root.trimEnd('/')
    private val fm get() = NSFileManager.defaultManager
    private val protection = mapOf<Any?, Any?>(NSFileProtectionKey to NSFileProtectionCompleteUntilFirstUserAuthentication)

    override fun isFile(path: String): Boolean = type(checked(path)) == NSFileTypeRegular

    override fun size(path: String): Long? {
        val attributes = fm.attributesOfItemAtPath(checked(path), null) ?: return null
        if (attributes[NSFileType] != NSFileTypeRegular) return null
        return (attributes[NSFileSize] as? Number)?.toLong()
    }

    override fun readBytes(path: String, maxBytes: Long): ByteArray? {
        if (!isFile(path)) return null
        return LocalFileReader(path).use { reader ->
            if (reader.size > maxBytes) null else reader.read(0, reader.size.toInt())
        }
    }

    override fun makeDirs(dir: String) {
        check(fm.createDirectoryAtPath(checked(dir), true, protection, null)) { "cannot create derived directory" }
    }

    override fun delete(path: String): Boolean {
        if (fm.attributesOfItemAtPath(checked(path), null) == null) return true
        return fm.removeItemAtPath(path, null)
    }

    override fun openWrite(path: String): DerivedSink = FileSink(checked(path))

    // The constructor opens the descriptor, so a later replace of the path cannot change its bytes.
    override fun openRange(path: String): RangeSource? = if (isFile(path)) LocalRangeSource(LocalFile(path)) else null

    private fun type(path: String): Any? = fm.attributesOfItemAtPath(path, null)?.get(NSFileType)

    private fun checked(path: String): String {
        var current = path
        while (current == root || current.startsWith("$root/")) {
            check(type(current) != NSFileTypeSymbolicLink) { "refusing a symbolic link in derived files" }
            if (current == root) break
            current = current.substringBeforeLast('/')
        }
        return path
    }

    private class FileSink(path: String) : DerivedSink {
        private val descriptor = open(path, O_WRONLY).also { check(it >= 0) { "cannot open derived temporary file" } }

        override var written = 0L
            private set

        override fun write(bytes: ByteArray) {
            if (bytes.isEmpty()) return
            written += bytes.size
            bytes.usePinned { pinned ->
                var offset = 0
                while (offset < bytes.size) {
                    val count = write(descriptor, pinned.addressOf(offset), (bytes.size - offset).toULong())
                    check(count > 0) { "cannot write derived Parquet" }
                    offset += count.toInt()
                }
            }
        }

        // fsync alone leaves the bytes in the drive cache on Apple hardware. Volumes without F_FULLFSYNC fall back to it.
        override fun flush() {
            if (fcntl(descriptor, F_FULLFSYNC) == 0) return
            val e = errno
            check((e == ENOTSUP || e == EINVAL) && fsync(descriptor) == 0) { "cannot sync derived Parquet" }
        }

        override fun close() {
            check(close(descriptor) == 0) { "cannot close derived Parquet" }
        }
    }
}
