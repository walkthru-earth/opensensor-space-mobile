package space.opensensor.imports

/** Why a zip is refused as a whole. */
internal class ZipRefused(val reason: NotAddedReason) : Exception("zip refused, $reason")

/**
 * Reads the zip that `StoredZipWriter` of `:core:archive` writes, and any other zip of stored entries,
 * through an [ImportSource]. Only the directory at the end is held in memory. The numbers in it are
 * not trusted. Every range must lie in the file, no two entries may share a byte, and an entry's
 * own header must agree with the directory. A compressed or encrypted entry refuses the whole zip, since
 * one sentence about the zip helps more than one line per file.
 */
internal class StoredZip private constructor(private val source: ImportSource, val entries: List<Entry>) {
    class Entry(
        val path: String,
        val size: Long,
        val crc32: Long,
        internal val rawName: ByteArray,
        internal val offset: Long,
        /** Where the next entry or the directory starts, so the data must end at or before it. */
        internal val limit: Long,
    )

    /** The bytes of [entry], with the CRC-32 not yet checked. */
    suspend fun read(entry: Entry): ByteArray {
        val fixed = source.exactly(entry.offset, LOCAL)
        if (fixed.u32(0) != LOCAL_SIG || fixed.u16(8) != 0 || fixed.u16(26) != entry.rawName.size) damaged()
        val extraSize = fixed.u16(28)
        val start = entry.offset + LOCAL + entry.rawName.size + extraSize
        if (start + entry.size > entry.limit) damaged()
        val names = source.exactly(entry.offset + LOCAL, entry.rawName.size + extraSize)
        if (!names.copyOf(entry.rawName.size).contentEquals(entry.rawName)) damaged()
        val flags = fixed.u16(6)
        if (flags and FLAG_ENCRYPTED != 0) damaged()
        // With a data descriptor these numbers follow the bytes and may be zero here.
        if (flags and FLAG_DESCRIPTOR == 0) {
            val wide = Zip64Field(names, entry.rawName.size, extraSize)
            val plain = fixed.u32(22).let { if (it == U32_MAX) wide.next() else it }
            val stored = fixed.u32(18).let { if (it == U32_MAX) wide.next() else it }
            if (fixed.u32(14) != entry.crc32 || plain != entry.size || stored != entry.size) damaged()
        }
        return source.exactly(start, entry.size.toInt())
    }

    private class Raw(val name: ByteArray, val size: Long, val crc32: Long, val offset: Long)

