package space.opensensor.data.history.parquet

/**
 * Zstandard decoder (RFC 8878) for one or more frames, skippable ones included. The page buffer is the
 * window, so a match copies from bytes already written and no window is allocated. The declared content size,
 * every block, literal and match is checked against that buffer first, and every failure is a
 * [ParquetFormatException]. Dictionaries are refused by name. A content checksum is verified when the frame
 * carries one.
 *
 * `ZstdOracleTest` compares it with libzstd on random and mutated frames, and fails on one that decodes here
 * but is refused there or gives other bytes. Like libzstd with a whole
 * output buffer, a match may reach back past the declared window as long as it stays inside the frame.
 * libzstd is laxer with some corrupt Huffman data, such as a stream with bits left after its last literal,
 * which RFC 8878 calls corrupt. That is refused here.
 */
internal object Zstd {
    /** Decodes `src[srcOffset, srcOffset + srcLength)` into exactly `dst[dstOffset, dstOffset + dstLength)`. */
    fun decompressInto(src: ByteArray, srcOffset: Int, srcLength: Int, dst: ByteArray, dstOffset: Int, dstLength: Int): Int {
        if (srcOffset < 0 || srcLength < 0 || srcOffset.toLong() + srcLength > src.size) throw ParquetFormatException("zstd: input window outside the buffer")
        if (dstOffset < 0 || dstLength < 0 || dstOffset.toLong() + dstLength > dst.size) throw ParquetFormatException("zstd: output window outside the buffer")
        ZstdDecoder(src, srcOffset, srcOffset + srcLength, dst, dstOffset, dstOffset + dstLength).decode()
        return dstLength
    }
}

private const val MAX_BLOCK = 128 * 1024

/** Larger windows are refused by libzstd too. The window is never allocated here. */
private const val MAX_WINDOW_LOG = 31

/** RFC 8878 leaves the limit open. libzstd and the current format document refuse fewer. */
private const val MIN_LITERALS_FOR_FOUR_STREAMS = 6

private val LL_BASE = intArrayOf(0, 1, 2, 3, 4, 5, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16, 18, 20, 22, 24, 28, 32, 40, 48, 64, 128, 256, 512, 1024, 2048, 4096, 8192, 16384, 32768, 65536)
private val LL_BITS = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 3, 3, 4, 6, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
private val ML_BASE = IntArray(32) { it + 3 } + intArrayOf(35, 37, 39, 41, 43, 47, 51, 59, 67, 83, 99, 131, 259, 515, 1027, 2051, 4099, 8195, 16387, 32771, 65539)
private val ML_BITS = IntArray(32) + intArrayOf(1, 1, 1, 1, 2, 2, 3, 3, 4, 4, 5, 7, 8, 9, 10, 11, 12, 13, 14, 15, 16)
private val LL_DEFAULT = shortArrayOf(4, 3, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 2, 1, 1, 1, 2, 2, 2, 2, 2, 2, 2, 2, 2, 3, 2, 1, 1, 1, 1, 1, -1, -1, -1, -1)
private val ML_DEFAULT = shortArrayOf(1, 4, 3, 2, 2, 2, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1, -1, -1)
private val OF_DEFAULT = shortArrayOf(1, 1, 1, 1, 1, 1, 2, 2, 2, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, 1, -1, -1, -1, -1, -1)

private fun fail(message: String): Nothing = throw ParquetFormatException("zstd: $message")

private fun highBit(v: Int): Int = 31 - v.countLeadingZeroBits()

/** An FSE table. An entry packs the symbol (8 bits), the bits to read (8) and the next state's baseline (16). */
private class FseTable(maxLog: Int) {
    val entries = IntArray(1 shl maxLog)
    var log = 0

    fun rle(symbol: Int) {
        log = 0
        entries[0] = symbol
    }

    /** Fills the table from [count] normalized probabilities that sum to `1 shl tableLog`, -1 meaning "less than 1". */
    fun build(counts: ShortArray, count: Int, tableLog: Int): FseTable {
        val size = 1 shl tableLog
        val mask = size - 1
        val step = (size ushr 1) + (size ushr 3) + 3
        val next = IntArray(count)
        var high = size - 1
        for (s in 0 until count) {
            if (counts[s].toInt() == -1) {
                entries[high--] = s
                next[s] = 1
            } else {
                next[s] = counts[s].toInt()
            }
        }
        var p = 0
        for (s in 0 until count) {
            for (i in 0 until counts[s]) {
                entries[p] = s
                do p = (p + step) and mask while (p > high)
            }
        }
        if (p != 0) fail("FSE probabilities do not fill the table")
        for (u in 0 until size) {
            val s = entries[u]
            val n = next[s]++
            val bits = tableLog - highBit(n)
            entries[u] = s or (bits shl 8) or (((n shl bits) - size) shl 16)
        }
        log = tableLog
        return this
    }
}

