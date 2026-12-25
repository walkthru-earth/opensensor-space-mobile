package space.opensensor.data.history.parquet

/**
 * Gzip decoder in Kotlin (RFC 1952 around RFC 1951), for the browser, where the platform inflates only
 * asynchronously. Android and iOS keep zlib. The page buffer is the window, so nothing is allocated for
 * the output. Every length, code and match is checked first and every failure is a
 * [ParquetFormatException]. `InflateOracleTest` holds it to zlib on random and mutated streams.
 */
internal object PortableGzip {
    /** The contract of [gunzipInto]. */
    fun gunzipInto(src: ByteArray, srcOffset: Int, srcLength: Int, dst: ByteArray, dstOffset: Int, dstLength: Int): Int {
        if (srcLength <= 0) throw ParquetFormatException("gzip: empty input")
        if (srcOffset < 0 || srcOffset.toLong() + srcLength > src.size) throw ParquetFormatException("gzip: input window outside the buffer")
        if (dstOffset < 0 || dstLength < 0 || dstOffset.toLong() + dstLength > dst.size) throw ParquetFormatException("gzip: output window outside the buffer")
        val end = srcOffset + srcLength
        val inflater = Inflater(src, end, dst, dstOffset + dstLength)
        var ip = srcOffset
        var op = dstOffset
        while (ip < end) {
            val start = op
            inflater.inflate(skipGzipHeader(src, ip, end), start)
            ip = inflater.position
            op = inflater.produced
            if (end - ip < 8) throw ParquetFormatException("gzip: trailer truncated")
            if (leInt(src, ip) != crc32(dst, start, op)) throw ParquetFormatException("gzip: CRC mismatch")
            if (leInt(src, ip + 4) != op - start) throw ParquetFormatException("gzip: member size mismatch")
            ip += 8
        }
        if (op != dstOffset + dstLength) throw ParquetFormatException("gzip: produced ${op - dstOffset} of $dstLength bytes")
        return dstLength
    }
}

private const val FHCRC = 2
private const val FEXTRA = 4
private const val FNAME = 8
private const val FCOMMENT = 16

/** Skips one RFC 1952 member header at [at] and returns where the deflate data starts. */
internal fun skipGzipHeader(b: ByteArray, at: Int, end: Int): Int {
    fun u8(i: Int): Int = if (i < end) b[i].toInt() and 0xFF else throw ParquetFormatException("gzip: header truncated")
    if (u8(at) != 0x1f || u8(at + 1) != 0x8b) throw ParquetFormatException("gzip: not a gzip member")
    if (u8(at + 2) != 8) throw ParquetFormatException("gzip: compression method ${u8(at + 2)} is not deflate")
    val flags = u8(at + 3)
    if (flags and 0xE0 != 0) throw ParquetFormatException("gzip: reserved header flags set")
    var p = at + 10
    if (flags and FEXTRA != 0) p += 2 + (u8(p) or (u8(p + 1) shl 8))
    if (flags and FNAME != 0) { while (u8(p) != 0) p++; p++ }
    if (flags and FCOMMENT != 0) { while (u8(p) != 0) p++; p++ }
    if (flags and FHCRC != 0) p += 2
    if (p > end) throw ParquetFormatException("gzip: header truncated")
    return p
}

private val CRC_TABLE = IntArray(256) { n ->
    var c = n
    repeat(8) { c = if (c and 1 != 0) 0xEDB88320.toInt() xor (c ushr 1) else c ushr 1 }
    c
}

/** CRC-32 of `b[from, to)`. This module sits below `:core:protocol`, which has the streaming one. */
private fun crc32(b: ByteArray, from: Int, to: Int): Int {
    var c = -1
    for (i in from until to) c = CRC_TABLE[(c xor b[i].toInt()) and 0xFF] xor (c ushr 8)
    return c.inv()
}

private const val MAX_BITS = 15

/** Codes up to this length decode with one table read, longer ones bit by bit. */
private const val FAST_BITS = 10

private const val MAX_LITERAL_CODES = 286
private const val MAX_DISTANCE_CODES = 30
private const val END_OF_BLOCK = 256

