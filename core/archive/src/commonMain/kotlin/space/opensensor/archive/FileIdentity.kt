package space.opensensor.archive

import space.opensensor.model.DataFileName
import space.opensensor.model.FileChecksum

/**
 * What makes a device file the same file wherever it sits, in the phone archive, on the card or in
 * the cloud (#273). The Thing that wrote it, its File Item id and the SHA-256 of its bytes, the
 * `file:checksum` of its Item. Two copies with the same identity hold the same rows, so a reader
 * keeps one and never counts the other.
 *
 * The File Item id is the one `FileItems.build` sets. A name such as `data_1300` comes back every day
 * ([DataFileName]), so its id starts with the UTC date of its Hive folder, `2026-10-24_data_1300`. A name
 * alone never tells two files apart, so everything on the phone that keys files uses the full Hive path.
 */
data class FileIdentity(val thing: String, val itemId: String, val sha256: String) {
    init {
        require(thing.isNotEmpty()) { "empty thing id" }
        require(itemId.isNotEmpty() && '/' !in itemId) { "not a File Item id" }
        require(FileChecksum.isSha256Hex(sha256)) { "not a SHA-256 hex digest" }
    }

    /** The `file:checksum` multihash of these bytes. */
    val checksum: String get() = FileChecksum.multihash(sha256)

    companion object {
        /**
         * The File Item id of the file at the Hive path [name], or null when it is not a data file in a
         * dated folder, since only the folder gives the date.
         */
        fun itemIdOf(name: String): String? {
            if (!DataFileName.isSlot(name)) return null
            val day = HivePartition.of(name) as? HivePartition.Dated ?: return null
            return "${day.isoDate}_${name.substringAfterLast('/').removeSuffix(".parquet")}"
        }

        /**
         * The identity of [name] in [thing], or null when it has no File Item id or [sha256] is no
         * SHA-256 (an older receipt holds none).
         */
        fun of(thing: String, name: String, sha256: String): FileIdentity? {
            val id = itemIdOf(name)
            if (thing.isEmpty() || id == null || !FileChecksum.isSha256Hex(sha256)) return null
            return FileIdentity(thing, id, sha256)
        }
    }
}