private val LL_PREDEFINED = FseTable(6).build(LL_DEFAULT, LL_DEFAULT.size, 6)
private val ML_PREDEFINED = FseTable(6).build(ML_DEFAULT, ML_DEFAULT.size, 6)
private val OF_PREDEFINED = FseTable(5).build(OF_DEFAULT, OF_DEFAULT.size, 5)

/** Reads a bit stream from its last byte back to its first. Bits before the start read as zero and leave [left] negative. */
private class BackwardBits(private val b: ByteArray) {
    private var start = 0
    private var word = 0L
    private var avail = 0

    /** Bits not read yet, negative once a read went past the start. */
    var left = 0
        private set

    fun reset(from: Int, to: Int): BackwardBits {
        if (to <= from) fail("empty bit stream")
        val last = b[to - 1].toInt() and 0xFF
        if (last == 0) fail("bit stream without an end mark")
        start = from
        left = (to - from - 1) * 8 + highBit(last)
        avail = 0
        return this
    }

    /** Puts the next unread bits at the top of [word], at least 57 of them. */
    private fun refill() {
        if (left <= 0) {
            word = 0L
            avail = 64
            return
        }
        val top = (left + 7) ushr 3
        val drop = top * 8 - left
        var v = 0L
        if (top >= 8) {
            v = leLong(b, start + top - 8)
        } else {
            for (i in top - 1 downTo 0) v = (v shl 8) or (b[start + i].toLong() and 0xFF)
            v = v shl (64 - 8 * top)
        }
        word = v shl drop
        avail = 64 - drop
    }

    fun peek(n: Int): Int {
        if (avail < n) refill()
        return (word ushr (64 - n)).toInt()
    }

    fun skip(n: Int) {
        word = word shl n
        avail -= n
        left -= n
    }

    fun read(n: Int): Int {
        if (n == 0) return 0
        val v = peek(n)
        skip(n)
        return v
    }
}

private class ZstdDecoder(private val src: ByteArray, private var ip: Int, private val end: Int, private val dst: ByteArray, private var op: Int, private val opEnd: Int) {
    private var frameStart = op

    /** The most bytes a block of this frame may take or produce, the smaller of its window and [MAX_BLOCK]. */
    private var maxBlock = MAX_BLOCK
    private val bits = BackwardBits(src)
    private var rep0 = 1
    private var rep1 = 4
    private var rep2 = 8

    private val counts = ShortArray(53)
    private var huffman: ShortArray? = null
    private var huffmanLog = 0
    private var llOwn: FseTable? = null
    private var ofOwn: FseTable? = null
    private var mlOwn: FseTable? = null
    private var ll: FseTable? = null
    private var of: FseTable? = null
    private var ml: FseTable? = null

    // The literals of the current block, in the source for a raw section, else in [literalBuffer].
    private var literalBuffer = ByteArray(0)
    private var literals = src
    private var literalPos = 0
    private var literalEnd = 0

    private fun u8(i: Int): Int = src[i].toInt() and 0xFF

    private fun need(n: Int, limit: Int, what: String) {
        if (n > limit - ip) fail("$what is truncated")
    }

    /** [n] bytes, at most 8, little endian. */
    private fun le(n: Int, what: String): Long {
        need(n, end, what)
        var v = 0L
        for (i in n - 1 downTo 0) v = (v shl 8) or u8(ip + i).toLong()
        ip += n
        return v
    }

    fun decode() {
        val start = op
        while (ip < end) {
            val magic = le(4, "frame magic").toInt()
            if (magic and -16 == 0x184D2A50) {
                val size = le(4, "skippable frame")
                if (size > end - ip) fail("skippable frame is truncated")
                ip += size.toInt()
            } else {
                if (magic != -0x2D04AD8) fail("not a zstd frame")
                frame()
            }
        }
        if (op != opEnd) fail("produced ${op - start} of ${opEnd - start} bytes")
    }

