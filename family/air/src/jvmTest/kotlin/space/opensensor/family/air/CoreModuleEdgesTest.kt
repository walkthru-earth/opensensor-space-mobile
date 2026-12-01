package space.opensensor.family.air

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Pins #316. History's production code never reaches the link stack or HTTP, and the Room module
 * exposes no History type. Each check reads a module's `build.gradle.kts`, drops comments and the
 * test source set blocks (`commonTest`, `androidHostTest` and the like), then lists the project edges
 * that remain.
 */
class CoreModuleEdgesTest {
    private val core = File(requireNotNull(System.getProperty("opensensor.coreDir")) { "opensensor.coreDir not set" })

    @Test
    fun `history main code depends on neither sync nor net`() {
        val edges = mainEdges("history")
        assertTrue(":core:archive" in edges, "parsed no main edges of :core:history, found $edges")
        assertEquals(emptySet(), edges intersect setOf(":core:sync", ":core:net"), ":core:history main edges")
    }

    @Test
    fun `database main code does not depend on history`() {
        val edges = mainEdges("database")
        assertTrue(":core:archive" in edges, "parsed no main edges of :core:database, found $edges")
        assertEquals(emptySet(), edges intersect setOf(":core:history"), ":core:database main edges")
    }

    @Test
    fun `test blocks are dropped and main blocks are kept`() {
        val script = """
            kotlin {
                sourceSets {
                    commonMain.dependencies {
                        api(project(":core:a")) // api(project(":core:c"))
                    }
                    commonTest {
                        dependencies { implementation(project(":core:b")) }
                    }
                    getByName("androidHostTest").dependencies {
                        implementation(project(":core:d"))
                    }
                }
            }
        """.trimIndent()
        assertEquals(setOf(":core:a"), edgesOf(script))
    }

    private fun mainEdges(module: String): Set<String> = edgesOf(File(core, "$module/build.gradle.kts").readText())

    /** The `project(...)` paths outside comments and outside any block whose header names a test source set. */
    private fun edgesOf(script: String): Set<String> {
        val kept = StringBuilder()
        var skipDepth = 0
        for (raw in script.lines()) {
            val line = raw.substringBefore("//")
            val opens = line.count { it == '{' }
            val closes = line.count { it == '}' }
            if (skipDepth == 0 && opens > closes && TEST_BLOCK.containsMatchIn(line.substringBefore('{'))) {
                skipDepth = opens - closes
                continue
            }
            if (skipDepth > 0) {
                skipDepth += opens - closes
                continue
            }
            kept.appendLine(line)
        }
        return PROJECT.findAll(kept).map { it.groupValues[1] }.toSet()
    }

    private companion object {
        val TEST_BLOCK = Regex("""[A-Za-z]*Test\b""")
        val PROJECT = Regex("""project\(\s*"([^"]+)"\s*\)""")
    }
}
