package space.opensensor.usb

import space.opensensor.archive.ArchiveLayout

/**
 * Every line this app can write to a serial console. The type is closed and no caller passes text,
 * so nothing here can erase the archive, reset the board, change a setting or read a secret. All
 * four commands only read. `parquet time` and `parquet flush` change the board and are left out.
 */
internal sealed class SerialCommand(private val text: String) {
    /** The Thing, the schema and the counters, one line. */
    data object Status : SerialCommand("parquet status")

    /** The dictionary and template digests, then one line per column. */
    data object Schema : SerialCommand("parquet schema")

    /** Every finished Parquet file, then `PARQUET LIST END`. */
    data object ListFiles : SerialCommand("parquet list")

    /** One finished file as hex lines. [name] must pass [isReadable]. */
    class Get(val name: String) : SerialCommand("parquet get $name") {
        init {
            require(isReadable(name)) { "refusing unsafe name" }
        }
    }

    fun encode(): ByteArray = (text + "\n").encodeToByteArray()

    companion object {
        /**
         * Words no file name may hold, wherever they stand. The board handles a line with one of the
         * first three as a command that carries a secret (`carries_secret` in the firmware), and the
         * other two are commands that print one.
         */
        private val RESERVED = listOf("config-hex", "erase-archive", "factory-reset", "owner-pin", "wifi-profile")

        /**
         * Whether [name] can go into a [Get]. An archive name has no space and no control character, so
         * it can neither end the line nor add a second word.
         */
        fun isReadable(name: String): Boolean = ArchiveLayout.isArchiveName(name) && RESERVED.none { it in name }
    }
}
