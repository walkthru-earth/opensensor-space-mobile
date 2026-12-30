package space.opensensor.map

import kotlin.test.Test
import kotlin.test.assertEquals

class CountryNameWebTest {
    @Test
    fun aCountryIsNamedInTheLanguageOfTheScreen() {
        assertEquals("Ghana", countryName("GH", "en-US"))
        assertEquals("غانا", countryName("GH", "ar"))
    }

    @Test
    fun aCodeOrALanguageTheBrowserDoesNotKnowShowsTheCode() {
        assertEquals("not a code", countryName("not a code", "en"))
        assertEquals("GH", countryName("GH", "not a language"))
        assertEquals("", countryName("", "en"))
    }
}
