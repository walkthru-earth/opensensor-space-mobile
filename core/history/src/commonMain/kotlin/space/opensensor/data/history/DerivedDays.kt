package space.opensensor.data.history

/**
 * The record of one derived UTC thing-day, the plain form of the Room `derived_day` row. [sourceSignature]
 * is the [DeriveSignature] of the sources it was built from, with `:no-daily-file` appended when the
 * tiers were saved but the daily file was not, so the next pass retries it. [dailyFile] is the day
 * file relative to the derived root, null until one was committed.
 */
data class DerivedDayRecord(
    val thing: String,
    val epochDay: Long,
    val sourceSignature: String,
    val sourceFiles: Int,
    val rows: Int,
    val builtAtEpochMs: Long,
    val dailyFile: String? = null,
)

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

    /** Removes the tiers and the record of one day. */
    suspend fun delete(thing: String, epochDay: Long)
}
