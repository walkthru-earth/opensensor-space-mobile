package space.opensensor.settings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/** While no address is configured the apps show `docs/privacy-policy.md`, and the web app `docs/privacy-policy-web.md`, from byte copies. */
class BundledPrivacyPolicyTest {
    private val source = File("../../docs/privacy-policy.md")
    private val web = File("../../docs/privacy-policy-web.md")

    @Test
    fun theBundledPolicyIsAByteCopy() {
        assertContentEquals(source.readBytes(), File("src/commonMain/composeResources/files/privacy/privacy-policy.md").readBytes())
        assertContentEquals(web.readBytes(), File("src/wasmJsMain/composeResources/files/privacy/privacy-policy-web.md").readBytes())
    }

    @Test
    fun everySectionReadsAsPlainText() {
        assertPlain(source, listOf("Publisher", "Summary", "Readings and files", "Uploads from your sensor", "Changes", "Contact"))
        assertPlain(web, listOf("Publisher", "Summary", "Files you open", "Keeping and deleting files", "What else stays in your browser", "Location", "Internet requests", "Contact"))
    }

    /** Each policy names the publisher, and writes to the same address as Help and feedback. */
    @Test
    fun thePublisherAndContactAreFilledIn() {
        val publishers = mapOf(source to "• Publisher walkthru.earth.", web to "• Publisher walkthru.earth.")
        for ((policy, publisher) in publishers) {
            val sections = policySections(policy.readText()).associate { it.heading to it.body }
            assertEquals(publisher, sections["Publisher"])
            assertTrue(sections.getValue("Contact").endsWith("write to $SUPPORT_EMAIL."), sections["Contact"])
        }
        assertTrue("draft" in source.readLines().first(), "the policy of the phone apps is still a draft")
        assertTrue(isDraft(web.readText()), "the policy of the web app has no date yet, and tools/web_publish.py refuses it")
    }

    /** The sheet shows plain text, so no Markdown mark or link may reach it. */
    private fun assertPlain(policy: File, headings: List<String>) {
        val sections = policySections(policy.readText())
        assertTrue(headings.all { h -> sections.any { it.heading == h } }, "$policy has ${sections.map { it.heading }}")
        for (section in sections) {
            assertTrue(section.body.isNotBlank(), section.heading)
            assertTrue(listOf("**", "](", "`", "#", "[", "]").none { it in section.body }, section.heading)
        }
    }
}