    companion object {
        /** Almost three years of files of one sensor, whose day has 96 slots. */
        const val MAX_ENTRIES = 100_000
        private const val MAX_DIRECTORY = 32L * 1024 * 1024

        private const val LOCAL_SIG = 0x04034b50L
        private const val CENTRAL_SIG = 0x02014b50L
        private const val END_SIG = 0x06054b50L
        private const val END64_SIG = 0x06064b50L
        private const val LOCATOR_SIG = 0x07064b50L
        private const val LOCAL = 30
        private const val CENTRAL = 46
        private const val END = 22
        private const val END64 = 56
        private const val LOCATOR = 20
        private const val FLAG_ENCRYPTED = 1
        private const val FLAG_DESCRIPTOR = 8
        private const val U16_MAX = 0xFFFF
        private const val U32_MAX = 0xFFFFFFFFL

        /** Whether [head], the first bytes of a file, start a zip. An empty zip starts with its end record. */
        fun isZip(head: ByteArray): Boolean = head.size >= 4 && (head.u32(0) == LOCAL_SIG || head.u32(0) == END_SIG)

        /** Throws [ZipRefused], or what [source] throws. */
        suspend fun open(source: ImportSource, pauses: Pauses = Pauses()): StoredZip {
            val directory = directory(source)
            val bytes = source.exactly(directory.start, directory.size.toInt())
            val raw = ArrayList<Raw>(directory.count)
            var at = 0
            repeat(directory.count) {
                pauses.before(Pauses.ENTRY)
                if (at + CENTRAL > bytes.size || bytes.u32(at) != CENTRAL_SIG) damaged()
                val nameAt = at + CENTRAL
                val extraAt = nameAt + bytes.u16(at + 28)
                val end = extraAt + bytes.u16(at + 30) + bytes.u16(at + 32)
                if (end > bytes.size) damaged()
                val stored = bytes.u32(at + 20)
                val plain = bytes.u32(at + 24)
                val offset = bytes.u32(at + 42)
                // The zip64 field holds only the numbers that did not fit, in this order.
                val wide = Zip64Field(bytes, extraAt, bytes.u16(at + 30))
                val size = if (plain == U32_MAX) wide.next() else plain
                val storedSize = if (stored == U32_MAX) wide.next() else stored
                val start = if (offset == U32_MAX) wide.next() else offset
                if (bytes.u16(at + 8) and FLAG_ENCRYPTED != 0 || bytes.u16(at + 10) != 0) throw ZipRefused(NotAddedReason.ZIP_COMPRESSED)
                if (size != storedSize || size < 0 || start < 0) damaged()
                raw += Raw(bytes.copyOfRange(nameAt, extraAt), size, bytes.u32(at + 16), start)
                at = end
            }
            // A count that is too low would leave files out without a word.
            if (at != bytes.size) damaged()
            return StoredZip(source, placed(raw, directory.start))
        }

        /** The entries in file order, each with the byte it must end before. */
        private fun placed(raw: List<Raw>, directoryStart: Long): List<Entry> {
            val sorted = raw.sortedBy { it.offset }
            return sorted.mapIndexed { i, e ->
                val limit = sorted.getOrNull(i + 1)?.offset ?: directoryStart
                // Compared without adding the size, which could overflow.
                if (e.offset > limit || e.size > limit - e.offset - LOCAL - e.name.size) damaged()
                Entry(e.name.decodeToString(), e.size, e.crc32, e.name, e.offset, limit)
            }
        }

        private class Directory(val start: Long, val size: Long, val count: Int)

        private suspend fun directory(source: ImportSource): Directory {
            if (source.size < END) damaged()
            val tailSize = minOf(source.size, (END + U16_MAX + LOCATOR).toLong()).toInt()
            val tailAt = source.size - tailSize
            val tail = source.exactly(tailAt, tailSize)
            // The end record is the one whose comment ends with the file. A comment may hold the signature too.
            val end = (tailSize - END downTo 0).firstOrNull { tail.u32(it) == END_SIG && it + END + tail.u16(it + 20) == tailSize } ?: damaged()
            val narrow = Triple(tail.u32(end + 16), tail.u32(end + 12), tail.u16(end + 10).toLong())
            var endAt = tailAt + end
            val located = end >= LOCATOR && tail.u32(end - LOCATOR) == LOCATOR_SIG
            // A zip of exactly 65535 entries has that count without a zip64 record, so the count alone proves nothing.
            val needsWide = narrow.first == U32_MAX || narrow.second == U32_MAX
            val (start, size, count) = if (needsWide || (located && narrow.third == U16_MAX.toLong())) {
                if (!located) damaged()
                endAt = tail.i64(end - LOCATOR + 8)
                if (endAt < 0 || endAt > source.size - END64) damaged()
                val wide = source.exactly(endAt, END64)
                if (wide.u32(0) != END64_SIG) damaged()
                Triple(wide.i64(48), wide.i64(40), wide.i64(32))
            } else {
                narrow
            }
            if (start < 0 || size < 0 || count < 0 || start > endAt || size > endAt - start || count > size / CENTRAL) damaged()
            if (count > MAX_ENTRIES || size > MAX_DIRECTORY) throw ZipRefused(NotAddedReason.ZIP_TOO_LARGE)
            return Directory(start, size, count.toInt())
        }

        private fun damaged(): Nothing = throw ZipRefused(NotAddedReason.ZIP_DAMAGED)
    }

    /** The numbers of the zip64 extra field in [bytes], read one after another. */
    private class Zip64Field(private val bytes: ByteArray, start: Int, length: Int) {
        private var at = 0
        private var end = 0

        init {
            var i = start
            while (i + 4 <= start + length) {
                val size = bytes.u16(i + 2)
                if (bytes.u16(i) == 1 && i + 4 + size <= start + length) {
                    at = i + 4
                    end = at + size
                    break
                }
                i += 4 + size
            }
        }

        fun next(): Long {
            if (at + 8 > end) throw ZipRefused(NotAddedReason.ZIP_DAMAGED)
            return bytes.i64(at).also { at += 8 }
        }
    }
}

/** The platform handed out fewer bytes than asked for, so the file changed since it was chosen. */
internal class ShortReadException : Exception("the chosen file changed")

internal suspend fun ImportSource.exactly(offset: Long, length: Int): ByteArray =
    read(offset, length).also { if (it.size != length) throw ShortReadException() }

private fun ByteArray.u16(at: Int): Int = (this[at].toInt() and 0xFF) or ((this[at + 1].toInt() and 0xFF) shl 8)
private fun ByteArray.u32(at: Int): Long = u16(at).toLong() or (u16(at + 2).toLong() shl 16)
private fun ByteArray.i64(at: Int): Long = u32(at) or (u32(at + 4) shl 32)
