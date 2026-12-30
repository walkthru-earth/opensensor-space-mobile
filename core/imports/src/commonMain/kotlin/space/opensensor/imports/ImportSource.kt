package space.opensensor.imports

/**
 * One file a person chose. The browser backs it with a `File`, which is read in slices, so a large zip
 * never sits in memory as a whole. A failed read throws, and only that file is left out.
 */
interface ImportSource {
    /** Its name, or its path below the chosen folder when the platform tells it, with `/` between folders. */
    val name: String
    val size: Long

    /** Exactly [length] bytes from [offset]. */
    suspend fun read(offset: Long, length: Int): ByteArray
}
