package space.opensensor.data.history.parquet

import kotlin.test.Test
import kotlin.test.assertFailsWith

/** [PortableGzip] on every platform, against files PyArrow compressed and against the platform's own zlib. */
class PortableGzipTest {
    // gzip of "hello hello hello\n", as in GzipTest.
    private val member = byteArrayOf(
        31, -117, 8, 0, 0, 0, 0, 0, 2, -1, -53, 72, -51, -55, -55, 87, -56, 64, -112, 92, 0,
        59, 124, -118, -33, 18, 0, 0, 0,
    )

    private fun gunzip(input: ByteArray, size: Int): ByteArray = ByteArray(size).also { PortableGzip.gunzipInto(input, 0, input.size, it, 0, size) }

    @Test
    fun `every gzip page of the PyArrow fixtures decodes as on the platform`() {
        var pages = 0
        val both = ParquetCodecs.builtIn.with(ParquetCodec.GZIP) { src, srcOffset, srcLength, dst, dstOffset, dstLength ->
            val reference = Gzip.decompress(src.copyOfRange(srcOffset, srcOffset + srcLength), dstLength)
            PortableGzip.gunzipInto(src, srcOffset, srcLength, dst, dstOffset, dstLength).also {
                assertArrayEquals("page ${pages++}", reference, dst.copyOfRange(dstOffset, dstOffset + dstLength))
            }
        }
        for (name in listOf("plain-v1", "plain-v2", "dict-v1", "dict-v2")) {
            val file = ParquetFile.wrap(fixtureBytes("geoparquet/pyarrow/pa-gzip-$name.parquet"), name, both)
            for (leaf in file.leaves) file.readColumn(leaf)
        }
        assertTrue("only $pages pages", pages >= 24)
    }

    @Test
    fun `members with every optional header field and a stored block decode`() {
        // FHCRC, FEXTRA, FNAME and FCOMMENT set, the deflate data of `member`, its CRC and size.
        val extras = byteArrayOf(31, -117, 8, 30, 0, 0, 0, 0, 2, -1, 2, 0, 7, 7, 'n'.code.toByte(), 0, 'c'.code.toByte(), 0, 0, 0)
        assertEquals("hello hello hello\n", gunzip(extras + member.copyOfRange(10, member.size), 18).decodeToString())
        // One stored block holding "abc", CRC-32 0x352441c2.
        val stored = member.copyOf(10) + byteArrayOf(1, 3, 0, -4, -1, 97, 98, 99, 0xc2.toByte(), 0x41, 0x24, 0x35, 3, 0, 0, 0)
        assertEquals("abc", gunzip(stored, 3).decodeToString())
        assertEquals("abcabc", gunzip(stored + stored, 6).decodeToString())
    }

    @Test
    fun `every truncation and every changed trailer byte is refused`() {
        for (n in 0 until member.size) assertFailsWith<ParquetFormatException>("$n bytes") { gunzip(member.copyOf(n), 18) }
        for (i in member.size - 8 until member.size) {
            assertFailsWith<ParquetFormatException>("byte $i") { gunzip(member.copyOf().also { it[i] = (it[i] + 1).toByte() }, 18) }
        }
        for (size in listOf(0, 17, 19)) assertFailsWith<ParquetFormatException>("size $size") { gunzip(member, size) }
    }
}
