package space.opensensor.storage

import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertFalse
import kotlin.test.assertNull

class MemoryAtomicFilesTest : AtomicFilesContract() {
    private val files = MemoryFiles()
    override val root: String = "/contract"

    override fun newFiles(tempDir: String): AtomicFiles = MemoryAtomicFiles(tempDir, files)
    override fun newTree(): StorageTree = MemoryStorageTree(files)
    override fun newRecordingFiles(tempDir: String, synced: MutableList<String>): AtomicFiles = MemoryAtomicFiles(tempDir, files) { synced += it }
    override fun writeRaw(path: String, bytes: ByteArray) = files.write(path, bytes)
    override fun read(path: String): ByteArray? = files.read(path)

    @Test
    fun aCallerCannotChangeAStoredFileThroughItsArray() {
        val bytes = byteArrayOf(1, 2, 3)
        files.write("/a/b", bytes)
        bytes[0] = 9
        files.read("/a/b")!![1] = 9
        assertContentEquals(byteArrayOf(1, 2, 3), files.read("/a/b"))
    }

    @Test
    fun aFileAndADirectoryNeverShareAPath() {
        files.write("/a/b", ByteArray(1))
        assertFailsWith<StorageException> { files.write("/a", ByteArray(1)) }
        assertFailsWith<StorageException> { files.write("/a/b/c", ByteArray(1)) }
        assertNull(files.read("/a"))
        assertEquals(1L, files.size("/a/b"))
    }

    /** `/a` is a file, so nothing can go below it, however often the caller tries. */
    @Test
    fun aRefusedWriteOrMoveLeavesNoDirectoryBehind() {
        files.write("/a", byteArrayOf(1))
        files.write("/from", byteArrayOf(2))
        repeat(2) {
            assertFailsWith<StorageException> { files.write("/a/b/c", ByteArray(1)) }
            assertFailsWith<StorageException> { files.move("/from", "/a/d/e") }
            assertFailsWith<StorageException> { files.makeDirs("/a/f/g") }
        }
        for (path in listOf("/a", "/a/b", "/a/d", "/a/f", "/a/f/g")) assertFalse(files.isDirectory(path), path)
        assertNull(files.read("/a/b/c"))
        assertNull(files.read("/a/d/e"))
        assertContentEquals(byteArrayOf(1), files.read("/a"))
        assertContentEquals(byteArrayOf(2), files.read("/from"))
    }

    @Test
    fun deletingADirectoryKeepsASiblingWhoseNameStartsTheSame() {
        files.write("/x/run/1", ByteArray(1))
        files.write("/x/run-2/1", ByteArray(1))
        files.delete("/x/run")
        assertEquals(setOf("run-2", "run-2/1"), files.list("/x").map { it.path }.toSet())
    }
}
