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

    @Test
    fun aDetailNobodySetIsLeftOut() {
        val text = "## Publisher\n\n- Date [date].\n- Publisher Acme.\n\n## Contact\n\nWrite to\n[privacy contact\nemail].\n\n## End\n\nLast\n"
        val sections = policySections(text)
        assertEquals(listOf("Publisher", "End"), sections.map { it.heading })
        assertEquals("• Publisher Acme.", sections[0].body)
    }

    /** The note before the sections has links and speaks of placeholders. The app never shows it. */
    @Test
    fun aPolicyIsADraftWhileASectionHasAPlaceholder() {
        val note = "# Policy\n\nSee [the other policy](other.md). Set the [date].\n\n"
        assertEquals(true, isDraft("$note## Publisher\n\n- Effective date [date].\n- Publisher Acme.\n"))
        assertEquals(false, isDraft("$note## Publisher\n\n- Effective date 1 March 2027.\n- Publisher Acme.\n"))
    }
}
