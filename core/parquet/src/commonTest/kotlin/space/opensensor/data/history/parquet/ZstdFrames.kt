package space.opensensor.data.history.parquet

/**
 * Small Zstandard frames, each with the bytes it holds or the reason it is refused. [ZstdTest] decodes them on
 * the JVM and on iOS, and `ZstdOracleTest` checks on the JVM that libzstd gives the same answer to every one.
 * The hex frames were made with `zstd-jni` 1.6.0-2, the others are put together field by field from RFC 8878.
 */
internal object ZstdFrames {
    class Valid(val name: String, val frame: ByteArray, val expected: ByteArray)

    /** [reason] is part of the message, so a frame cannot pass by failing on another check. */
    class Refused(val name: String, val frame: ByteArray, val size: Int, val reason: String)

    /** Sensor-like text, the content of the `zstd-jni` frames. */
    fun text(size: Int, seed: Int = 7): ByteArray {
        val words = listOf("pm25", "pm10", "hum", "temp", "co2", "voc", "nox", "press")
        var x = seed
        val out = StringBuilder()
        while (out.length < size) {
            x = x * 1103515245 + 12345
            out.append(words[(x ushr 16) and 7]).append('=').append((x ushr 20) and 1023).append(' ')
        }
        return out.substring(0, size).encodeToByteArray()
    }

    fun bytes(vararg values: Int): ByteArray = ByteArray(values.size) { values[it].toByte() }

    /** One frame without a content size. [window] 0x00 is 1 KiB, 0x38 is 128 KiB. */
    fun frame(vararg blocks: ByteArray, window: Int = 0x38, descriptor: Int = 0): ByteArray {
        val out = TestBytes().putInt(MAGIC).put(descriptor).put(window)
        for (b in blocks) out.put(b)
        return out.toByteArray()
    }

    /** A block of [type] 0 raw, 1 RLE, 2 compressed or 3 reserved, whose header says [size]. */
    fun block(type: Int, content: ByteArray, size: Int = content.size, last: Boolean = true): ByteArray {
        val header = (size shl 3) or (type shl 1) or (if (last) 1 else 0)
        return bytes(header, header ushr 8, header ushr 16) + content
    }

    /** Literal "a", then one 3 byte match at [offset] 1 to 4, every table in RLE mode. */
    fun match(offset: Int): ByteArray = block(2, bytes(0x08, 'a'.code, 1, 0x54, 1, 2, 0, 0b100 or (offset - 1)))

    /** Huffman literals of [size] in one or four streams, then no sequences. */
    fun huffman(size: Int, table: ByteArray, streams: ByteArray, four: Boolean = false): ByteArray {
        val header = 2 or (if (four) 4 else 0) or (size shl 4) or ((table.size + streams.size) shl 14)
        return block(2, bytes(header, header ushr 8, header ushr 16) + table + streams + bytes(0))
    }

    /** Literals "abcdefghi", then one 3 byte match at repeat offset [n], 1 to 3. A new frame starts them at 1, 4 and 8. */
    private fun repeatOffset(n: Int): ByteArray =
        block(2, bytes(9 shl 3) + "abcdefghi".encodeToByteArray() + bytes(1, 0x54, 9, if (n == 1) 0 else 1, 0, if (n == 1) 1 else n))

    /** Literals "ab" and a match at offset 2, which leaves the repeat offsets at 2, 1 and 4. */
    private val MOVED_OFFSETS = frame(block(2, bytes(2 shl 3, 'a'.code, 'b'.code, 1, 0x54, 2, 2, 0, 0b101)))

    /** One sequence whose match lengths have the table description [table]. */
    private fun matchLengths(table: ByteArray): ByteArray = frame(block(2, bytes(0x08, 'a'.code, 1, 0x58, 1, 2) + table))

    /** An FSE table of 512 states and more than 53 symbols, the number of match length codes. */
    private val TOO_MANY_SYMBOLS = (
        "2440800001020404040404040404040404040404040404040404040404040404040404040404040404040404040404040404" +
            "0404040404040400"
        ).hexToByteArray()

