package space.opensensor.units

/**
 * [text] with every decimal digit written 0 to 9. The app shows Latin digits in every language on both
 * phones, and a system date formatter writes the digits of the region, such as ٢٤ for Arabic in Egypt.
 */
fun latinDigits(text: String): String =
    if (text.none { it > '9' && it.isDigit() }) text else text.map { if (it.isDigit()) '0' + it.digitToInt() else it }.joinToString("")
