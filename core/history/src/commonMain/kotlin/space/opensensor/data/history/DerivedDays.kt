package space.opensensor.data.history

/**
 * The record of one derived UTC thing-day, the plain form of the Room `derived_day` row. [sourceSignature]
 * is the [DeriveSignature] of the sources it was built from, with `:no-daily-file` appended when the
 * tiers were saved but the daily file was not, so the next pass retries it. [dailyFile] is the day
 * file relative to the derived root, null until one was committed.
 *
 * A day whose recording is missing on the phone holds the names it [waitsFor] in place of the
 * signature. No signature reads like that, so such a day is never taken for a current one.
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
    /** The missing recordings this day was built from, empty for an ordinary day. */
    val waitsFor: Set<String>
        get() = if (sourceSignature.startsWith(WAITS)) sourceSignature.removePrefix(WAITS).split('\n').toSet() else emptySet()

    /** This day, kept as it is until [names] and those it already waits for are back. */
    fun waitingFor(names: Collection<String>): DerivedDayRecord = copy(sourceSignature = WAITS + (waitsFor + names).sorted().joinToString("\n"))

    private companion object {
        const val WAITS = "waits-for:"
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

    /** Removes the tiers and the record of one day. */
    suspend fun delete(thing: String, epochDay: Long)
}