    /** An FSE table of 512 states that starts with a run of more than 53 unused symbols. */
    private val TOO_MANY_UNUSED = bytes(0x14, 0xE0, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF, 0xFF)

    /** Huffman literals of 200,000 bytes in four streams, more than any block may hold. */
    private fun hugeLiterals(): ByteArray = (14L or (200_000L shl 4) or (12L shl 22)).let { header ->
        block(2, ByteArray(5) { (header shr (8 * it)).toByte() } + TWO_SYMBOLS + fourStreams(1, 1) + bytes(0))
    }

    /** Symbols 0 and 1 with weight 1 each, one bit per literal. The second weight is implied. */
    val TWO_SYMBOLS = bytes(128, 0x10)

    /** The same two symbols with weight 2 each, so no code has the full length of 2 bits. */
    val NO_WEIGHT_ONE = bytes(128, 0x20)

    /** An FSE table whose only symbol has every state and reads no bits, so its weights never end. */
    val ENDLESS_WEIGHTS = bytes(6, 0xF0, 0x03, 0, 0, 0, 1)

    /** Four streams of [perStream] literals but for a last one of [last], every literal 0. */
    private fun fourStreams(perStream: Int, last: Int): ByteArray =
        bytes(1, 0, 1, 0, 1, 0, 1 shl perStream, 1 shl perStream, 1 shl perStream, 1 shl last)

    private val HELLO = "hello zstd".encodeToByteArray()
    private val RAW_HELLO = frame(block(0, HELLO))

    /** A skippable frame of 3 bytes. */
    private val SKIPPABLE = TestBytes().putInt(0x184D2A53).putInt(3).put(bytes(1, 2, 3)).toByteArray()

    /** One stream of FSE weighted Huffman literals and 6 sequences with the predefined tables. */
    val TEXT_120: ByteArray = (
        "28b52ffd2078d5020072451115a0356dd0be6972507efd9b74258958a3b54dffb306268f120f3f0651b4523710a195b385539da2764653d94d1e3551" +
            "bd38004189c98f41d478b734b5ba0f32d0e2baa50906006010e3ab194dddc132525583a3af0905"
        ).hexToByteArray()

    /**
     * Two flushed halves of 900 bytes and a checksum. The first block has Huffman literals in four streams and
     * its own three tables. The second reuses the Huffman table for one stream and two of the three tables.
     */
    val FLUSHED: ByteArray = (
        "28b52ffd0468040b00a6d22c14a0a9d8a87df3fb7857d5f715b969734b5eab2a1c2e00250022009ea312eb892cb1dff960090780fcea5839020606e0" +
            "c81e07824001989b83b01800ae0e90fe68180a00bb1e6208046493bb3225341b4de89c32fb38b776e8dc3b48cc8a55e748240488038043fd5d35f966" +
            "940734cd7088468674e65a557f25e7bc892e55275b7555f27baa0a6dbb464c38a5f3890447c0c000f443965876b2cb51e7aa6cff7bd5f8a637b56eaf" +
            "f9545877bdc944d3226b0363a841189857ea4c9b01304640e6d87920c4b93e91c1be64719bdc54c00681e6089e9b59f2c9111c9d92e267b8670967cb" +
            "28748073db735aa9bf81b06335e18b9527b20669b626b86cef0c57aa8d6d2c337b05042168bc7b500946052d356910314293ee3021f6b9543abda71a" +
            "44198209fc2dd61a65958e952699fa54a67fc398814141cbdd92de096f6d9e103e615177bcb08ff79462b79054b23d87b3bf1aa9a92b8dd5c82b73b1" +
            "1a7c0800530e1af450c87ce97fbc578a28b59afa44eaaa7e77a54e7ce5aa1899789a5a553d97d268ce2c66fd1019b56eea1355a6e48628ad319d088d" +
            "4566b1a22aa1cb6ee5deae3354e7b9a47fd9e8ca2cb413de8f442dc99969737373b2b7fc7223935bd8321a8d4a97a9cbb8481368f8103a8c17e6f221" +
            "b30d426f77b7229dfd3076d51d19375acb95f95d174c7bbb2069f7c4a1e0c64740a4c732720bef9fb1f078a0434209fdeed18398d01d5da8624e7370" +
            "949b7f068b2e38c3a7632454b985c8090d7e0fb8a837dcfaa48bae4e3c4408521d7ff3d4b0845584ce1f18aca041abf5d7ccb9e0a825c72d4211bf4a" +
            "059765ac435c4177e35535990bec587ed767271ee447e1d93d3afa9bca7d9c366d800f010000d51b1099"
        ).hexToByteArray()

