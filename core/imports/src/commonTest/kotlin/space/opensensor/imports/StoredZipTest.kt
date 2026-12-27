package space.opensensor.imports

import kotlinx.coroutines.test.runTest
import space.opensensor.archive.StoredZipWriter
import space.opensensor.data.history.parquet.ByteArrayReader
import kotlin.random.Random
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFailsWith
import kotlin.test.assertTrue

class StoredZipTest {
    private val files = List(3) { i -> "sensor/f$i.parquet" to Random(i).nextBytes(100 + i) }

    private fun zip(zip64Limit: Long = 0xFFFFFFFFL, entryLimit: Int = 0xFFFF): ByteArray {
        val out = Memory()
        StoredZipWriter(out, zip64Limit, entryLimit).apply {
            for ((name, bytes) in files) add(name, ByteArrayReader(bytes), 0)
            finish()
        }
        return out.bytes()
    }

    private suspend fun refused(bytes: ByteArray): NotAddedReason = assertFailsWith<ZipRefused> { StoredZip.open(Chosen("z", bytes)) }.reason

    @Test
    fun everyFormTheWriterHasIsRead() = runTest {
        // Plain, with zip64 sizes and offsets, and with the zip64 end record alone.
        for (bytes in listOf(zip(), zip(zip64Limit = 10), zip(entryLimit = 2))) {
            val zip = StoredZip.open(Chosen("z", bytes))
            assertEquals(files.map { it.first }, zip.entries.map { it.path })
            for ((entry, file) in zip.entries.zip(files)) assertContentEquals(file.second, zip.read(entry))
        }
    }

    @Test
    fun aCommentMayFollowEvenOneThatLooksLikeAnEnd() = runTest {
        val plain = zip()
        val comment = byteArrayOf(0x50, 0x4b, 5, 6) + ByteArray(30)
        val bytes = plain + comment
        bytes[plain.size - 2] = comment.size.toByte()
        assertEquals(3, StoredZip.open(Chosen("z", bytes)).entries.size)
    }

    @Test
    fun aCutZipIsDamagedWhereverItIsCut() = runTest {
        val bytes = zip()
        for (size in 0 until bytes.size) assertEquals(NotAddedReason.ZIP_DAMAGED, refused(bytes.copyOf(size)), "$size")
    }

    @Test
    fun entriesThatShareBytesAreRefused() = runTest {
        val bytes = zip()
        val second = directory(bytes) + 46 + files[0].first.length
        // The second entry points at the first one's bytes.
        for (i in 42..45) bytes[second + i] = 0
        assertEquals(NotAddedReason.ZIP_DAMAGED, refused(bytes))
    }

    @Test
    fun aCountThatLeavesAFileOutIsRefused() = runTest {
        val bytes = zip()
        for (i in listOf(14, 12)) bytes[bytes.size - i] = 2
        assertEquals(NotAddedReason.ZIP_DAMAGED, refused(bytes))
    }

    /** Each number of an entry's own header, one after another, in both forms. */
    @Test
    fun anOwnHeaderThatDisagreesIsRefused() = runTest {
        val wide = LOCAL + files[0].first.length + 4
        for ((whole, places) in listOf(zip() to listOf(6, 14, 18, 22), zip(zip64Limit = 10) to listOf(6, 14, wide, wide + 8))) {
            for (at in places) {
                val bytes = whole.copyOf().also { it[at] = (it[at].toInt() xor 1).toByte() }
                val zip = StoredZip.open(Chosen("z", bytes))
                assertFailsWith<ZipRefused>("$at") { zip.read(zip.entries[0]) }
                assertContentEquals(files[1].second, zip.read(zip.entries[1]))
            }
        }
        // With a data descriptor the numbers come after the bytes.
        val later = zip().also { bytes ->
            bytes[6] = 8
            bytes.fill(0, 14, 26)
        }
        val zip = StoredZip.open(Chosen("z", later))
        assertContentEquals(files[0].second, zip.read(zip.entries[0]))
    }

    /** No changed byte may read outside the file or end in anything but a refusal. */
    @Test
    fun aWrongNumberAnywhereInTheDirectoryIsHarmless() = runTest {
        for (whole in listOf(zip(), zip(zip64Limit = 10))) {
            for (at in directory(whole) until whole.size) {
                for (value in listOf(0, 1, 0x7F, 0xFF)) {
                    val bytes = whole.copyOf().also { it[at] = value.toByte() }
                    try {
                        val zip = StoredZip.open(Chosen("z", bytes))
                        for (entry in zip.entries) assertTrue(zip.read(entry).size <= bytes.size)
                    } catch (_: ZipRefused) {
                        // The expected answer.
                    }
                }
            }
        }
    }

    private companion object {
        const val LOCAL = 30
    }

    private fun directory(bytes: ByteArray): Int = (0 until bytes.size - 4).first { at -> listOf(0x50, 0x4b, 1, 2).withIndex().all { (i, b) -> bytes[at + i].toInt() == b } }
}