    private fun frame() {
        val descriptor = le(1, "frame header").toInt()
        if (descriptor and 0x08 != 0) fail("reserved frame header bit is set")
        val singleSegment = descriptor and 0x20 != 0
        var window = Long.MAX_VALUE
        if (!singleSegment) {
            val b = le(1, "frame header").toInt()
            val log = 10 + (b ushr 3)
            if (log > MAX_WINDOW_LOG) fail("window of 2^$log bytes")
            window = (1L shl log) + (1L shl (log - 3)) * (b and 7)
        }
        val dictionary = le(DICTIONARY_ID_BYTES[descriptor and 3], "frame header")
        if (dictionary != 0L) fail("dictionary $dictionary is not supported")
        val declared = when (descriptor ushr 6) {
            0 -> if (singleSegment) le(1, "frame header") else -1L
            1 -> le(2, "frame header") + 256
            2 -> le(4, "frame header")
            else -> le(8, "frame header").also { if (it < 0) fail("frame content size is too large") }
        }
        if (declared > opEnd - op) fail("frame declares $declared bytes, the page has room for ${opEnd - op}")
        // A single segment frame has no window field, its content size is the window.
        maxBlock = minOf(if (singleSegment) declared else window, MAX_BLOCK.toLong()).toInt()
        frameStart = op
        rep0 = 1
        rep1 = 4
        rep2 = 8
        huffman = null
        ll = null
        of = null
        ml = null
        do {
            val header = le(3, "block header").toInt()
            val size = header ushr 3
            val type = (header ushr 1) and 3
            if (type != 3 && size > maxBlock) fail("block of $size bytes, at most $maxBlock")
            when (type) {
                0 -> {
                    need(size, end, "raw block")
                    if (size > opEnd - op) fail("raw block overruns the page")
                    src.copyInto(dst, op, ip, ip + size)
                    ip += size
                    op += size
                }
                1 -> {
                    need(1, end, "RLE block")
                    if (size > opEnd - op) fail("RLE block overruns the page")
                    dst.fill(src[ip++], op, op + size)
                    op += size
                }
                2 -> {
                    need(size, end, "compressed block")
                    block(ip + size)
                }
                else -> fail("reserved block type")
            }
        } while (header and 1 == 0)
        if (declared >= 0 && op - frameStart != declared.toInt()) fail("frame declares $declared bytes but holds ${op - frameStart}")
        if (descriptor and 0x04 != 0) {
            val stored = le(4, "checksum")
            if (stored != (xxHash64(dst, frameStart, op) and 0xFFFF_FFFFL)) fail("checksum mismatch")
        }
    }

    private fun block(limit: Int) {
        val room = minOf(opEnd - op, maxBlock)
        val stop = op + room
        literalsSection(limit, room)
        need(1, limit, "sequences section")
        var n = u8(ip++)
        if (n >= 128) {
            if (n == 255) {
                need(2, limit, "sequence count")
                n = u8(ip) + (u8(ip + 1) shl 8) + 0x7F00
                ip += 2
            } else {
                need(1, limit, "sequence count")
                n = ((n - 128) shl 8) + u8(ip++)
            }
        }
        if (n > 0) {
            sequences(n, limit, stop)
        } else if (ip != limit) {
            fail("data after a block without sequences")
        }
        val rest = literalEnd - literalPos
        if (rest > stop - op) fail("literals overrun the block")
        literals.copyInto(dst, op, literalPos, literalEnd)
        op += rest
        ip = limit
    }

