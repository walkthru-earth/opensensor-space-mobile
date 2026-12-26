package space.opensensor.data.history

/**
 * The record of one derived UTC thing-day, the plain form of the Room `derived_day` row. [sourceSignature]
 * is the [DeriveSignature] of the sources it was built from, with `:no-daily-file` appended when the
 * tiers were saved but the daily file was not, so the next pass retries it. [dailyFile] is the day
 * file relative to the derived root, null until one was committed.
 *
 * A day built from a recording that is now missing on the phone [isKept]. Its names in [waitsFor] stand in
 * place of the signature. No signature reads like that, so such a day is never taken for a current one.
 *
 * A day over the [DayLimits] keeps `:too-large` after its signature. It has no daily file, and no tiers either when it
 * has too many rows. It is not tried again until its sources change ([isTooLarge]).
 */
data class DerivedDayRecord(
    val thing: String,
    val epochDay: Long,
    val sourceSignature: String,
    val sourceFiles: Int,
    val rows: Int,
    val builtAtEpochMs: Long,
    val dailyFile: String? = null,
) {
    /** Built from a recording that is missing on the phone, so what it holds may be the last copy. */
    val isKept: Boolean get() = sourceSignature.startsWith(KEPT)

    /** The missing recordings the sensor may still have. Empty for an ordinary day, and once the sensor has none of them. */
    val waitsFor: Set<String>
        get() = if (isKept) sourceSignature.removePrefix(KEPT).split('\n').filterTo(HashSet()) { it.isNotEmpty() } else emptySet()

    /** Its files are more than one day may hold, so the daily export leaves it out, and History shows its raw files at most. */
    val isTooLarge: Boolean get() = sourceSignature.endsWith(TOO_LARGE)

    /** This day, kept and waiting for exactly [names]. */
    fun keptFor(names: Set<String>): DerivedDayRecord = copy(sourceSignature = KEPT + names.sorted().joinToString("\n"))

    companion object {
        private const val KEPT = "kept:"

        /** The end of the signature of a day over the limits. `MetricBucketDao.observeTooLargeDays` counts by it. */
        const val TOO_LARGE = ":too-large"

        /** What a day over the limits records in place of its [signature]. */
        internal fun tooLarge(signature: String): String = signature + TOO_LARGE
    }
}

/**
 * Where [HistoryDeriver] keeps each day's tiers and record. Both phones adapt the Room `metric_bucket`
 * and `derived_day` tables through `RoomDerivedDays` in `:core:database`. Both tables are caches of
 * the archive, so dropping them and deriving again gives the same rows.
 */
interface DerivedDays {
    /** Every thing with at least one derived day. */
    suspend fun things(): List<String>

    suspend fun forThing(thing: String): List<DerivedDayRecord>

    suspend fun get(thing: String, epochDay: Long): DerivedDayRecord?

    /** Replaces the tiers of [day] with [buckets], then writes its record. */
    suspend fun replace(day: DerivedDayRecord, buckets: List<Bucket>)

    /** Writes the records of [days] in one transaction and leaves their tiers as they are. */
    suspend fun putRecords(days: List<DerivedDayRecord>)

    /** Writes the signature of [marked] while the day still has that of [day]. A pass that rebuilt it meanwhile wins. */
    suspend fun replaceSignature(day: DerivedDayRecord, marked: DerivedDayRecord)

    /** Removes the tiers and the record of one day. */
    suspend fun delete(thing: String, epochDay: Long)
}
