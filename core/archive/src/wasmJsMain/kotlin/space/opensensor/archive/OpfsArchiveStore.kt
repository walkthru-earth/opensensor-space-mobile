package space.opensensor.archive

import space.opensensor.data.history.parquet.ByteArrayReader
import space.opensensor.data.history.parquet.ByteReader
import space.opensensor.storage.AlreadyCommitted
import space.opensensor.storage.OpfsFiles
import space.opensensor.storage.OpfsWriter
import space.opensensor.storage.StorageException

/**
 * The [ArchiveStore] of the web app, over the browser's Origin Private File System, with the paths of [ArchiveLayout].
 * The rules are those of the phones. A file is written as a partial, checked by [ArchiveVerifier] from the bytes that
 * were stored, and only [commit] gives it a name under [ArchiveLayout.ARCHIVE], in one step that replaces nothing. A tab
 * that dies earlier leaves a partial, which resumes or starts again.
 *
 * Only one tab has the archive at a time, see [OpfsFiles]. Every failure is a [StorageException], so a sync reports it
 * like a phone's.
 */
class OpfsArchiveStore(private val files: OpfsFiles) : ArchiveStore {
    override suspend fun partialLengths(thing: String): Map<String, Long> {
        val lengths = LinkedHashMap<String, Long>()
        for ((path, size) in files.list(ArchiveLayout.partialThingDir(thing))) ArchiveLayout.nameOfPartial(path)?.let { lengths[it] = size }
        return lengths
    }

    override suspend fun openPartial(key: ArchiveKey, meta: PartialMeta): PartialWriter {
        val path = ArchiveLayout.partialPath(key)
        val metaPath = ArchiveLayout.partialMetaPath(key)
        val found = files.peek(path, metaPath)
        val resumeFrom = ArchiveLayout.resumeFrom(found.size, found.text, meta)
        return Writer(files.start(path, metaPath, ArchiveLayout.encodeMeta(meta), keep = resumeFrom > 0), resumeFrom)
    }

    override suspend fun discardPartial(key: ArchiveKey) = files.remove(ArchiveLayout.partialPath(key), ArchiveLayout.partialMetaPath(key))

    override suspend fun exists(key: ArchiveKey): Boolean = files.exists(ArchiveLayout.finalPath(key))

    /** Reads the whole file into memory. The board's files are a few KB up to about 1 MB. */
    override suspend fun reader(key: ArchiveKey, partial: Boolean): ByteReader {
        val bytes = if (partial) files.read(ArchiveLayout.partialPath(key), toCommit = true) else files.read(ArchiveLayout.finalPath(key))
        return ByteArrayReader(bytes ?: throw ArchiveFileMissingException("archive entry is gone"))
    }

    /** Fails when the storage was closed since [reader] gave the partial, since another tab may have changed it. */
    override suspend fun commit(key: ArchiveKey) {
        val moved = files.commit(ArchiveLayout.partialPath(key), ArchiveLayout.finalPath(key), ArchiveLayout.partialMetaPath(key))
        if (!moved) throw AlreadyCommitted()
    }

    override suspend fun listFinal(thing: String?): List<ArchiveKey> {
        if (thing != null && !ArchiveLayout.isSafeThing(thing)) return emptyList()
        return files.list(ArchiveLayout.ARCHIVE + if (thing == null) "" else "/$thing").keys.mapNotNull { path ->
            val owner = thing ?: path.substringBefore('/')
            val name = if (thing == null) path.substringAfter('/', missingDelimiterValue = "") else path
            if (ArchiveLayout.isSafeThing(owner) && ArchiveLayout.isArchiveName(name)) ArchiveKey(owner, name) else null
        }
    }

    private class Writer(private val file: OpfsWriter, override val resumeFrom: Long) : PartialWriter {
        private var end = resumeFrom

        override suspend fun writeAt(offset: Long, payload: ByteArray) {
            file.write(offset, payload)
            end = maxOf(end, offset + payload.size)
        }

        override fun length(): Long = end

        override suspend fun sync() = file.sync()

        override fun close() = file.close()
    }
}
