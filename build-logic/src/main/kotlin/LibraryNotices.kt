import com.mikepenz.aboutlibraries.plugin.AboutLibrariesExtension
import com.mikepenz.aboutlibraries.plugin.StrictMode
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * The licence rules for the library list both apps show under Settings, About, *Third-party
 * notices*. The AboutLibraries Gradle plugin writes the list from the resolved runtime dependencies
 * of `:app` (Android) and `:ios:shared` (the iOS framework) at build time, and its strict mode fails
 * the build for a dependency with no licence or with one outside these lists
 * (docs/build-and-release.md, "Third-party notices").
 */
object LibraryNotices {
    /** SPDX ids any runtime dependency may use. `config/aboutlibraries/licenses/` holds their texts. */
    val ALLOWED: List<String> = listOf("Apache-2.0", "MIT", "BSD-2-Clause", "BSD-3-Clause")

    /**
     * Licences that are not open source, each allowed only for the groups that use it today, the
     * Google Play services code scanner and its ML Kit parts.
     */
    val ALLOWED_FOR: Map<String, List<String>> = mapOf(
        "ASDKL" to listOf("com.google.android.gms", "com.google.android.odml"),
        "ML Kit Terms of Service" to listOf("com.google.android.gms", "com.google.mlkit"),
    )

    /**
     * Licences whose copyright notice names the project, so the generic text is not enough and a
     * binary must carry the project's own notice. Each library under one of them needs a line in
     * `files/notices/libraries/index.txt` of `:feature:settings`.
     */
    val NEEDS_OWN_NOTICE: Set<String> = setOf("MIT", "BSD-2-Clause", "BSD-3-Clause")

    /** The folder of the per project notices, read by both apps and by [CheckLibraryNotices]. */
    const val NOTICES_DIR: String = "feature/settings/src/commonMain/composeResources/files/notices/libraries"
}

/**
 * Sets up the AboutLibraries plugin of an app module with the [LibraryNotices] rules. The list is
 * built offline from the resolved dependencies (no network during a build), with the licence texts
 * and the extra entries of `config/aboutlibraries/`. Strict mode fails the list task for a library
 * with no licence or a licence outside [LibraryNotices.ALLOWED] and [LibraryNotices.ALLOWED_FOR].
 */
fun Project.configureLibraryNotices(configure: AboutLibrariesExtension.() -> Unit = {}) {
    extensions.configure(AboutLibrariesExtension::class.java) {
        offlineMode.set(true)
        collect.configPath.set(rootProject.layout.projectDirectory.dir("config/aboutlibraries"))
        library.requireLicense.set(true)
        license.strictMode.set(StrictMode.FAIL)
        license.allowedLicenses.addAll(LibraryNotices.ALLOWED)
        license.allowedLicensesMap.putAll(LibraryNotices.ALLOWED_FOR)
        configure()
    }
}

/**
 * Registers `checkLibraryNotices` for the generated library lists [lists] (the tasks that write
 * them are their producers) and adds it to the host gate (`verify`) or, with [ios], to the iOS
 * gate (`verifyIos`).
 */
fun Project.checkLibraryNotices(lists: Any, ios: Boolean) {
    val check = tasks.register("checkLibraryNotices", CheckLibraryNotices::class.java) {
        group = "verification"
        description = "Checks that every library of the generated third-party lists has a licence and its own notice"
        libraries.from(lists)
        notices.set(rootProject.layout.projectDirectory.dir(LibraryNotices.NOTICES_DIR))
        report.set(layout.buildDirectory.file("reports/libraryNotices/checkLibraryNotices.txt"))
    }
    addToGate(if (ios) Gates.IOS else Gates.HOST, check.name)
}

/**
 * Fails when a library of the generated lists has no licence, names a licence the list does not
 * define, uses one of [LibraryNotices.ALLOWED] without its text, or another licence with neither
 * its text nor its address. A library under a licence of [LibraryNotices.NEEDS_OWN_NOTICE] also
 * needs an `index.txt` line for its group or id, at the version it resolves to, whose files exist.
 * Every file in the folder must be listed.
 */