    val VALID: List<Valid> = listOf(
        Valid("raw block", RAW_HELLO, HELLO),
        Valid("raw then RLE block", frame(block(0, HELLO, last = false), block(1, bytes('z'.code), size = 300)), HELLO + ByteArray(300) { 'z'.code.toByte() }),
        Valid("no input", bytes(), bytes()),
        Valid("empty frame", frame(block(0, bytes())), bytes()),
        Valid("one Huffman stream", TEXT_120, text(120)),
        Valid("four Huffman streams, repeated tables, checksum", FLUSHED, text(1800)),
        Valid("direct Huffman weights", frame(huffman(4, TWO_SYMBOLS, bytes(0b10110))), bytes(0, 1, 1, 0)),
        Valid("the fewest literals for four streams", frame(huffman(6, TWO_SYMBOLS, fourStreams(2, 0), four = true)), ByteArray(6)),
        Valid("overlapping match", frame(match(1)), "aaaa".encodeToByteArray()),
        Valid("two frames", RAW_HELLO + TEXT_120, HELLO + text(120)),
        Valid("repeat offset 1 in two frames", MOVED_OFFSETS + frame(repeatOffset(1)), "ababaabcdefghiiii".encodeToByteArray()),
        Valid("repeat offset 2 in two frames", MOVED_OFFSETS + frame(repeatOffset(2)), "ababaabcdefghifgh".encodeToByteArray()),
        Valid("repeat offset 3 in two frames", MOVED_OFFSETS + frame(repeatOffset(3)), "ababaabcdefghibcd".encodeToByteArray()),
        Valid(
            "32,600 sequences",
            // The count is 0x7F00 and two more bytes. Every match has offset 1, two zero bits each, and 3 bytes.
            frame(block(0, bytes('a'.code), last = false), block(2, bytes(0, 255, 88, 0, 0x54, 0, 2, 0) + ByteArray(8_150) + bytes(1))),
            ByteArray(97_801) { 'a'.code.toByte() },
        ),
        Valid("the longest match code", frame(block(2, bytes(0x08, 'a'.code, 1, 0x54, 1, 2, 52, 5, 0, 4))), ByteArray(65_545) { 'a'.code.toByte() }),
        Valid("skippable frames around a frame", SKIPPABLE + RAW_HELLO + SKIPPABLE, HELLO),
        Valid("a block as large as the window", frame(block(1, bytes(7), size = 1024), window = 0), ByteArray(1024) { 7 }),
    )

