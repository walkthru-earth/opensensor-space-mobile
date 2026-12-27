package space.opensensor.data.history.parquet

import kotlinx.coroutines.test.runTest
import kotlin.test.Test
import kotlin.test.assertFailsWith

/**
 * Sizes a file declares are checked before they size an allocation or a read: row counts, page sizes,
 * the head magic a tail read misses, and a source that keeps changing. Each case edits the footer of
 * the page index fixture through a [FooterCache], so the bytes stay the real PyArrow file.
 */
class ReaderLimitsTest {

    private val path = "parquet/discover/cells-24h-res7-pageindex.parquet"
    private val bytes by lazy { fixtureBytes(path) }
    private val md by lazy { ParquetFile.wrap(bytes, path).metadata }

    /** A tail that misses the head of the 31 KiB fixture, and no whole-file read. */
    private val remote = RangePolicy(4096, 8L shl 20, parallelism = 1, wholeFileBelowBytes = 0, tailPrefetchBytes = 8192)

    private suspend fun openWith(metadata: ParquetFileMetadata): ParquetReader {
        val cache = FooterCache()
        val source = MemoryRangeSource(bytes, path)
        cache.put(source.id(), metadata)
        return ParquetReader.open(source, footerCache = cache)
    }

    private fun withChunk(column: String, edit: (ColumnChunkMeta) -> ColumnChunkMeta): ParquetFileMetadata {
        val index = md.leaves.first { it.name == column }.index
        return md.copy(rowGroups = md.rowGroups.map { rg -> rg.copy(columns = rg.columns.mapIndexed { i, c -> if (i == index) edit(c) else c }) })
    }

    @Test
    fun `a row count above the cap fails before any slot is allocated`() = runTest {
        val rows = ParquetLimits.MAX_ROWS + 1
        val huge = md.copy(numRows = rows, rowGroups = md.rowGroups.map { it.copy(numRows = rows) })
        val e = assertFailsWith<ParquetFormatException> { openWith(huge).use { it.scan(ScanRequest(listOf("h3_index"))) } }
        assertTrue(e.message, e.message!!.contains("exceed the limit"))
    }

    @Test
    fun `a page larger than its chunk declares fails before its buffer is allocated`() = runTest {
        val small = withChunk("h3_index") { it.copy(totalUncompressedSize = 10) }
        val e = assertFailsWith<ParquetFormatException> { openWith(small).use { it.scan(ScanRequest(listOf("h3_index"))) } }
        assertTrue(e.message, e.message!!.contains("more than the 10"))
        // The untouched columns still read.
        assertEquals(190, openWith(small).use { it.scan(ScanRequest(listOf("devices"))) }.rowCount)
    }

    @Test
    fun `an offset index that leaves its chunk fails instead of reading outside it`() = runTest {
        val short = withChunk("h3_index") { it.copy(totalCompressedSize = 64) }
        val h3 = (ParquetFile.wrap(bytes, path).readColumn("h3_index") as ColumnValues.Int64).values
        // A range inside the row group, so the scan needs the page index.
        val request = ScanRequest(listOf("h3_index"), filterColumn = "h3_index", filterRanges = listOf(h3[45]..h3[50]))
        val e = assertFailsWith<ParquetFormatException> { openWith(short).use { it.scan(request) } }
        assertTrue(e.message, e.message!!.contains("leaves its chunk"))
    }

    @Test
    fun `a footer cache keeps nothing for an id that cannot tell versions apart`() = runTest {
        val cache = FooterCache()
        val id = SourceId("https://example.org/a.parquet", bytes.size.toLong(), "W/\"weak\"", cacheable = false)
        cache.put(id, md)
        assertEquals(0, cache.size)
        assertNull(cache.get(id))
        cache.put(id.copy(cacheable = true), md)
        assertEquals(1, cache.size)
    }

    @Test
    fun `the head magic is checked on a scan near the head when the tail misses it`() = runTest {
        val good = ParquetReader.open(MemoryRangeSource(bytes, path), policy = remote).use { it.scan(ScanRequest(listOf("h3_index"))) }
        assertEquals(190, good.rowCount)

        val bad = bytes.copyOf().also { it[0] = 'X'.code.toByte() }
        val reader = ParquetReader.open(MemoryRangeSource(bad, path), policy = remote)
        val e = assertFailsWith<ParquetFormatException> { reader.use { it.scan(ScanRequest(listOf("h3_index"))) } }
        assertTrue(e.message, e.message!!.contains("PAR1"))
    }

