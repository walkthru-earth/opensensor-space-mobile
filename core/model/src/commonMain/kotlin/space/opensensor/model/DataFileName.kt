package space.opensensor.model

/**
 * The name of a data file, as the stac-opensensor PROFILE.md, "File names", and firmware decision 0007
 * describe it. Every module reads a name through this one place.
 *
 * `data_HHMM.parquet` is the UTC start of a 15 minute slot. A further file of the slot is
 * `data_HHMM_02.parquet`, then `_03` and up to `_99`. The name says only when, so it comes back every
 * day and only its full Hive path names one file.
 *
 * Every function takes a Hive path or a bare file name.
 */
object DataFileName {
    /** The length of a slot, the same on every board. */
    const val SLOT_S: Long = 900L

    private const val PREFIX = "data_"
    private const val SIDECAR = ".json"
    private val SLOT = Regex("^data_(?:[01][0-9]|2[0-3])(?:00|15|30|45)(?:_(0[2-9]|[1-9][0-9]))?\\.parquet$")

    /** Whether [name] is a slot name, `data_1300.parquet` or `data_1300_02.parquet`. */
    fun isSlot(name: String): Boolean = SLOT.matches(baseOf(name))

    /**
     * Whether [name] starts as a data file but is no slot name. The app ignores such a file wherever it
     * meets it, on the card, in the cloud or in the phone archive, and never deletes or renames it.
     */
    fun isIgnored(name: String): Boolean = baseOf(name).let { it.startsWith(PREFIX) && !SLOT.matches(it) }

    /**
     * Whether [name] is the STAC item a board writes beside a data file, `data_1300.json`. It [isIgnored] too,
     * since it holds no rows, but it is a good file and no sign of a wrong name.
     */
    fun isSidecar(name: String): Boolean = baseOf(name).let { it.endsWith(SIDECAR) && SLOT.matches(it.removeSuffix(SIDECAR) + ".parquet") }

    /** The number of a further file of its slot, 2 to 99, or null for the first file and for any other name. */
    fun furtherFile(name: String): Int? = SLOT.matchEntire(baseOf(name))?.groupValues?.get(1)?.toIntOrNull()

    private fun baseOf(name: String): String = name.substringAfterLast('/')
}
