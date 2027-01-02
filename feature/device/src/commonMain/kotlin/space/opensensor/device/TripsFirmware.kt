package space.opensensor.device

/**
 * Whether the board waits for the day that a store names (`ObjectTooEarly`, "Files that come too early" in the firmware contract), as
 * the store takes the files of a moving sensor only a day later. An older one loses no file, but the description of its
 * sensor falls behind. INFO names the image of the board and no release, so these are the first images that know it, all in release
 * v0.3.0 (docs/shared/next-release.md of walkthru-earth/opensensor-space-firmware). One that is not here counts as older.
 */
internal object TripsFirmware {
    private val FIRST = mapOf("cores3" to (6 to 51), "waveshare" to (2 to 45), "crowpanel" to (0 to 21), "epaper397" to (0 to 21))
    private val FORM = Regex("idf-([a-z0-9]+)-parquet-v([0-9]{1,6})\\.([0-9]{1,6})(?:\\.[0-9]+)*")

    fun waits(fw: String?): Boolean {
        val (board, major, minor) = fw?.let(FORM::matchEntire)?.destructured ?: return false
        val first = FIRST[board] ?: return false
        return compareValuesBy(major.toInt() to minor.toInt(), first, { it.first }, { it.second }) >= 0
    }
}
