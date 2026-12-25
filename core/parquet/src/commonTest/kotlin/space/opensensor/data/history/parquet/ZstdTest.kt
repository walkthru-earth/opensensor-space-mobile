package space.opensensor.data.history.parquet

import kotlin.test.Test
import kotlin.test.assertFailsWith

/** The Zstandard decoder on small known frames. `ZstdOracleTest` compares it with libzstd on many more. */
class ZstdTest {

    private fun decode(frame: ByteArray, size: Int): ByteArray =
        ByteArray(size).also { assertEquals(size, Zstd.decompressInto(frame, 0, frame.size, it, 0, size)) }

    @Test
    fun `every kind of block and table decodes to its content`() {
        for (v in ZstdFrames.VALID) assertArrayEquals(v.name, v.expected, decode(v.frame, v.expected.size))
    }

    @Test
    fun `a frame decodes between two windows and leaves the bytes around them alone`() {
        for (v in ZstdFrames.VALID) {
            val src = ByteArray(5) { -1 } + v.frame + ByteArray(7) { -1 }
            val untouched = src.copyOf()
            val dst = ByteArray(v.expected.size + 20) { 0x55 }
            Zstd.decompressInto(src, 5, v.frame.size, dst, 11, v.expected.size)
            assertArrayEquals("${v.name}, input", untouched, src)
            assertArrayEquals(v.name, ByteArray(11) { 0x55 } + v.expected + ByteArray(9) { 0x55 }, dst)
        }
    }

    @Test
    fun `a corrupt or unsupported frame is refused for its own reason`() {
        for (r in ZstdFrames.REFUSED) {
            val e = assertFailsWith<ParquetFormatException>(r.name) { decode(r.frame, r.size) }
            assertTrue("${r.name}: ${e.message}", e.message!!.contains(r.reason))
        }
    }

    @Test
    fun `a frame cut anywhere is refused`() {
        for (v in ZstdFrames.VALID) {
            // Cut inside the last frame, since whole frames before it stay valid on their own.
            if (v.name in listOf("two frames", "skippable frames around a frame")) continue
            // No bytes at all are a valid way to hold no bytes.
            for (length in 1 until v.frame.size) {
                assertFailsWith<ParquetFormatException>("${v.name} cut at $length") { decode(v.frame.copyOf(length), v.expected.size) }
            }
        }
    }

    @Test
    fun `an output size other than the content is refused`() {
        for (v in ZstdFrames.VALID) {
            for (size in listOf(v.expected.size - 1, v.expected.size + 1)) {
                if (size >= 0) assertFailsWith<ParquetFormatException>("${v.name} into $size") { decode(v.frame, size) }
            }
        }
    }

    @Test
    fun `a window outside its buffer is refused`() {
        val frame = ZstdFrames.TEXT_120
        val out = ByteArray(120)
        for ((from, length) in listOf(-1 to 10, 0 to -1, 1 to frame.size, Int.MAX_VALUE to Int.MAX_VALUE)) {
            assertFailsWith<ParquetFormatException> { Zstd.decompressInto(frame, from, length, out, 0, 120) }
        }
        for ((from, length) in listOf(-1 to 120, 0 to -1, 1 to 120, Int.MAX_VALUE to Int.MAX_VALUE)) {
            assertFailsWith<ParquetFormatException> { Zstd.decompressInto(frame, 0, frame.size, out, from, length) }
        }
    }
}
