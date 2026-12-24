package space.opensensor.units

import kotlin.test.Test
import kotlin.test.assertEquals

class LatinDigitsTest {
    @Test
    fun everyDigitIsLatinAndWordsStay() {
        assertEquals("24 ديسمبر 09:05", latinDigits("٢٤ ديسمبر ٠٩:٠٥"))
        assertEquals("0123456789", latinDigits("۰۱۲۳۴۵۶۷۸۹"))
        assertEquals("Thu 24 Dec", latinDigits("Thu 24 Dec"))
        assertEquals("m³ s⁻¹", latinDigits("m³ s⁻¹"))
        assertEquals("", latinDigits(""))
    }
}