    val REFUSED: List<Refused> = listOf(
        Refused("not zstd", bytes(1, 2, 3, 4, 5, 6), 4, "not a zstd frame"),
        Refused("truncated skippable frame", SKIPPABLE.copyOf(9), 0, "skippable frame is truncated"),
        Refused("wrong checksum", FLUSHED.copyOf().also { it[it.size - 1] = (it[it.size - 1] + 1).toByte() }, 1800, "checksum mismatch"),
        Refused("dictionary", frame(bytes(9), block(0, HELLO), descriptor = 1), 10, "dictionary 9 is not supported"),
        Refused("reserved header bit", frame(block(0, HELLO), descriptor = 8), 10, "reserved frame header bit"),
        Refused("window over 2 GiB", frame(block(0, HELLO), window = 22 shl 3), 10, "window"),
        Refused("content size over the page", TestBytes().putInt(MAGIC).put(0xE0).putLong(Long.MAX_VALUE).put(block(0, HELLO)).toByteArray(), 10, "frame declares"),
        Refused("content size over the content", TestBytes().putInt(MAGIC).put(0x20).put(11).put(block(0, HELLO)).toByteArray(), 11, "frame declares"),
        Refused("reserved block type", frame(block(3, HELLO)), 10, "reserved block type"),
        Refused("block over the window", frame(block(1, bytes(7), size = 1025), window = 0), 1025, "block of 1025 bytes"),
        Refused("block over 128 KiB", frame(block(1, bytes(7), size = 131073), window = 0x40), 131073, "block of 131073 bytes"),
        Refused("offset before the output", frame(match(2)), 4, "reaches before the frame"),
        Refused("offset into the frame before", RAW_HELLO + frame(match(2)), 14, "reaches before the frame"),
        Refused("Huffman table that does not exist", frame(block(2, bytes(0x13, 0x40, 0, 2, 0))), 1, "Huffman table that does not exist"),
        Refused("sequence table that does not exist", frame(block(2, bytes(0x08, 'a'.code, 1, 0xFC, 4))), 4, "table that does not exist"),
        Refused("Huffman table of the frame before", TEXT_120 + frame(block(2, bytes(0x13, 0x40, 0, 2, 0))), 121, "Huffman table that does not exist"),
        Refused("literal length table of the frame before", TEXT_120 + frame(block(2, bytes(0x08, 'a'.code, 1, 0xC0, 4))), 124, "table that does not exist"),
        Refused("offset table of the frame before", TEXT_120 + frame(block(2, bytes(0x08, 'a'.code, 1, 0x30, 4))), 124, "table that does not exist"),
        Refused("match length table of the frame before", TEXT_120 + frame(block(2, bytes(0x08, 'a'.code, 1, 0x0C, 4))), 124, "table that does not exist"),
        Refused("data after a block without sequences", frame(block(2, bytes(0x08, 'a'.code, 0, 0))), 1, "data after a block without sequences"),
        Refused("a weight table with a 12", "28b52ffd00387500004280020801f3083abde99e01ab00".hexToByteArray(), 4, "FSE table has more than 12 symbols"),
        Refused("a table with too many symbols", matchLengths(TOO_MANY_SYMBOLS), 4, "FSE table has more than 53 symbols"),
        Refused("a table with too many unused symbols", matchLengths(TOO_MANY_UNUSED), 4, "FSE table has more than 53 symbols"),
        Refused("Huffman literals over the block", frame(hugeLiterals()), 200_000, "literals of 200000 bytes"),
        Refused("Huffman weights without a 1", frame(huffman(4, NO_WEIGHT_ONE, bytes(0b10110))), 4, "no weight of 1"),
        Refused("too many Huffman weights", frame(huffman(4, ENDLESS_WEIGHTS, bytes(0b10110))), 4, "too many Huffman weights"),
        Refused("too few literals for four streams", frame(huffman(4, TWO_SYMBOLS, fourStreams(1, 1), four = true)), 4, "too few literals"),
        Refused("Huffman stream longer than its literals", frame(huffman(3, TWO_SYMBOLS, bytes(0b10110))), 3, "does not end where its literals do"),
        Refused("RLE bomb", frame(*Array(1000) { block(1, bytes(7), size = 131072, last = it == 999) }), 100, "overruns the page"),
        Refused("RLE literals bomb", frame(block(2, bytes(0x0D, 0, 0x20, 7, 0))), 100, "literals of 131072 bytes overrun"),
    )

    /** Frames libzstd reads although RFC 8878 rules them out. They are refused here. */
    val STRICTER: List<Refused> = listOf(
        // Three weights of 11, then 10 down to 1, and an implied 1. Section 4.2.1 allows codes of 11 bits.
        Refused("Huffman codes of 12 bits", frame(huffman(4, bytes(140, 0xBB, 0xBA, 0x98, 0x76, 0x54, 0x32, 0x10), bytes(0x55, 1))), 4, "Huffman codes of 12 bits"),
    )

    private const val MAGIC = -0x2D04AD8
}