    @Test
    fun `a source that changes again after the retry fails as a format error`() = runTest {
        val changing = object : RangeSource {
            val inner = MemoryRangeSource(bytes, path)
            var tails = 0
            override suspend fun id() = inner.id()
            override suspend fun readTail(n: Int): ByteView {
                tails++
                return inner.readTail(n)
            }
            override suspend fun readRanges(ranges: List<LongRange>): List<ByteView> = throw SourceChangedException(inner.id(), "changed")
        }
        val reader = ParquetReader.open(changing, policy = remote)
        val e = assertFailsWith<ParquetFormatException> { reader.use { it.scan(ScanRequest(listOf("h3_index"))) } }
        assertTrue(e.message, e.message!!.contains("changed again"))
        assertEquals("one reopen", 2, changing.tails)

        val neverOpens = object : RangeSource {
            val inner = MemoryRangeSource(bytes, path)
            override suspend fun id() = inner.id()
            override suspend fun readTail(n: Int): ByteView = throw SourceChangedException(inner.id(), "changed")
            override suspend fun readRanges(ranges: List<LongRange>): List<ByteView> = inner.readRanges(ranges)
        }
        assertFailsWith<ParquetFormatException> { ParquetReader.open(neverOpens, policy = remote) }
    }

    private val text = LeafColumn(0, "note", ParquetType.BYTE_ARRAY, ParquetRepetition.REQUIRED, null)

    @Test
    fun `one value on many rows fails before the column grows past its limit`() {
        val value = ByteArray(ParquetLimits.MAX_COLUMN_BYTES / 4)
        val sink = ColumnSink(text, 5, 0, "test")
        repeat(4) { sink.putBytes(value, 0, value.size, optional = false) }
        val e = assertFailsWith<ParquetFormatException> { sink.putBytes(value, 0, value.size, optional = false) }
        assertTrue(e.message, e.message!!.contains("exceed the limit"))
    }

    @Test
    fun `a decode budget covers the footer and the slots and the pages of every read`() {
        fun read(budget: DecodeBudget) = ParquetFile.wrap(bytes, path, budget = budget).use { file -> file.leaves.forEach { file.readColumn(it) } }
        read(DecodeBudget(8L shl 20).also { read(it) })
        for (small in listOf(100L, md.footerLength * DecodeBudget.FOOTER_FACTOR + 100, 200_000L)) {
            val budget = DecodeBudget(small)
            assertFailsWith<ParquetFormatException> { repeat(100) { read(budget) } }
            assertTrue("the caller can tell why", budget.exhausted)
        }
    }

    /** A page header in Thrift compact form, then [body]. [values] is set for a dictionary page. */
    private fun page(size: Int, values: Int?, body: ByteArray): ByteArray {
        val out = ArrayList<Byte>()
        fun i32(v: Int) {
            out += 0x15
            var left = v.toLong() * 2
            while (left > 0x7F) {
                out += (left and 0x7F or 0x80).toByte()
                left = left shr 7
            }
            out += left.toByte()
        }
        i32(if (values == null) 0 else 2)
        i32(size)
        i32(body.size)
        if (values != null) {
            out += 0x4C
            i32(values)
            i32(ParquetEncoding.PLAIN.ordinal)
            out += 0
        }
        out += 0
        return out.toByteArray() + body
    }

    private fun decode(page: ByteArray, claimed: Long, budget: DecodeBudget): ParquetFormatException {
        val chunk = md.rowGroups[0].columns[0].copy(type = ParquetType.BYTE_ARRAY, codec = ParquetCodec.UNCOMPRESSED, numValues = 1, totalUncompressedSize = claimed, dataPageOffset = 0, dictionaryPageOffset = null)
        val decoder = ChunkDecoder(text, chunk, 1, null, ColumnSink(text, 1, 0, "test"), DecodeScratch(budget), ParquetCodecs.builtIn, page.size.toLong(), "test", budget)
        return assertFailsWith { decoder.decodeChunk(ByteView(page), 0) }
    }

    @Test
    fun `a page above the reader's limit goes over the budget and one above its chunk is damaged`() {
        val page = page(ParquetLimits.MAX_PAGE_BYTES + 1, null, ByteArray(9))
        for ((claimed, over) in listOf(0L to true, (1L shl 30) to true, 1_000L to false)) {
            val budget = DecodeBudget(32L shl 20)
            decode(page, claimed, budget)
            assertEquals("$claimed", over, budget.exhausted)
        }
    }

