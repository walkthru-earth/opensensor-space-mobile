package space.opensensor

import platform.Foundation.NSUserDefaults
import kotlin.test.AfterTest
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The Language row reads the choice iOS keeps in the app's own defaults domain. */
class AppLanguageIosTest {
    private val defaults = NSUserDefaults.standardUserDefaults
    private val domain = "space.opensensor.tests.language"

    @AfterTest
    fun tearDown() = defaults.removePersistentDomainForName(domain)

    @Test
    fun noEntryIsAutomaticAndAnEntryIsTheChoice() {
        defaults.removePersistentDomainForName(domain)
        assertNull(appLanguageChoice(defaults, domain))
        defaults.setPersistentDomain(mapOf<Any?, Any?>("AppleLanguages" to listOf("ar-EG", "en")), domain)
        assertEquals("ar-EG", appLanguageChoice(defaults, domain))
        assertNull(appLanguageChoice(defaults, null))
    }
}
