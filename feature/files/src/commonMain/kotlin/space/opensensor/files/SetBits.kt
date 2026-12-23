package space.opensensor.files

import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.model.BitField
import kotlin.math.floor

/** What a status column says, as the file's board template declares it. */
sealed interface SetBit {
    /** The [declared] field. [value] is what it holds when it is longer than one bit, else null. */
    data class Named(val declared: BitField, val value: String?) : SetBit {
        val label: String get() = declared.label
    }

    /** The [declared] field held only its missing value (`nodata`). */
    data class Missing(val declared: BitField) : SetBit

    /** A set bit no named field covers, by its position from 0. */
    data class Undeclared(val bit: Int) : SetBit
}

/**
 * What [raw] says, the declared [fields] first in template order, then the set bits none of them covers. A
 * flag of one bit at 0 is not set. A longer field at 0 shows the class the template gives 0, such as an
 * empty battery, and is not set when it gives none. A field at its `nodata` value is [SetBit.Missing]. A
 * field with neither a name nor a description names nothing, so its bits count as undeclared.
 */
internal fun setBits(raw: Long, fields: List<BitField>): List<SetBit> {
    var rest = raw
    val named = ArrayList<SetBit>()
    for (field in fields) {
        if (field.name.isNullOrBlank() && field.description.isNullOrBlank()) continue
        rest = rest and field.mask.inv()
        val value = field.valueIn(raw)
        val held = field.classIn(raw)
        when {
            held?.nodata == true -> named += SetBit.Missing(field)
            value == 0L && (field.length == 1 || held == null) -> Unit
            else -> named += SetBit.Named(field, if (field.length == 1) null else held?.title ?: held?.name ?: value.toString())
        }
    }
    return named + (0 until Long.SIZE_BITS).filter { rest ushr it and 1L != 0L }.map(SetBit::Undeclared)
}

/** The template's own words for a field, the description before the machine name. */
internal val BitField.label: String get() = description?.ifBlank { null } ?: name.orEmpty()

/** The bits this field takes in the whole value. */
private val BitField.mask: Long get() = (if (length == Long.SIZE_BITS) -1L else (1L shl length) - 1) shl offset

/**
 * What a column says over its distinct values [held]. A field is [SetBit.Missing] only when none of them
 * gives it a value, so one row with a value settles it.
 */
internal fun setBitsOver(held: Set<Long>, fields: List<BitField>): List<SetBit> {
    val all = held.flatMapTo(LinkedHashSet()) { setBits(it, fields) }
    return all.filter { bit -> bit !is SetBit.Missing || held.all { bit.declared.classIn(it)?.nodata == true } }.sortedBy { it.position(fields) }
}

/**
 * The status bits of row [i], or null when the row has no value to read bits from. A 32 bit value is not
 * sign extended, so bit 31 stays one bit. A floating point value is never cut to an integer. Only a whole
 * number from 0 up to the largest its type holds exactly is read as bits.
 */
internal fun ColumnValues.bitsAt(i: Int): Long? = when (this) {
    is ColumnValues.Int32 -> asLong(i)?.and(0xFFFF_FFFFL)
    is ColumnValues.Int64 -> asLong(i)
    is ColumnValues.Float32 -> asDouble(i)?.let { wholeBits(it, FLOAT_EXACT_MAX) }
    is ColumnValues.Float64 -> asDouble(i)?.let { wholeBits(it, DOUBLE_EXACT_MAX) }
    is ColumnValues.Binary -> null
}

private const val FLOAT_EXACT_MAX = 1L shl 24
private const val DOUBLE_EXACT_MAX = 1L shl 53

private fun wholeBits(value: Double, max: Long): Long? =
    if (value >= 0.0 && value <= max.toDouble() && value == floor(value)) value.toLong() else null

/**
 * A status value in the Developer rows, the short template names such as `fan-error, bit 9`. Null for a
 * value with nothing to name, which keeps its number.
 */
internal fun formatBits(raw: Long, fields: List<BitField>): String? = setBits(raw, fields).joinToString(", ") { bit ->
    when (bit) {
        is SetBit.Named -> listOfNotNull(bit.declared.name?.ifBlank { null } ?: bit.label, bit.value).joinToString(" ")
        is SetBit.Missing -> "${bit.declared.name?.ifBlank { null } ?: bit.declared.label} $NO_VALUE"
        is SetBit.Undeclared -> "bit ${bit.bit}"
    }
}.ifEmpty { null }

/** The template order of a declared field in [fields], then the undeclared bits from the lowest up. */
internal fun SetBit.position(fields: List<BitField>): Int = when (this) {
    is SetBit.Named -> fields.indexOf(declared)
    is SetBit.Missing -> fields.indexOf(declared)
    is SetBit.Undeclared -> fields.size + bit
}
