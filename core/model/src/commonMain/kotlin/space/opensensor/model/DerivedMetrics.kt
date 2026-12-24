package space.opensensor.model

/**
 * A family's quality check, a pure function of one thing-day of rows. It returns a flag bitmask per
 * row and never changes a value, so the daily builder stores the flags beside the raw columns and a
 * rule change needs only a rebuild of the derived tier. Two checks with the same [id] give the same
 * flags for the same rows on both phones.
 */
interface RowCheck {
    /** Names the rules and their version. A new id rebuilds every day this check reads. */
    val id: String

    /**
     * Keeps the flags of the sensors of one board apart. Each key has its own column in the day file
     * and its own tier companion. It is the [id] unless a check names its own, so two checks never share
     * one by accident. One check may take the empty key, whose names carry no suffix.
     */
    val key: String get() = id

    /**
     * The flag bits that are notes. A row with only these keeps its place in every value and average,
     * and the bit says something about it. Every other bit leaves the row out of the clean values.
     */
    val notes: Int get() = 0

    /** The stored columns [flags] reads, in order. A column a template lacks reads as missing. */
    val columns: List<String>

    /**
     * The stored columns a flag of this check speaks for, those of the one sensor it reads. Only a
     * metric of such a column leaves a flagged row out. A column of any other sensor of the board keeps
     * its rows and has no flag, whatever this check finds.
     */
    val judged: Set<String>

    /**
     * One flag bitmask per row, 0 for a row no rule found anything on. A rule without its inputs does
     * not run, so 0 never says the row passed every rule. Rows come in time order. [timeMs] holds each
     * row's event time in epoch milliseconds and [values] one column per [columns] entry, `NaN` for a
     * missing value.
     */
    fun flags(timeMs: LongArray, values: List<RowValues>): IntArray
}

/**
 * One column of a thing-day by row, `NaN` for a missing value. The builder keeps the day packed, so a
 * check reads it row by row and never holds a copy of the column (#98).
 */
fun interface RowValues {
    operator fun get(row: Int): Double

    companion object {
        /** The rows of [values], which is read in place. */
        fun of(values: DoubleArray): RowValues = RowValues { values[it] }
    }
}

/** One row's value of a derived datastream from its source columns. */
fun interface RowFormula {
    /**
     * The value from the row's [primary] value, the first of `derived.from`, and its [second] value,
     * the second source column or null when there is none or the row has no value. Null when the row
     * has no value.
     */
    fun valueOf(primary: Double, second: Double?): Double?
}

/**
 * A derived [datastream] with its [label] in each language the app speaks and its [formula]. Its `derived.from` lists one or two
 * stored columns, the ones [RowFormula.valueOf] reads in order. [viewOf] is the stored column this is a
 * corrected view of, whose unit, scale and primary flag it shares, or null for a new quantity.
 */
class DerivedMetric(
    val datastream: Datastream,
    val label: LocalizedText,
    val formula: RowFormula,
    val viewOf: String? = null,
) {
    init {
        val from = requireNotNull(datastream.derived) { "derived metric ${datastream.name} has no derivation" }.from
        require(from.size <= 2) { "derived metric ${datastream.name} reads more than two columns" }
    }
}

/**
 * Which of two views of one quantity a value is. A stored column with a derived view ([DerivedMetric.viewOf])
 * is [RAW] and that view is [CORRECTED], whatever the family, so every chart and card can say which it shows.
 */
enum class Basis {
    /** The column as the board stored it. */
    RAW,

    /** The phone's per row correction of the stored column. */
    CORRECTED,
}
