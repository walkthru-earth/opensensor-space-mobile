package space.opensensor.data.history.parquet

import com.github.luben.zstd.EndDirective
import com.github.luben.zstd.ZstdCompressCtx
import com.github.luben.zstd.ZstdDecompressCtx
import com.github.luben.zstd.ZstdException
import org.junit.Test
import java.io.ByteArrayOutputStream
import java.lang.management.ManagementFactory
import java.nio.ByteBuffer
import kotlin.random.Random

/** [Zstd] against libzstd, the reference decoder, through `zstd-jni`. The seeds are fixed. */
class ZstdOracleTest {

    private val libzstd = ZstdDecompressCtx()

    /** What libzstd makes of [frame] in exactly [size] bytes, or null when it refuses. */
    private fun oracle(frame: ByteArray, size: Int): ByteArray? {
        val out = ByteArray(size)
        return try {
            out.takeIf { libzstd.decompressByteArray(out, 0, size, frame, 0, frame.size) == size }
        } catch (_: ZstdException) {
            null
        }
    }

    private fun ours(frame: ByteArray, size: Int): ByteArray = ByteArray(size).also { Zstd.decompressInto(frame, 0, frame.size, it, 0, size) }

    /** Content of one of six shapes a page has, noise, runs, few symbols, sorted integers, text and slow floats. */
    private fun content(random: Random, size: Int): ByteArray = when (random.nextInt(6)) {
        0 -> random.nextBytes(size)
        1 -> {
            val out = ByteArray(size)
            var at = 0
            while (at < size) {
                val end = minOf(size, at + random.nextInt(1, 400))
                out.fill(random.nextInt(256).toByte(), at, end)
                at = end
            }
            out
        }
        2 -> random.nextInt(2, 40).let { symbols -> ByteArray(size) { minOf(random.nextInt(symbols), random.nextInt(symbols)).toByte() } }
        3 -> {
            val buffer = ByteBuffer.allocate(size + 8)
            var v = random.nextLong(1L shl 40)
            while (buffer.position() < size) buffer.putLong(v).also { v += random.nextInt(1000) }
            buffer.array().copyOf(size)
        }
        4 -> ZstdFrames.text(size, random.nextInt())
        else -> {
            val buffer = ByteBuffer.allocate(size + 4)
            var v = 20f
            while (buffer.position() < size) buffer.putFloat(v).also { v += random.nextInt(-3, 4) * 0.1f }
            buffer.array().copyOf(size)
        }
    }

    /** One frame at a random level from -5 to 19 with random header fields, flushed in up to three parts. */
    private fun compress(random: Random, content: ByteArray, checksum: Boolean = random.nextBoolean()): ByteArray = ZstdCompressCtx().use { ctx ->
        ctx.setLevel(random.nextInt(-5, 20)).setChecksum(checksum)
        if (random.nextInt(3) == 0) ctx.setWindowLog(random.nextInt(10, 22))
        if (random.nextInt(3) == 0) return ctx.setContentSize(random.nextBoolean()).compress(content)
        val out = ByteArrayOutputStream()
        val target = ByteBuffer.allocateDirect(1 shl 17)
        fun feed(from: Int, to: Int, end: EndDirective) {
            val source = ByteBuffer.allocateDirect(to - from).put(content, from, to - from).flip()
            do {
                val done = ctx.compressDirectByteBufferStream(target.clear(), source, end)
                target.flip()
                out.write(ByteArray(target.remaining()).also { target.get(it) })
            } while (!done || source.hasRemaining())
        }
        val cuts = List(random.nextInt(3)) { random.nextInt(content.size + 1) }.sorted()
        var from = 0
        for (cut in cuts) {
            feed(from, cut, EndDirective.FLUSH)
            from = cut
        }
        feed(from, content.size, EndDirective.END)
        out.toByteArray()
    }

    @Test
    fun `libzstd gives the same answer to every known frame`() {
        for (v in ZstdFrames.VALID) assertArrayEquals(v.name, v.expected, checkNotNull(oracle(v.frame, v.expected.size)) { v.name })
        for (r in ZstdFrames.REFUSED) assertNull(r.name, oracle(r.frame, r.size))
        for (r in ZstdFrames.STRICTER) assertNotNull(r.name, oracle(r.frame, r.size))
    }

    @Test
    fun `every page of the PyArrow fixtures decodes as in libzstd`() {
        var pages = 0
        val both = ParquetCodecs.builtIn.with(ParquetCodec.ZSTD) { src, srcOffset, srcLength, dst, dstOffset, dstLength ->
            val reference = checkNotNull(oracle(src.copyOfRange(srcOffset, srcOffset + srcLength), dstLength))
            Zstd.decompressInto(src, srcOffset, srcLength, dst, dstOffset, dstLength).also {
                assertArrayEquals("page ${pages++}", reference, dst.copyOfRange(dstOffset, dstOffset + dstLength))
            }
        }
        for (name in listOf("plain-v1", "plain-v2", "dict-v1", "dict-v2")) {
            val file = ParquetFile.wrap(fixtureBytes("geoparquet/pyarrow/pa-zstd-$name.parquet"), name, both)
            for (leaf in file.leaves) file.readColumn(leaf)
        }
        assertTrue("only $pages pages", pages >= 24)
    }

