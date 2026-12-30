package space.opensensor.usb

/**
 * One line of the console that answers a [SerialCommand], as `os_logger.cpp` and `os_logger_export.h`
 * of the firmware print it. Every other line is board log and parses to nothing. No reply keeps the
 * text of its line, so nothing raw can reach a log or a message.
 */
internal sealed interface SerialReply {
    data class FileEntry(val name: String, val bytes: Long) : SerialReply

    data object ListEnd : SerialReply

    data class Begin(val name: String, val bytes: Long) : SerialReply

    class Data(val offset: Long, val bytes: ByteArray) : SerialReply

    data class End(val name: String, val bytes: Long, val crc32: Long) : SerialReply

    data class Status(val thing: String, val schema: String) : SerialReply

    /** A status line that is cut before its Thing or schema. The board has still answered. */
    data object StatusCut : SerialReply

    data class SchemaBegin(val dictionarySha256: String?, val templateSha256: String?) : SerialReply

    data object SchemaEnd : SerialReply

    data class Failed(val operation: Operation, val reason: Reason) : SerialReply

    /** `PARQUET BEGIN`, the first line of the logger after a start of the board. */
    data object Restarted : SerialReply

    /** A line that starts as a reply but is cut or mixed with another. */
    data object Damaged : SerialReply

    enum class Operation { LIST, GET, COMMAND }

    /** The reasons the firmware prints. Anything else is [OTHER], and its text is not kept. */
    enum class Reason(val wire: String) {
        BUSY_LIST("busy-list"),
        INVALID_NAME("invalid-name"),
        OPEN("open"),
        INVALID_FILE("invalid-file"),
        POWER_CRITICAL("power-critical"),
        TOO_LONG_OR_BUSY("too-long-or-busy"),
        UNKNOWN_COMMAND("unknown-command"),
        OTHER(""),
    }

    companion object {
        private const val MARK = "PARQUET "
        private const val NAME = "([^ ]{1,399})"
        private val FILE = Regex("^PARQUET FILE name=$NAME bytes=([0-9]{1,10})$")
        private val BEGIN = Regex("^PARQUET DATA BEGIN name=$NAME bytes=([0-9]{1,10})$")
        private val END = Regex("^PARQUET DATA END name=$NAME bytes=([0-9]{1,10}) crc32=([0-9a-fA-F]{8})$")
        private val ERROR = Regex("^PARQUET ERROR operation=(list|get|command) (?:reason=([a-z-]+))?")
        private val UUID = Regex("[0-9a-f]{8}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{4}-[0-9a-f]{12}")
        private val SCHEMA_NAME = Regex("[0-9A-Za-z._-]{1,64}")
        private val SHA256 = Regex("[0-9a-f]{64}")

        /**
         * The replies in [line], in order. Two tasks can print at once and the board can drop the end of
         * a line, so a reply may follow other text or another reply. A reply that must run to the end
         * of its line and does not is [Damaged].
         */
        fun parse(line: String): List<SerialReply> {
            var start = line.indexOf(MARK)
            if (start < 0) return emptyList()
            val replies = ArrayList<SerialReply>(1)
            while (start >= 0) {
                val next = line.indexOf(MARK, start + MARK.length)
                parseOne(line.substring(start, if (next < 0) line.length else next), last = next < 0)?.let(replies::add)
                start = next
            }
            return replies
        }

        private fun parseOne(text: String, last: Boolean): SerialReply? = when {
            text.startsWith("PARQUET DATA offset=") -> if (last) data(text) else Damaged
            text.startsWith("PARQUET DATA BEGIN ") ->
                whole(last, BEGIN, text) { Begin(it[1], it[2].toLong()) }
            text.startsWith("PARQUET DATA END ") ->
                whole(last, END, text) { End(it[1], it[2].toLong(), it[3].toLong(16)) }
            text.startsWith("PARQUET FILE ") ->
                whole(last, FILE, text) { FileEntry(it[1], it[2].toLong()) }
            // `println` writes the newline on its own, so another line can follow these two directly.
            text.startsWith("PARQUET LIST END") -> ListEnd
            text.startsWith("PARQUET SCHEMA END") -> SchemaEnd
            text.startsWith("PARQUET SCHEMA BEGIN ") ->
                SchemaBegin(field(text, "sha256")?.takeIf(SHA256::matches), field(text, "desc")?.takeIf(SHA256::matches))
            text.startsWith("PARQUET STATUS ") -> status(text)
            text.startsWith("PARQUET BEGIN ") -> Restarted
            text.startsWith("PARQUET ERROR ") -> error(text)
            text.startsWith("PARQUET DATA ") -> Damaged
            else -> null
        }

        private inline fun whole(last: Boolean, form: Regex, text: String, reply: (List<String>) -> SerialReply): SerialReply {
            val match = if (last) form.matchEntire(text) else null
            return if (match == null) Damaged else reply(match.groupValues)
        }

        private fun status(text: String): SerialReply {
            val thing = field(text, "thing")?.takeIf(UUID::matches) ?: return StatusCut
            val schema = field(text, "schema")?.takeIf(SCHEMA_NAME::matches) ?: return StatusCut
            return Status(thing, schema)
        }

        private fun error(text: String): SerialReply? {
            val match = ERROR.find(text) ?: return null
            val operation = when (match.groupValues[1]) {
                "list" -> Operation.LIST
                "get" -> Operation.GET
                else -> Operation.COMMAND
            }
            val word = match.groupValues[2]
            return Failed(operation, Reason.entries.firstOrNull { it != Reason.OTHER && it.wire == word } ?: Reason.OTHER)
        }

        /** The first ` key=value` of [text], only when a space follows it, so a cut value is never read. */
        private fun field(text: String, key: String): String? {
            val start = text.indexOf(" $key=").takeIf { it >= 0 }?.plus(key.length + 2) ?: return null
            val end = text.indexOf(' ', start)
            return if (end < 0) null else text.substring(start, end)
        }

        /** `PARQUET DATA offset=<decimal> hex=<hex>`, read by hand since a file has thousands of them. */
        private fun data(text: String): SerialReply {
            val offsetStart = "PARQUET DATA offset=".length
            val offsetEnd = text.indexOf(HEX_KEY, offsetStart)
            if (offsetEnd !in offsetStart + 1..offsetStart + 10) return Damaged
            var offset = 0L
            for (i in offsetStart until offsetEnd) {
                val digit = text[i] - '0'
                if (digit !in 0..9) return Damaged
                offset = offset * 10 + digit
            }
            val hexStart = offsetEnd + HEX_KEY.length
            val digits = text.length - hexStart
            if (digits == 0 || digits % 2 != 0) return Damaged
            val bytes = ByteArray(digits / 2)
            for (i in bytes.indices) {
                val high = nibble(text[hexStart + 2 * i])
                val low = nibble(text[hexStart + 2 * i + 1])
                if (high < 0 || low < 0) return Damaged
                bytes[i] = ((high shl 4) or low).toByte()
            }
            return Data(offset, bytes)
        }

        private const val HEX_KEY = " hex="

        private fun nibble(c: Char): Int = when (c) {
            in '0'..'9' -> c - '0'
            in 'a'..'f' -> c - 'a' + 10
            in 'A'..'F' -> c - 'A' + 10
            else -> -1
        }
    }
}
