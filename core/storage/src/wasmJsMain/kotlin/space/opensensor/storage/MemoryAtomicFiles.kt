package space.opensensor.storage

import kotlin.uuid.ExperimentalUuidApi
import kotlin.uuid.Uuid

/**
 * [AtomicFiles] over [MemoryFiles], so **no [StorageClass] is durable here**, `Durable` included. The
 * replace rules hold as on the phones. A sync has nothing to flush.
 */
class MemoryAtomicFiles internal constructor(
    private val tempDir: String,
    private val files: MemoryFiles,
    /** Test seam, told each directory a commit syncs. */
    private val dirSynced: (String) -> Unit,
) : AtomicFiles {
    constructor(tempDir: String, files: MemoryFiles = MemoryFiles.shared) : this(tempDir, files, {})

    override fun writeAtomically(target: String, bytes: ByteArray, cls: StorageClass) = commit(target, replace = true) { files.write(target, bytes) }

    override fun createNoReplace(target: String, bytes: ByteArray, cls: StorageClass) = commit(target, replace = false) { files.write(target, bytes) }

    override fun commitNoReplace(from: String, to: String, cls: StorageClass) = commit(to, replace = false) { files.move(from, to) }

    override fun commitReplace(from: String, to: String, cls: StorageClass) = commit(to, replace = true) { files.move(from, to) }

    @OptIn(ExperimentalUuidApi::class)
    override fun createTemp(suffix: String): String = "$tempDir/${AtomicFiles.TEMP_PREFIX}${Uuid.random()}$suffix".also { files.write(it, ByteArray(0)) }

    override fun syncFile(path: String, cls: StorageClass) {
        if (!files.isFile(path)) throw StorageException("cannot sync file")
    }

    override fun syncDir(dir: String) {
        if (!files.isDirectory(dir)) throw StorageException("cannot sync directory")
        dirSynced(dir)
    }

    private inline fun commit(target: String, replace: Boolean, write: () -> Unit) {
        if (!replace && (files.isFile(target) || files.isDirectory(target))) throw AlreadyCommitted()
        // Every directory the write creates and the first one that existed, as the phones sync them.
        val touched = ArrayList<String>()
        var dir = MemoryFiles.parentOf(target)
        while (dir.isNotEmpty()) {
            touched += dir
            if (files.isDirectory(dir)) break
            dir = MemoryFiles.parentOf(dir)
        }
        write()
        touched.forEach(::syncDir)
    }
}

/** [StorageTree] over [MemoryFiles]. */
class MemoryStorageTree(private val files: MemoryFiles = MemoryFiles.shared) : StorageTree {
    override fun list(dir: String): List<StorageEntry> = files.list(dir)

    override fun delete(path: String) = files.delete(path)
}