    @Test
    fun `random content from every level decodes to itself`() {
        val random = Random(452)
        repeat(600) { n ->
            // Mostly page sizes, and every 20th case a few blocks of 128 KiB.
            val content = content(random, if (n % 20 == 0) random.nextInt(130_000, 600_000) else random.nextInt(0, 20_000))
            val frame = compress(random, content)
            assertArrayEquals("case $n", content, ours(frame, content.size))
        }
    }

    /**
     * A mutant that decodes here must decode in libzstd to the same bytes, and nothing but a
     * [ParquetFormatException] may leave the decoder. The other way round, libzstd may read a mutant that is
     * refused here only for one of the [STRICTER] reasons, all of them against RFC 8878.
     */
    @Test
    fun `a mutated frame gets the answer libzstd gives`() {
        val random = Random(8878)
        var accepted = 0
        val failures = ArrayList<String>()
        repeat(MUTATED_FRAMES) { n ->
            val size = random.nextInt(1, 3_000)
            val frame = compress(random, content(random, size), checksum = false)
            repeat(MUTANTS_PER_FRAME) { m ->
                val mutant = frame.copyOf()
                repeat(random.nextInt(1, 4)) {
                    // Half of the changes go to the headers and tables, which sit at the front.
                    val at = random.nextInt(4, if (random.nextBoolean()) minOf(mutant.size, 40) else mutant.size)
                    mutant[at] = if (random.nextBoolean()) (mutant[at].toInt() xor (1 shl random.nextInt(8))).toByte() else random.nextInt(256).toByte()
                }
                val decoded = try {
                    ours(mutant, size)
                } catch (e: ParquetFormatException) {
                    if (STRICTER.none { it in e.message!! } && oracle(mutant, size) != null) failures += "frame $n mutant $m is read by libzstd, ${e.message}"
                    null
                } catch (e: Throwable) {
                    failures += "frame $n mutant $m threw $e"
                    null
                }
                if (decoded != null) {
                    accepted++
                    val reference = oracle(mutant, size)
                    if (reference == null) failures += "frame $n mutant $m is refused by libzstd, ${mutant.toHexString().take(200)}"
                    if (reference != null && !reference.contentEquals(decoded)) failures += "frame $n mutant $m differs from libzstd"
                }
            }
        }
        if (failures.isNotEmpty()) fail("${failures.size} mutants:\n  ${failures.take(20).joinToString("\n  ")}")
        assertTrue("only $accepted mutants decoded, the comparison proves little", accepted > 10_000)
    }

    /** The claims of a hostile frame must not size an allocation, only the page header's output size may. */
    @Test
    fun `a bomb is refused after a small allocation`() {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        for (r in ZstdFrames.REFUSED.filter { "bomb" in it.name }) {
            val out = ByteArray(r.size)
            var least = Long.MAX_VALUE
            repeat(20) {
                val before = threads.getThreadAllocatedBytes(Thread.currentThread().threadId())
                try {
                    Zstd.decompressInto(r.frame, 0, r.frame.size, out, 0, out.size)
                    fail("${r.name} accepted")
                } catch (_: ParquetFormatException) {
                }
                least = minOf(least, threads.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before)
            }
            assertTrue("${r.name} allocated $least bytes", least < 16 * 1024)
        }
    }

    /** Working memory for the largest block is its literals, at most 128 KiB, and small tables. */
    @Test
    fun `decoding a page allocates no more than the literals of one block and the tables`() {
        val threads = ManagementFactory.getThreadMXBean() as com.sun.management.ThreadMXBean
        val random = Random(7)
        val content = ByteArray(1_000_000) { minOf(random.nextInt(60), random.nextInt(60)).toByte() }
        val frame = ZstdCompressCtx().use { it.setLevel(3).compress(content) }
        val out = ByteArray(content.size)
        var least = Long.MAX_VALUE
        repeat(20) {
            val before = threads.getThreadAllocatedBytes(Thread.currentThread().threadId())
            Zstd.decompressInto(frame, 0, frame.size, out, 0, out.size)
            least = minOf(least, threads.getThreadAllocatedBytes(Thread.currentThread().threadId()) - before)
        }
        assertArrayEquals("content", content, out)
        assertTrue("allocated $least bytes for ${content.size}", least < 160 * 1024)
    }

    private companion object {
        val STRICTER = listOf("Huffman stream does not end where its literals do", "bit stream without an end mark", "FSE table has more than", "Huffman codes of")

        const val MUTATED_FRAMES = 1_000
        const val MUTANTS_PER_FRAME = 200
    }
}
