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

    /** The sheet shows plain text, so no Markdown mark or link may reach it. */
    @Test
    fun everySectionReadsAsPlainText() {
        val sections = policySections(source.readText())
        assertEquals("Publisher", sections.first().heading)
        assertEquals("Contact", sections.last().heading)
        for (section in sections) {
            assertTrue(section.body.isNotBlank(), section.heading)
            assertTrue(listOf("**", "](", "`", "#").none { it in section.body }, section.heading)
        }
    }
}