    /** Every literal ends up in the output, so more than the [room] left there are refused before they are stored. */
    private fun literalsSection(limit: Int, room: Int) {
        need(1, limit, "literals section")
        val b0 = u8(ip)
        val type = b0 and 3
        val format = (b0 ushr 2) and 3
        if (type < 2) {
            val headerBytes = if (format and 1 == 0) {
                1
            } else if (format == 1) {
                2
            } else {
                3
            }
            need(headerBytes, limit, "literals header")
            val size = when (headerBytes) {
                1 -> b0 ushr 3
                2 -> (b0 ushr 4) or (u8(ip + 1) shl 4)
                else -> (b0 ushr 4) or (u8(ip + 1) shl 4) or (u8(ip + 2) shl 12)
            }
            if (size > room) fail("literals of $size bytes overrun the block")
            ip += headerBytes
            if (type == 0) {
                need(size, limit, "literals")
                literals = src
                literalPos = ip
                ip += size
            } else {
                need(1, limit, "literals")
                buffer(size).fill(src[ip++], 0, size)
            }
            literalEnd = literalPos + size
            return
        }
        val headerBytes = if (format < 2) 3 else format + 2
        need(headerBytes, limit, "literals header")
        var h = 0L
        for (i in headerBytes - 1 downTo 0) h = (h shl 8) or u8(ip + i).toLong()
        ip += headerBytes
        val sizeBits = if (format < 2) 10 else 6 + 4 * format
        val mask = (1L shl sizeBits) - 1
        val size = ((h ushr 4) and mask).toInt()
        val compressed = ((h ushr (4 + sizeBits)) and mask).toInt()
        if (size > room) fail("literals of $size bytes overrun the block")
        need(compressed, limit, "literals")
        val stop = ip + compressed
        if (type == 2) {
            readHuffman(stop)
        } else if (huffman == null) {
            fail("literals reuse a Huffman table that does not exist")
        }
        val out = buffer(size)
        if (format == 0) {
            huffmanStream(ip, stop, out, 0, size)
        } else {
            need(6, stop, "literals jump table")
            val s1 = u8(ip) or (u8(ip + 1) shl 8)
            val s2 = u8(ip + 2) or (u8(ip + 3) shl 8)
            val s3 = u8(ip + 4) or (u8(ip + 5) shl 8)
            ip += 6
            if (s1 + s2 + s3 > stop - ip) fail("literals jump table overruns")
            if (size < MIN_LITERALS_FOR_FOUR_STREAMS) fail("too few literals for four streams")
            val part = (size + 3) / 4
            val at = ip
            huffmanStream(at, at + s1, out, 0, part)
            huffmanStream(at + s1, at + s1 + s2, out, part, 2 * part)
            huffmanStream(at + s1 + s2, at + s1 + s2 + s3, out, 2 * part, 3 * part)
            huffmanStream(at + s1 + s2 + s3, stop, out, 3 * part, size)
        }
        ip = stop
        literalEnd = size
    }

    private fun buffer(size: Int): ByteArray {
        if (literalBuffer.size < size) literalBuffer = ByteArray(minOf(MAX_BLOCK, maxOf(size, literalBuffer.size * 2)))
        literals = literalBuffer
        literalPos = 0
        return literalBuffer
    }

    private fun huffmanStream(from: Int, to: Int, out: ByteArray, first: Int, until: Int) {
        val table = huffman!!
        val log = huffmanLog
        val b = bits.reset(from, to)
        for (i in first until until) {
            val e = table[b.peek(log)].toInt()
            b.skip(e and 0xF)
            out[i] = (e ushr 4).toByte()
        }
        if (b.left != 0) fail("Huffman stream does not end where its literals do")
    }

    /** Reads a Huffman tree description at [ip] and leaves [ip] after it. */
    private fun readHuffman(limit: Int) {
        need(1, limit, "Huffman table")
        val header = u8(ip++)
        // 255 symbols at most, the weight of the last one is implied.
        val weights = ByteArray(256)
        var n = 0
        if (header >= 128) {
            n = header - 127
            need((n + 1) / 2, limit, "Huffman weights")
            for (i in 0 until n) weights[i] = (if (i and 1 == 0) u8(ip + i / 2) ushr 4 else u8(ip + i / 2) and 0xF).toByte()
            ip += (n + 1) / 2
        } else {
            need(header, limit, "Huffman weights")
            val stop = ip + header
            val table = FseTable(6)
            // Weights end at 11, the longest code. libzstd refuses a table that names more.
            readFse(table, stop, 11, 6)
            val b = bits.reset(ip, stop)
            var s1 = b.read(table.log)
            var s2 = b.read(table.log)
            if (b.left < 0) fail("Huffman weights are truncated")
            while (true) {
                if (n > 253) fail("too many Huffman weights")
                val e = table.entries[s1]
                weights[n++] = e.toByte()
                s1 = (e ushr 16) + b.read((e ushr 8) and 0xFF)
                if (b.left < 0) {
                    weights[n++] = table.entries[s2].toByte()
                    break
                }
                val swap = s1
                s1 = s2
                s2 = swap
            }
            ip = stop
        }
        var total = 0
        var ones = 0
        for (i in 0 until n) {
            if (weights[i] > 11) fail("Huffman weight ${weights[i]} is too large")
            if (weights[i] > 0) total += 1 shl (weights[i] - 1)
            if (weights[i].toInt() == 1) ones++
        }
        if (total == 0) fail("Huffman weights are all zero")
        // The longest codes have weight 1 by definition. A table without one still decodes, but no encoder made it.
        if (ones == 0) fail("Huffman table has no weight of 1")
        val log = highBit(total) + 1
        if (log > 11) fail("Huffman codes of $log bits")
        val rest = (1 shl log) - total
        if (rest and (rest - 1) != 0) fail("Huffman weights do not complete a tree")
        weights[n++] = (highBit(rest) + 1).toByte()
        val table = huffman?.takeIf { it.size >= 1 shl log } ?: ShortArray(1 shl log)
        var at = 0
        for (w in 1..log) {
            for (s in 0 until n) {
                if (weights[s].toInt() != w) continue
                val span = 1 shl (w - 1)
                table.fill(((s shl 4) or (log + 1 - w)).toShort(), at, at + span)
                at += span
            }
        }
        huffman = table
        huffmanLog = log
    }