private val LENGTH_BASE = intArrayOf(3, 4, 5, 6, 7, 8, 9, 10, 11, 13, 15, 17, 19, 23, 27, 31, 35, 43, 51, 59, 67, 83, 99, 115, 131, 163, 195, 227, 258)
private val LENGTH_EXTRA = intArrayOf(0, 0, 0, 0, 0, 0, 0, 0, 1, 1, 1, 1, 2, 2, 2, 2, 3, 3, 3, 3, 4, 4, 4, 4, 5, 5, 5, 5, 0)
private val DISTANCE_BASE = intArrayOf(1, 2, 3, 4, 5, 7, 9, 13, 17, 25, 33, 49, 65, 97, 129, 193, 257, 385, 513, 769, 1025, 1537, 2049, 3073, 4097, 6145, 8193, 12289, 16385, 24577)
private val DISTANCE_EXTRA = intArrayOf(0, 0, 0, 0, 1, 1, 2, 2, 3, 3, 4, 4, 5, 5, 6, 6, 7, 7, 8, 8, 9, 9, 10, 10, 11, 11, 12, 12, 13, 13)
private val CODE_LENGTH_ORDER = intArrayOf(16, 17, 18, 0, 8, 7, 9, 6, 10, 5, 11, 4, 12, 3, 13, 2, 14, 1, 15)

private fun fail(message: String): Nothing = throw ParquetFormatException("gzip: $message")

/** A canonical Huffman code. */
private class HuffmanCode(maxSymbols: Int) {
    /** Indexed by the next [FAST_BITS] bits. `symbol shl 4 or length`, 0 for a longer or unused code. */
    val fast = IntArray(1 shl FAST_BITS)
    val count = IntArray(MAX_BITS + 1)
    val symbols = IntArray(maxSymbols)
    private val next = IntArray(MAX_BITS + 2)

    /**
     * Builds the code of [n] symbols from `lengths[from, from + n)`. As in zlib, an incomplete code is
     * refused unless it is one code of one bit, or none at all, which only fails once it is used.
     */
    fun build(lengths: ByteArray, from: Int, n: Int, name: String): HuffmanCode {
        count.fill(0)
        for (i in 0 until n) count[lengths[from + i].toInt()]++
        count[0] = 0
        var left = 1
        var longest = 0
        for (len in 1..MAX_BITS) {
            left = (left shl 1) - count[len]
            if (left < 0) fail("$name code is oversubscribed")
            if (count[len] > 0) longest = len
        }
        if (left > 0 && longest > 1) fail("$name code is incomplete")
        next[1] = 0
        for (len in 1..MAX_BITS) next[len + 1] = next[len] + count[len]
        for (s in 0 until n) {
            val len = lengths[from + s].toInt()
            if (len != 0) symbols[next[len]++] = s
        }
        fast.fill(0)
        var code = 0
        var index = 0
        for (len in 1..FAST_BITS) {
            repeat(count[len]) {
                val entry = (symbols[index++] shl 4) or len
                // Codes arrive with their first bit lowest.
                var at = reverse(code++, len)
                while (at < fast.size) {
                    fast[at] = entry
                    at += 1 shl len
                }
            }
            code = code shl 1
        }
        return this
    }

    private fun reverse(code: Int, bits: Int): Int {
        var v = code
        var out = 0
        repeat(bits) {
            out = (out shl 1) or (v and 1)
            v = v ushr 1
        }
        return out
    }
}

private val FIXED_LITERALS by lazy {
    HuffmanCode(288).build(
        ByteArray(288) {
            if (it < 144) {
                8
            } else if (it < 256) {
                9
            } else if (it < 280) {
                7
            } else {
                8
            }
        },
        0,
        288,
        "literal"
    )
}
private val FIXED_DISTANCES by lazy { HuffmanCode(32).build(ByteArray(32) { 5 }, 0, 32, "distance") }

/** Inflates raw deflate streams of `src[.., end)` into [dst], never at or past [dstEnd]. */
internal class Inflater(private val src: ByteArray, private val end: Int, private val dst: ByteArray, private val dstEnd: Int) {
    /** Where the bytes after the stream start. */
    var position = 0
        private set

    /** Where the output of the stream ends in [dst]. */
    var produced = 0
        private set

    private var hold = 0L
    private var bits = 0
    private val lengths = ByteArray(MAX_LITERAL_CODES + MAX_DISTANCE_CODES)
    private val codeLengths = HuffmanCode(CODE_LENGTH_ORDER.size)
    private val literals = HuffmanCode(MAX_LITERAL_CODES)
    private val distances = HuffmanCode(MAX_DISTANCE_CODES)

    /** Inflates the stream at [from] to `dst[start, produced)`. A match never reaches before [start]. */
    fun inflate(from: Int, start: Int) {
        position = from
        produced = start
        hold = 0
        bits = 0
        do {
            val last = take(1)
            when (take(2)) {
                0 -> stored()
                1 -> codes(FIXED_LITERALS, FIXED_DISTANCES, start)
                2 -> {
                    readCodes()
                    codes(literals, distances, start)
                }
                else -> fail("invalid block type")
            }
        } while (last == 0)
        // Whole bytes read ahead belong to what follows.
        position -= bits ushr 3
        bits = 0
        hold = 0
    }