@CacheableTask
abstract class CheckLibraryNotices : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libraries: ConfigurableFileCollection

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val notices: DirectoryProperty

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val index = NoticeIndex.read(notices.get().asFile)
        val problems = index.problems.toMutableList()
        var count = 0
        for (file in libraries.files) {
            val name = file.invariantSeparatorsPath.substringAfter("/generated/aboutLibraries/")

            @Suppress("UNCHECKED_CAST")
            val json = JsonSlurper().parse(file) as Map<String, Any?>

            @Suppress("UNCHECKED_CAST")
            val libs = json["libraries"] as? List<Map<String, Any?>> ?: emptyList()

            @Suppress("UNCHECKED_CAST")
            val licences = json["licenses"] as? Map<String, Map<String, Any?>> ?: emptyMap()
            if (libs.isEmpty()) problems += "$name has no libraries"
            count += libs.size
            for (lib in libs) problems += checkLibrary(lib, licences, index).map { "$name: $it" }
        }
        report.get().asFile.writeText(
            if (problems.isEmpty()) "$count library entries, all with a licence and their notices\n" else problems.joinToString("\n", postfix = "\n"),
        )
        if (problems.isNotEmpty()) {
            throw GradleException("Third-party notices are incomplete:\n" + problems.joinToString("\n") { "  $it" })
        }
    }

    private fun checkLibrary(lib: Map<String, Any?>, licences: Map<String, Map<String, Any?>>, index: NoticeIndex): List<String> {
        val problems = mutableListOf<String>()
        val id = lib["uniqueId"] as? String ?: "?"
        val version = lib["artifactVersion"] as? String

        @Suppress("UNCHECKED_CAST")
        val keys = lib["licenses"] as? List<String> ?: emptyList()
        if (keys.isEmpty()) problems += "$id has no licence"
        for (key in keys) {
            val licence = licences[key]
            when {
                licence == null -> problems += "$id names licence $key, which the list does not define"
                licence["spdxId"] in LibraryNotices.ALLOWED && (licence["content"] as? String).isNullOrBlank() ->
                    problems += "$id uses ${licence["spdxId"]} without its text, see config/aboutlibraries/licenses/"
                (licence["url"] as? String).isNullOrBlank() && (licence["content"] as? String).isNullOrBlank() ->
                    problems += "$id uses ${licence["name"]} with neither its text nor its address"
            }
        }
        val spdx = keys.mapNotNull { licences[it]?.get("spdxId") as? String }
        if (spdx.any { it in LibraryNotices.NEEDS_OWN_NOTICE }) {
            val entry = index.entries[id] ?: index.entries[id.substringBeforeLast(':')]
            when {
                entry == null -> problems += "$id (${spdx.joinToString()}) has no line in ${LibraryNotices.NOTICES_DIR}/index.txt"
                entry.version != version -> problems += "$id is $version but its notices in index.txt are from ${entry.version}"
            }
        }
        return problems
    }
}

/**
 * `index.txt` of the per project notices. Each line is `<group or library id> <version> <file>...`,
 * with `#` comments. The files are paths under the folder.
 */
internal class NoticeIndex(val entries: Map<String, Entry>, val problems: List<String>) {
    class Entry(val version: String, val files: List<String>)

    companion object {
        fun read(dir: java.io.File): NoticeIndex {
            val problems = mutableListOf<String>()
            val entries = mutableMapOf<String, Entry>()
            val file = java.io.File(dir, "index.txt")
            if (!file.isFile) return NoticeIndex(emptyMap(), listOf("${file.path} is missing"))
            val listed = mutableSetOf("index.txt")
            for (raw in file.readLines()) {
                val line = raw.trim()
                if (line.isEmpty() || line.startsWith("#")) continue
                val parts = line.split(Regex("\\s+"))
                if (parts.size < 3) {
                    problems += "index.txt line needs an id, a version and a file: $line"
                    continue
                }
                val files = parts.drop(2)
                files.filterNot { java.io.File(dir, it).let { f -> f.isFile && f.length() > 0 } }
                    .forEach { problems += "index.txt lists $it, which is missing or empty" }
                listed += files
                entries[parts[0]] = Entry(parts[1], files)
            }
            dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }
                .filterNot { it in listed }
                .forEach { problems += "$it is in the notices folder but not in index.txt" }
            return NoticeIndex(entries, problems)
        }
    }
}