    /** Reads an FSE table description at [ip], leaves [ip] after it and builds [table]. */
    private fun readFse(table: FseTable, limit: Int, maxSymbol: Int, maxLog: Int) {
        var at = 0
        val from = ip
        fun peek(n: Int): Int {
            var v = 0
            val first = from + (at ushr 3)
            for (i in 0 until 3) if (first + i < limit) v = v or (u8(first + i) shl (8 * i))
            return (v ushr (at and 7)) and ((1 shl n) - 1)
        }
        val log = peek(4) + 5
        at += 4
        if (log > maxLog) fail("FSE table of $log bits, at most $maxLog")
        var remaining = 1 shl log
        var symbol = 0
        while (remaining > 0) {
            if (symbol > maxSymbol) fail("FSE table has more than ${maxSymbol + 1} symbols")
            // A value 0..remaining+1 takes one bit less when it is small enough.
            val width = highBit(remaining + 1) + 1
            val short = (1 shl width) - 1 - (remaining + 1)
            val low = peek(width - 1)
            val value = if (low < short) {
                at += width - 1
                low
            } else {
                val v = peek(width)
                at += width
                if (v >= 1 shl (width - 1)) v - short else v
            }
            val count = value - 1
            remaining -= if (count < 0) 1 else count
            counts[symbol++] = count.toShort()
            if (count == 0) {
                while (true) {
                    val zeros = peek(2)
                    at += 2
                    if (symbol + zeros > maxSymbol + 1) fail("FSE table has more than ${maxSymbol + 1} symbols")
                    for (i in 0 until zeros) counts[symbol++] = 0
                    if (zeros < 3) break
                }
            }
            if (at > (limit - from) * 8) fail("FSE table is truncated")
        }
        ip = from + ((at + 7) ushr 3)
        table.build(counts, symbol, log)
    }

