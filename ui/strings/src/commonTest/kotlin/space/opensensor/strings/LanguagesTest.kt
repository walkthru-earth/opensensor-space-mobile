package space.opensensor.strings

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The one list of languages the app ships, and what a stored tag means (docs/screens.md, Languages). */
class LanguagesTest {
    @Test
    fun englishAndArabicAreShippedUnderTheirOwnNames() {
        assertEquals(listOf("en" to "English", "ar" to "العربية"), Languages.shipped.map { it.tag to it.ownName })
    }

    @Test
    fun aStoredTagIsMatchedByItsLanguage() {
        assertEquals("ar", Languages.of("ar")?.tag)
        assertEquals("ar", Languages.of("ar-EG")?.tag)
        assertEquals("en", Languages.of("en_GB")?.tag)
    }

    @Test
    fun nothingStoredOrAnUnknownLanguageIsAutomatic() {
        assertNull(Languages.of(null))
        assertNull(Languages.of(""))
        assertNull(Languages.of("fr-FR"))
        assertNull(Languages.of("arz"))
    }
}
