package space.opensensor.files

import space.opensensor.data.history.parquet.ColumnValues
import space.opensensor.model.BitField

/** Something a status column has set, as the file's board template declares it. */
sealed interface SetBit {
    /** The [declared] field. [value] is what it holds when it is longer than one bit, else null. */
    data class Named(val declared: BitField, val value: String?) : SetBit {
        /** The template's own words, the description before the machine name. */
        val label: String get() = declared.description?.ifBlank { null } ?: declared.name.orEmpty()
    }

    /** A set bit no named field covers, by its position from 0. */
    data class Undeclared(val bit: Int) : SetBit
}

/**
 * What is set in [raw], the declared [fields] first in template order, then the bits none of them covers.
 * A field at 0 is not set, and one that holds its missing value (`nodata`) says nothing. A field with
 * neither a name nor a description names nothing, so its bits count as undeclared.
 */
internal fun setBits(raw: Long, fields: List<BitField>): List<SetBit> {
    var rest = raw
    val named = ArrayList<SetBit>()
    for (field in fields) {
        if (field.name.isNullOrBlank() && field.description.isNullOrBlank()) continue
        rest = rest and field.mask.inv()
        val value = field.valueIn(raw)
        val held = field.classIn(raw)
        if (value == 0L || held?.nodata == true) continue
        named += SetBit.Named(field, if (field.length == 1) null else held?.title ?: held?.name ?: value.toString())
    }
    return named + (0 until Long.SIZE_BITS).filter { rest ushr it and 1L != 0L }.map(SetBit::Undeclared)
}

/** The bits this field takes in the whole value. */
private val BitField.mask: Long get() = (if (length == Long.SIZE_BITS) -1L else (1L shl length) - 1) shl offset

/** The status bits of row [i], or null when the row has no value. A 32 bit value is not sign extended, so bit 31 stays one bit. */
internal fun ColumnValues.bitsAt(i: Int): Long? = asLong(i)?.let { if (this is ColumnValues.Int32) it and 0xFFFF_FFFFL else it }

/**
 * A status value in the Developer rows, the short template names such as `fan-error, bit 9`. A value
 * with nothing to name keeps its number.
 */
internal fun formatBits(raw: Long, fields: List<BitField>): String = setBits(raw, fields).joinToString(", ") { bit ->
    when (bit) {
        is SetBit.Named -> listOfNotNull(bit.declared.name?.ifBlank { null } ?: bit.label, bit.value).joinToString(" ")
        is SetBit.Undeclared -> "bit ${bit.bit}"
    }
}.ifEmpty { raw.toString() }

/** The template order of a declared field in [fields], then the undeclared bits from the lowest up. */
internal fun SetBit.position(fields: List<BitField>): Int = when (this) {
    is SetBit.Named -> fields.indexOf(declared)
    is SetBit.Undeclared -> fields.size + bit
}