    private fun sequences(n: Int, limit: Int, stop: Int) {
        need(1, limit, "sequence modes")
        val modes = u8(ip++)
        if (modes and 3 != 0) fail("reserved sequence mode bits are set")
        val ll = when (modes ushr 6) {
            0 -> LL_PREDEFINED
            3 -> ll ?: fail("sequences reuse a table that does not exist")
            else -> (llOwn ?: FseTable(9).also { llOwn = it }).also { readTable(it, modes ushr 6, limit, 35, 9) }
        }
        val of = when ((modes ushr 4) and 3) {
            0 -> OF_PREDEFINED
            3 -> of ?: fail("sequences reuse a table that does not exist")
            else -> (ofOwn ?: FseTable(8).also { ofOwn = it }).also { readTable(it, (modes ushr 4) and 3, limit, 31, 8) }
        }
        val ml = when ((modes ushr 2) and 3) {
            0 -> ML_PREDEFINED
            3 -> ml ?: fail("sequences reuse a table that does not exist")
            else -> (mlOwn ?: FseTable(9).also { mlOwn = it }).also { readTable(it, (modes ushr 2) and 3, limit, 52, 9) }
        }
        this.ll = ll
        this.of = of
        this.ml = ml
        val b = bits.reset(ip, limit)
        var llState = b.read(ll.log)
        var ofState = b.read(of.log)
        var mlState = b.read(ml.log)
        for (i in 0 until n) {
            val le = ll.entries[llState]
            val oe = of.entries[ofState]
            val me = ml.entries[mlState]
            val ofCode = oe and 0xFF
            val value = (1L shl ofCode) + (b.read(ofCode).toLong() and 0xFFFF_FFFFL)
            val matchLength = ML_BASE[me and 0xFF] + b.read(ML_BITS[me and 0xFF])
            val literalLength = LL_BASE[le and 0xFF] + b.read(LL_BITS[le and 0xFF])
            if (i < n - 1) {
                llState = (le ushr 16) + b.read((le ushr 8) and 0xFF)
                mlState = (me ushr 16) + b.read((me ushr 8) and 0xFF)
                ofState = (oe ushr 16) + b.read((oe ushr 8) and 0xFF)
            }
            if (b.left < 0) fail("sequences are truncated")
            val offset: Int
            if (value > 3) {
                if (value - 3 > op - frameStart + literalLength.toLong()) fail("match offset ${value - 3} reaches before the frame")
                offset = (value - 3).toInt()
                rep2 = rep1
                rep1 = rep0
                rep0 = offset
            } else {
                when (value.toInt() + if (literalLength == 0) 1 else 0) {
                    1 -> offset = rep0
                    2 -> {
                        offset = rep1
                        rep1 = rep0
                        rep0 = offset
                    }
                    3 -> {
                        offset = rep2
                        rep2 = rep1
                        rep1 = rep0
                        rep0 = offset
                    }
                    else -> {
                        offset = rep0 - 1
                        rep2 = rep1
                        rep1 = rep0
                        rep0 = offset
                    }
                }
            }
            if (literalLength > literalEnd - literalPos) fail("a sequence takes more literals than the block has")
            if (literalLength + matchLength > stop - op) fail("a sequence overruns the block")
            literals.copyInto(dst, op, literalPos, literalPos + literalLength)
            literalPos += literalLength
            op += literalLength
            if (offset <= 0 || offset > op - frameStart) fail("match offset $offset reaches before the frame")
            val from = op - offset
            if (offset >= matchLength) {
                dst.copyInto(dst, op, from, from + matchLength)
            } else {
                for (k in 0 until matchLength) dst[op + k] = dst[from + k]
            }
            op += matchLength
        }
        if (b.left != 0) fail("sequence bits left over")
    }

    /** Mode 1, one symbol for every sequence, or mode 2, a table description. */
    private fun readTable(table: FseTable, mode: Int, limit: Int, maxSymbol: Int, maxLog: Int) {
        if (mode == 1) {
            need(1, limit, "sequence table")
            val symbol = u8(ip++)
            if (symbol > maxSymbol) fail("sequence code $symbol, at most $maxSymbol")
            table.rle(symbol)
        } else {
            readFse(table, limit, maxSymbol, maxLog)
        }
    }

    private companion object {
        val DICTIONARY_ID_BYTES = intArrayOf(0, 1, 2, 4)
    }
}

private const val P1 = -7046029288634856825L
private const val P2 = -4417276706812531889L
private const val P3 = 1609587929392839161L
private const val P4 = -8796714831421723037L
private const val P5 = 2870177450012600261L

/** XXH64 with seed 0 of `b[from, to)`, the frame's content checksum. */
private fun xxHash64(b: ByteArray, from: Int, to: Int): Long {
    fun round(acc: Long, v: Long): Long = (acc + v * P2).rotateLeft(31) * P1
    fun merge(h: Long, v: Long): Long = (h xor round(0, v)) * P1 + P4
    var p = from
    var h: Long
    if (to - from >= 32) {
        var v1 = P1 + P2
        var v2 = P2
        var v3 = 0L
        var v4 = -P1
        while (to - p >= 32) {
            v1 = round(v1, leLong(b, p))
            v2 = round(v2, leLong(b, p + 8))
            v3 = round(v3, leLong(b, p + 16))
            v4 = round(v4, leLong(b, p + 24))
            p += 32
        }
        h = v1.rotateLeft(1) + v2.rotateLeft(7) + v3.rotateLeft(12) + v4.rotateLeft(18)
        h = merge(merge(merge(merge(h, v1), v2), v3), v4)
    } else {
        h = P5
    }
    h += (to - from).toLong()
    while (to - p >= 8) {
        h = (h xor round(0, leLong(b, p))).rotateLeft(27) * P1 + P4
        p += 8
    }
    if (to - p >= 4) {
        h = (h xor ((leInt(b, p).toLong() and 0xFFFF_FFFFL) * P1)).rotateLeft(23) * P2 + P3
        p += 4
    }
    while (p < to) {
        h = (h xor ((b[p].toLong() and 0xFF) * P5)).rotateLeft(11) * P1
        p++
    }
    h = (h xor (h ushr 33)) * P2
    h = (h xor (h ushr 29)) * P3
    return h xor (h ushr 32)
}
