package space.opensensor.family.air

import java.io.File
import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertNotEquals

/**
 * Pins #316. The production project edges of a module equal an allow list, per source set. A new
 * direct edge fails, and so does every transitive edge it would bring, since a module reaches others
 * only through its direct ones. Each check reads the module's `build.gradle.kts`, drops comments and
 * test source sets (`commonTest`, `jvmTestImplementation` and the like), and names each remaining
 * `project(...)` edge by its source set. An edge outside any named source set is `unknown` and fails.
 */
class CoreModuleEdgesTest {
    private val core = File(requireNotNull(System.getProperty("opensensor.coreDir")) { "opensensor.coreDir not set" })

    @Test
    fun `history main edges are the allow list`() {
        assertEquals(HISTORY_MAIN_EDGES, mainEdges(script("history")), ":core:history main edges")
    }

    @Test
    fun `database main edges are the allow list`() {
        assertEquals(DATABASE_MAIN_EDGES, mainEdges(script("database")), ":core:database main edges")
    }

    @Test
    fun `a named path, a transitive feed edge and a top level configuration fail the history check`() {
        val history = script("history")
        val anchor = """api(project(":core:archive"))"""
        check(anchor in history) { "anchor line moved in core/history/build.gradle.kts" }
        listOf(
            """api(project(path = ":core:sync"))""",
            // :core:publicfeed exposes :core:net, so this one edge brings HTTP into History.
            """api(project(":core:publicfeed"))""",
            """implementation(project(":core:net"))""",
        ).forEach { added ->
            val mutated = history.replace(anchor, "$anchor\n$added")
            assertNotEquals(HISTORY_MAIN_EDGES, mainEdges(mutated), "guard missed $added")
        }
        val topLevel = "$history\ndependencies {\n    \"commonMainImplementation\"(project(\":core:sync\"))\n}\n"
        assertNotEquals(HISTORY_MAIN_EDGES, mainEdges(topLevel), "guard missed a top level configuration")
        val iosOnly = history.replace(anchor, "$anchor\n}\niosMain.dependencies {\nimplementation(project(\":core:net\"))")
        assertNotEquals(HISTORY_MAIN_EDGES, mainEdges(iosOnly), "guard missed an iosMain edge")
    }

    @Test
    fun `edges are named by source set and test edges are dropped`() {
        val script = """
            kotlin {
                sourceSets {
                    commonMain.dependencies {
                        api(project(":core:a")) // api(project(":core:c"))
                        api(project(path = ":core:e"))
                        /* api(project(":core:f")) */
                    }
                    iosMain.dependencies { implementation(project( ":core:g" )) }
                    commonTest {
                        dependencies { implementation(project(":core:b")) }
                    }
                    getByName("androidHostTest").dependencies {
                        implementation(project(":core:d"))
                    }
                }
            }
            dependencies {
                "jvmTestImplementation"(testFixtures(project(":core:h")))
                "jvmMainImplementation"(project(":core:i"))
                add("kspAndroid", project(":core:j"))
            }
        """.trimIndent()
        val expected = mapOf(
            "commonMain" to setOf(":core:a", ":core:e"),
            "iosMain" to setOf(":core:g"),
            "jvmMain" to setOf(":core:i"),
            UNKNOWN to setOf(":core:j"),
        )
        assertEquals(expected, mainEdges(script))
    }

    private fun script(module: String): String = File(core, "$module/build.gradle.kts").readText()

    /** The `project(...)` paths by source set, outside comments and outside test source sets. */
    private fun mainEdges(script: String): Map<String, Set<String>> {
        val text = script.replace(BLOCK_COMMENT, "").lines().joinToString("\n") { it.substringBefore("//") }
        val starts = PROJECT.findAll(text).associate { it.range.first to it.groupValues[1] }
        val edges = mutableMapOf<String, MutableSet<String>>()
        val headers = ArrayDeque<String>()
        var statementStart = 0
        for ((i, c) in text.withIndex()) {
            starts[i]?.let { path ->
                val line = text.substring(statementStart, text.indexOf('\n', i).let { if (it < 0) text.length else it })
                val set = headers.firstNotNullOfOrNull { SOURCE_SET.find(it)?.groupValues?.get(1) }
                    ?: CONFIGURATION.find(line)?.groupValues?.get(1)
                    ?: UNKNOWN
                if (!set.endsWith("Test")) edges.getOrPut(set) { mutableSetOf() } += path
            }
            when (c) {
                '{' -> {
                    headers.addFirst(text.substring(statementStart, i))
                    statementStart = i + 1
                }
                '}' -> {
                    headers.removeFirstOrNull()
                    statementStart = i + 1
                }
                '\n' -> statementStart = i + 1
            }
        }
        return edges
    }

    private companion object {
        /** `:core:history` production edges. A change here is a change to the module graph in docs/architecture.md. */
        val HISTORY_MAIN_EDGES = mapOf(
            "commonMain" to setOf(":core:archive", ":core:model", ":core:parquet", ":core:protocol"),
        )

        /** `:core:database` production edges. A change here is a change to the module graph in docs/architecture.md. */
        val DATABASE_MAIN_EDGES = mapOf(
            "commonMain" to setOf(":core:archive", ":core:history", ":core:sync"),
        )

        const val UNKNOWN = "unknown"
        val BLOCK_COMMENT = Regex("""/\*[\s\S]*?\*/""")
        val PROJECT = Regex("""\bproject\(\s*(?:path\s*=\s*)?"([^"]+)"""")
        val SOURCE_SET = Regex("""\b([a-z][A-Za-z0-9]*(?:Main|Test))\b""")
        val CONFIGURATION = Regex("""\b([a-z][A-Za-z0-9]*?(?:Main|Test))(?:Api|Implementation|CompileOnly|RuntimeOnly)\b""")
    }
}
