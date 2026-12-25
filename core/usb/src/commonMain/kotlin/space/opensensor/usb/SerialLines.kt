package space.opensensor.usb

/**
 * Cuts a serial byte stream into lines, wherever its chunks end. A line longer than [maxBytes] is
 * dropped up to its newline, so a stream without one never grows the buffer. The caller owns the
 * bytes of a chunk again once [next] returned null.
 */
internal class SerialLines(private val maxBytes: Int) {
    private val line = ByteArray(maxBytes)
    private var length = 0
    private var tooLong = false
    private var chunk = ByteArray(0)
    private var at = 0

    /** Adds the next [bytes]. Call it only after [next] returned null. */
    fun offer(bytes: ByteArray) {
        check(at == chunk.size) { "the previous chunk is not read yet" }
        chunk = bytes
        at = 0
    }

    /** The next whole line without its line end, or null when the chunk is used up. */
    fun next(): String? {
        while (at < chunk.size) {
            val byte = chunk[at++]
            if (byte != NEWLINE) {
                if (length < maxBytes) line[length++] = byte else tooLong = true
                continue
            }
            val dropped = tooLong
            var end = length
            length = 0
            tooLong = false
            if (dropped) continue
            if (end > 0 && line[end - 1] == RETURN) end--
            return line.decodeToString(0, end)
        }
        return null
    }

    /** Forgets everything buffered, before a new command. */
    fun reset() {
        length = 0
        tooLong = false
        chunk = ByteArray(0)
        at = 0
    }

    private companion object {
        const val NEWLINE = '\n'.code.toByte()
        const val RETURN = '\r'.code.toByte()
    }
}
