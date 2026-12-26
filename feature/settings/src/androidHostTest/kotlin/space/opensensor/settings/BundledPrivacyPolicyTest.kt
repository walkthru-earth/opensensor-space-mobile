package space.opensensor.settings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** While no address is configured both apps show `docs/privacy-policy.md`, from a byte copy. */
class BundledPrivacyPolicyTest {
    private val source = File("../../docs/privacy-policy.md")

    @Test
    fun theBundledPolicyIsAByteCopy() {
        assertContentEquals(source.readBytes(), File("src/commonMain/composeResources/files/privacy/privacy-policy.md").readBytes())
    }

    /** The policy names the publisher, and writes to the same address as Help and feedback. */
    @Test
    fun thePublisherAndContactAreFilledIn() {
        val sections = policySections(source.readText()).associate { it.heading to it.body }
        assertEquals("• Publisher walkthru.earth.", sections["Publisher"])
        assertTrue(sections.getValue("Contact").endsWith("write to $SUPPORT_EMAIL."), sections["Contact"])
        assertTrue("draft" in source.readLines().first(), "the policy is still a draft")
    }

    /** The sheet shows plain text, so no Markdown mark or link may reach it. */
    @Test
    fun everySectionReadsAsPlainText() {
        val sections = policySections(source.readText())
        assertTrue(listOf("Publisher", "Summary", "Readings and files", "Uploads from your sensor", "Changes", "Contact").all { h -> sections.any { it.heading == h } })
        for (section in sections) {
            assertTrue(section.body.isNotBlank(), section.heading)
            assertTrue(listOf("**", "](", "`", "#", "[", "]").none { it in section.body }, section.heading)
        }
    }
}
