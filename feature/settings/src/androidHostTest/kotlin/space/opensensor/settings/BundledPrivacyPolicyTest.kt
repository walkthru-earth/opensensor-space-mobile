package space.opensensor.settings

import java.io.File
import kotlin.test.Test
import kotlin.test.assertContentEquals
import kotlin.test.assertEquals
import kotlin.test.assertFalse
import kotlin.test.assertNotNull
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

    /**
     * Each policy names the publisher, and writes to the same address as Help and feedback. That of the web app has a date or
     * still `[date]`, and no other open detail. `tools/web_publish.py` alone refuses `[date]`.
     */
    @Test
    fun thePublisherAndContactAreFilledIn() {
        for (policy in listOf(source, web)) {
            val sections = policySections(policy.readText()).associate { it.heading to it.body }
            assertEquals("• Publisher walkthru.earth.", sections.getValue("Publisher").substringAfter("\n\n"))
            assertTrue(sections.getValue("Contact").endsWith("write to $SUPPORT_EMAIL."), sections["Contact"])
        }
        assertTrue("draft" in source.readLines().first(), "the policy of the phone apps is still a draft")
        val date = assertNotNull(Regex("(?m)^- Effective date (\\[date]|\\d{1,2} [A-Z][a-z]+ \\d{4})\\.$").find(web.readText()), "the policy of the web app has no line for its date")
        assertFalse(isDraft(web.readText().replace(date.value, "")), "a detail of the policy of the web app is open")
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