    private fun refill() {
        while (bits <= 56 && position < end) {
            hold = hold or ((src[position++].toLong() and 0xFF) shl bits)
            bits += 8
        }
    }

    private fun take(n: Int): Int {
        if (bits < n) {
            refill()
            if (bits < n) fail("stream truncated")
        }
        val v = (hold and ((1L shl n) - 1)).toInt()
        hold = hold ushr n
        bits -= n
        return v
    }

    private fun stored() {
        take(bits and 7)
        val length = take(16)
        if (length != take(16).inv() and 0xFFFF) fail("stored block lengths disagree")
        position -= bits ushr 3
        bits = 0
        hold = 0
        if (length > end - position) fail("stream truncated")
        if (length > dstEnd - produced) overflow()
        src.copyInto(dst, produced, position, position + length)
        position += length
        produced += length
    }

    private fun readCodes() {
        val literalCount = take(5) + 257
        val distanceCount = take(5) + 1
        val codeCount = take(4) + 4
        if (literalCount > MAX_LITERAL_CODES || distanceCount > MAX_DISTANCE_CODES) fail("too many length or distance codes")
        lengths.fill(0, 0, CODE_LENGTH_ORDER.size)
        for (i in 0 until codeCount) lengths[CODE_LENGTH_ORDER[i]] = take(3).toByte()
        codeLengths.build(lengths, 0, CODE_LENGTH_ORDER.size, "code length")
        // zlib takes the one bit exception for the other two codes only.
        if (codeLengths.count[1] == 1 && codeLengths.count.sum() == 1) fail("code length code is incomplete")
        val total = literalCount + distanceCount
        var i = 0
        while (i < total) {
            val symbol = symbol(codeLengths)
            if (symbol < 16) {
                lengths[i++] = symbol.toByte()
                continue
            }
            var value = 0
            val times = when (symbol) {
                16 -> {
                    if (i == 0) fail("no code length to repeat")
                    value = lengths[i - 1].toInt()
                    3 + take(2)
                }
                17 -> 3 + take(3)
                else -> 11 + take(7)
            }
            if (times > total - i) fail("code lengths overrun")
            lengths.fill(value.toByte(), i, i + times)
            i += times
        }
        if (lengths[END_OF_BLOCK].toInt() == 0) fail("no end of block code")
        literals.build(lengths, 0, literalCount, "literal")
        distances.build(lengths, literalCount, distanceCount, "distance")
    }

    private fun symbol(code: HuffmanCode): Int {
        if (bits < MAX_BITS) refill()
        val entry = code.fast[(hold and ((1L shl FAST_BITS) - 1)).toInt()]
        val length = entry and 15
        if (length != 0) {
            if (length > bits) fail("stream truncated")
            hold = hold ushr length
            bits -= length
            return entry ushr 4
        }
        var value = 0
        var first = 0
        var index = 0
        for (len in 1..MAX_BITS) {
            if (len > bits) fail("stream truncated")
            value = value or ((hold ushr (len - 1)).toInt() and 1)
            val count = code.count[len]
            if (value - first < count) {
                hold = hold ushr len
                bits -= len
                return code.symbols[index + value - first]
            }
            index += count
            first = (first + count) shl 1
            value = value shl 1
        }
        fail("invalid code")
    }

    private fun codes(literals: HuffmanCode, distances: HuffmanCode, start: Int) {
        var op = produced
        while (true) {
            val symbol = symbol(literals)
            if (symbol < END_OF_BLOCK) {
                if (op == dstEnd) overflow()
                dst[op++] = symbol.toByte()
                continue
            }
            if (symbol == END_OF_BLOCK) break
            val l = symbol - END_OF_BLOCK - 1
            if (l >= LENGTH_BASE.size) fail("invalid length code")
            val length = LENGTH_BASE[l] + take(LENGTH_EXTRA[l])
            val d = symbol(distances)
            if (d >= DISTANCE_BASE.size) fail("invalid distance code")
            val distance = DISTANCE_BASE[d] + take(DISTANCE_EXTRA[d])
            if (distance > op - start) fail("distance too far back")
            if (length > dstEnd - op) overflow()
            if (distance >= length) {
                dst.copyInto(dst, op, op - distance, op - distance + length)
                op += length
            } else {
                // The match overlaps what it writes.
                repeat(length) {
                    dst[op] = dst[op - distance]
                    op++
                }
            }
        }
        produced = op
    }

    private fun overflow(): Nothing = fail("page holds more bytes than its header says")
}
