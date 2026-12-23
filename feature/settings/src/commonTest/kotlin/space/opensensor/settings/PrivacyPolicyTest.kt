package space.opensensor.settings

import kotlin.test.Test
import kotlin.test.assertEquals

class PrivacyPolicyTest {
    @Test
    fun aBlankAddressShowsTheBundledTextAndNeverALink() {
        assertEquals(PrivacyPolicy.Bundled, PrivacyPolicy.of(""))
        assertEquals(PrivacyPolicy.Bundled, PrivacyPolicy.of(" "))
        assertEquals(PrivacyPolicy.Published("https://host.example/privacy"), PrivacyPolicy.of("https://host.example/privacy"))
    }

    @Test
    fun wrappedLinesJoinAndEachListItemIsAParagraph() {
        val text = "# Title\n\nA note for the repository.\n\n## One\n\nFirst line\nwraps.\n\n- **A.** Item\n  wraps.\n- B\n\n## Two\n\nLast\n"
        val sections = policySections(text)
        assertEquals(listOf("One", "Two"), sections.map { it.heading })
        assertEquals("First line wraps.\n\n• A. Item wraps.\n\n• B", sections[0].body)
        assertEquals("Last", sections[1].body)
    }
}
