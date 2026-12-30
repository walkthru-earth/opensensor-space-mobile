package space.opensensor.data.history.parquet

import org.junit.Test
import java.util.zip.DataFormatException
import java.util.zip.Deflater
import kotlin.random.Random
import java.util.zip.Inflater as Zlib

/** [Inflater] against zlib through `java.util.zip`, on raw deflate streams, so no CRC hides a difference. The seeds are fixed. */
class InflateOracleTest {

    /** The bytes zlib makes of [stream] and how many it consumed, or null when it refuses or needs more than [size]. */
    private fun oracle(stream: ByteArray, size: Int): Pair<ByteArray, Int>? {
        val zlib = Zlib(true)
        try {
            zlib.setInput(stream)
            val out = ByteArray(size + 1)
            var n = 0
            while (!zlib.finished()) {
                val got = zlib.inflate(out, n, out.size - n)
                n += got
                if (n > size || (got == 0 && !zlib.finished())) return null
            }
            return out.copyOf(n) to stream.size - zlib.remaining
        } catch (_: DataFormatException) {
            return null
        } finally {
            zlib.end()
        }
    }

    private fun ours(stream: ByteArray, size: Int): Pair<ByteArray, Int> {
        val out = ByteArray(size)
        val inflater = Inflater(stream, stream.size, out, size)
        inflater.inflate(0, 0)
        return out.copyOf(inflater.produced) to inflater.position
    }

    private fun content(random: Random, size: Int): ByteArray = when (random.nextInt(4)) {
        0 -> random.nextBytes(size)
        1 -> random.nextInt(2, 40).let { symbols -> ByteArray(size) { minOf(random.nextInt(symbols), random.nextInt(symbols)).toByte() } }
        2 -> ByteArray(size) { (it / random.nextInt(1, 50)).toByte() }
        else -> ZstdFrames.text(size, random.nextInt())
    }

    private fun compress(random: Random, content: ByteArray): ByteArray {
        val deflater = Deflater(random.nextInt(0, 10), true)
        try {
            deflater.setStrategy(listOf(Deflater.DEFAULT_STRATEGY, Deflater.FILTERED, Deflater.HUFFMAN_ONLY).random(random))
            deflater.setInput(content)
            deflater.finish()
            val out = ByteArray(content.size * 2 + 1_000)
            var n = 0
            // The first call only applies a changed strategy and may write nothing. The buffer always has room for the rest.
            while (!deflater.finished()) n += deflater.deflate(out, n, out.size - n)
            return out.copyOf(n)
        } finally {
            deflater.end()
        }
    }

    @Test
    fun `random content from every level and strategy decodes to itself`() {
        val random = Random(1951)
        repeat(1_500) { n ->
            val content = content(random, if (n % 20 == 0) random.nextInt(100_000, 400_000) else random.nextInt(0, 20_000))
            val stream = compress(random, content)
            val (bytes, used) = ours(stream, content.size)
            assertArrayEquals("case $n", content, bytes)
            assertEquals("case $n consumed", stream.size, used)
        }
    }

    /** Both accept the same mutants, with the same bytes and the same end, and nothing but a [ParquetFormatException] leaves ours. */
    @Test
    fun `a mutated stream gets the answer zlib gives`() {
        val random = Random(1950)
        var accepted = 0
        val failures = ArrayList<String>()
        repeat(1_500) { n ->
            val size = random.nextInt(1, 3_000)
            val stream = compress(random, content(random, size))
            repeat(200) { m ->
                val mutant = stream.copyOf()
                repeat(random.nextInt(1, 4)) {
                    // Half of the changes go to the block header and the code lengths.
                    val at = random.nextInt(if (random.nextBoolean()) minOf(mutant.size, 60) else mutant.size)
                    mutant[at] = if (random.nextBoolean()) (mutant[at].toInt() xor (1 shl random.nextInt(8))).toByte() else random.nextInt(256).toByte()
                }
                val room = size + 200
                val reference = oracle(mutant, room)
                val decoded = try {
                    ours(mutant, room)
                } catch (e: ParquetFormatException) {
                    if (reference != null) failures += "frame $n mutant $m is read by zlib, ${e.message}"
                    null
                } catch (e: Throwable) {
                    failures += "frame $n mutant $m threw $e"
                    null
                }
                if (decoded != null) {
                    accepted++
                    if (reference == null) {
                        failures += "frame $n mutant $m is refused by zlib"
                    } else if (!reference.first.contentEquals(decoded.first) || reference.second != decoded.second) {
                        failures += "frame $n mutant $m differs from zlib"
                    }
                }
            }
        }
        if (failures.isNotEmpty()) fail("${failures.size} mutants:\n  ${failures.take(20).joinToString("\n  ")}")
        assertTrue("only $accepted mutants decoded, the comparison proves little", accepted > 10_000)
    }
}
