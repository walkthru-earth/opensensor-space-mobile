package space.opensensor.storage

import kotlin.time.Clock

/**
 * The files of one browser tab, held in memory. **Nothing here is persistent.** A reload or a closed tab
 * loses every file, so no screen may call a file kept here saved. It exists so shared code that writes
 * rebuildable files (the feed block cache, the derived days) runs in a browser unchanged.
 *
 * Paths are absolute with `/`, as on the phones. Everything that takes only a path (`LocalFile`,
 * `readFileOrNull`, `derivedFileSystem`) reads [shared].
 */
class MemoryFiles {
    private class Entry(val bytes: ByteArray, val modifiedEpochMs: Long, val revision: Long)

    private val files = HashMap<String, Entry>()
    private val dirs = HashSet<String>()
    private var revisions = 0L

    fun isFile(path: String): Boolean = path in files

    fun isDirectory(path: String): Boolean = path in dirs

    /** The size of the file at [path], null when there is none. */
    fun size(path: String): Long? = files[path]?.bytes?.size?.toLong()

    /** A number that differs after every write of [path], null when there is no file. */
    fun revision(path: String): Long? = files[path]?.revision

    /** A copy of the file at [path], null when there is none. */
    fun read(path: String): ByteArray? = files[path]?.bytes?.copyOf()

    /** Replaces the file at [path] with a copy of [bytes], creating its directories. */
    fun write(path: String, bytes: ByteArray) {
        if (path in dirs) throw StorageException("a directory is in the way")
        makeDirs(parentOf(path))
        put(path, bytes.copyOf())
    }

    /** Creates [dir] and its parents, or none of them when a file is in the way. */
    fun makeDirs(dir: String) {
        val missing = generateSequence(dir, ::parentOf).takeWhile { it.isNotEmpty() && it !in dirs }.toList()
        if (missing.any { it in files }) throw StorageException("a file is in the way")
        dirs += missing
    }

    /** Moves the file at [from] over [to], creating the directories of [to]. */
    fun move(from: String, to: String) {
        val entry = files[from] ?: throw StorageException("nothing to move")
        if (to in dirs) throw StorageException("a directory is in the way")
        makeDirs(parentOf(to))
        files.remove(from)
        put(to, entry.bytes)
    }

    /** Removes the file or directory tree at [path]. */
    fun delete(path: String) {
        files.remove(path)
        if (dirs.remove(path)) {
            files.keys.filter { it.startsWith("$path/") }.forEach(files::remove)
            dirs.filter { it.startsWith("$path/") }.forEach(dirs::remove)
        }
    }

    /** Every entry below [dir], recursively. */
    fun list(dir: String): List<StorageEntry> {
        if (dir !in dirs) return emptyList()
        val prefix = "$dir/"
        return dirs.filter { it.startsWith(prefix) }.map { StorageEntry(it.removePrefix(prefix), isDirectory = true, bytes = 0, modifiedEpochMs = 0) } +
            files.filterKeys { it.startsWith(prefix) }.map { (path, e) ->
                StorageEntry(path.removePrefix(prefix), isDirectory = false, bytes = e.bytes.size.toLong(), modifiedEpochMs = e.modifiedEpochMs)
            }
    }

    private fun put(path: String, bytes: ByteArray) {
        files[path] = Entry(bytes, Clock.System.now().toEpochMilliseconds(), ++revisions)
    }

    companion object {
        /** The files of this tab. */
        val shared: MemoryFiles = MemoryFiles()

        internal fun parentOf(path: String): String = path.substringBeforeLast('/', "")
    }
}