    @Test
    fun `a budget covers the index of a dictionary and what a buffer grows`() {
        // Nothing but lengths of zero, so the index takes as much as the page.
        val page = page(4_000, 1_000, ByteArray(4_000))
        for ((left, over) in listOf(7_999L to true, 8_000L to false)) {
            val budget = DecodeBudget(DecodeBudget.PAGE + left)
            decode(page, 0, budget)
            assertEquals("$left", over, budget.exhausted)
        }

        // Twice the old size, of which the caller paid 1,001.
        val budget = DecodeBudget(998)
        val scratch = DecodeScratch(budget)
        scratch.page(1_000)
        assertFailsWith<ParquetFormatException> { scratch.page(1_001) }
        assertTrue("goes over", budget.exhausted)
    }

    /** Two sizes whose sum wraps, once to -2 GiB and once to a number whose low half is +2 GiB. */
    private val wrapping = listOf(Long.MAX_VALUE to Long.MAX_VALUE - 2_147_483_646, Long.MAX_VALUE to Long.MAX_VALUE - 2_147_483_647)

    /** Two row groups of one text each. */
    private val texts by lazy {
        val sink = MemorySink()
        ParquetWriter(sink, listOf(ParquetWriter.Column("note", ParquetType.BYTE_ARRAY, utf8 = true)), ParquetCodec.UNCOMPRESSED).apply {
            begin()
            repeat(2) { rowGroup(listOf(ColumnValues.Binary(intArrayOf(0, 2), "ab".encodeToByteArray(), null))) }
            finish()
        }
        sink.toByteArray()
    }

    /** The footer of [texts] with [sizes] for its two row groups. */
    private fun stating(sizes: Pair<Long, Long>): ParquetFileMetadata {
        val footer = ParquetFile.wrap(texts).metadata
        return footer.copy(rowGroups = footer.rowGroups.zip(sizes.toList()) { rg, size -> rg.copy(columns = rg.columns.map { it.copy(totalUncompressedSize = size) }) })
    }

    @Test
    fun `sizes that overflow neither give a budget bytes back nor ask for gigabytes`() {
        val most = 16L shl 20
        for (sizes in wrapping) {
            fun sink(budget: DecodeBudget?) = stating(sizes).let { ColumnChunks(it, "test", ParquetCodecs.builtIn, texts.size.toLong(), budget).sink(it.leaves[0], 2, 0..1) }
            assertEquals(0, sink(null).count)

            // The hint and two slots of five bytes.
            val budget = DecodeBudget(most + 10 + 5)
            sink(budget)
            budget.charge(5, "the rest")
            assertFailsWith<ParquetFormatException> { budget.charge(1, "one more") }

            val small = DecodeBudget(most)
            assertFailsWith<ParquetFormatException> { sink(small) }
            assertTrue("goes over", small.exhausted)
        }
    }

    /** The public feed reads through this one, without a budget. */
    @Test
    fun `a scan takes sizes that overflow`() = runTest {
        for (sizes in wrapping) {
            val cache = FooterCache()
            val source = MemoryRangeSource(texts, "texts")
            cache.put(source.id(), stating(sizes))
            val batch = ParquetReader.open(source, footerCache = cache).use { it.scan(ScanRequest(listOf("note"))) }
            assertEquals(2, batch.rowCount)
        }
    }

    @Test
    fun `a budget never grows`() {
        val budget = DecodeBudget(100)
        assertFailsWith<ParquetFormatException> { budget.charge(-1, "a size") }
        assertTrue(budget.exhausted)
        assertFailsWith<ParquetFormatException> { budget.charge(0, "the next read") }
    }

    @Test
    fun `an LZ4 length that would overflow is refused`() {
        // 15, then 8,421,504 times 255 and 200 more is just above what an Int holds.
        val literals = ByteArray(8_421_506) { -1 }
        literals[0] = 0xF0.toByte()
        literals[literals.size - 1] = 200.toByte()
        assertFailsWith<ParquetFormatException> { Lz4Block.decompress(literals, 16) }
        // One literal, a match at offset 1 and the same length.
        val match = byteArrayOf(0x1F, 7, 1, 0) + literals.copyOfRange(1, literals.size)
        assertFailsWith<ParquetFormatException> { Lz4Block.decompress(match, 16) }
    }
}
