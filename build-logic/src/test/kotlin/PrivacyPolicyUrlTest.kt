import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNull

/** The form of the address a store build needs. Whether the page is live is not checked. */
class PrivacyPolicyUrlTest {
    @Test
    fun aRealHttpsAddressPasses() {
        for (url in listOf("https://opensensor.space/privacy", "https://walkthru.earth", "https://docs.walkthru.earth/a-b/privacy.html")) {
            assertNull(PrivacyPolicyUrl.problem(url), url)
        }
    }

    @Test
    fun aMissingAddressIsNamedAsNotSet() {
        for (url in listOf("", "  ")) assertEquals("opensensor.privacyPolicyUrl is not set", PrivacyPolicyUrl.problem(url))
    }

    @Test
    fun anythingButAPlainHttpsAddressFails() {
        for (url in listOf("http://opensensor.space/privacy", "https://", "https://privacy", "https://a.space/p?x=1", "https://a.space/p#x", "https://me@a.space/p", "https://a.space:8443/p", "[policy url]", "https://a.space/\"p")) {
            assertEquals("opensensor.privacyPolicyUrl is not a plain https address", PrivacyPolicyUrl.problem(url), url)
        }
    }

    @Test
    fun aPlaceholderAddressFails() {
        for (url in listOf("https://example.com/privacy", "https://policy.example.org", "https://host.example", "https://a.invalid", "https://a.test/p", "https://my.localhost", "https://192.168.1.4/p")) {
            assertEquals("opensensor.privacyPolicyUrl is a placeholder address", PrivacyPolicyUrl.problem(url), url)
        }
    }
}
