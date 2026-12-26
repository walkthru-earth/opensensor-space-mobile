import com.mikepenz.aboutlibraries.plugin.AboutLibrariesExtension
import com.mikepenz.aboutlibraries.plugin.StrictMode
import groovy.json.JsonSlurper
import org.gradle.api.DefaultTask
import org.gradle.api.GradleException
import org.gradle.api.Project
import org.gradle.api.artifacts.component.ModuleComponentIdentifier
import org.gradle.api.attributes.Attribute
import org.gradle.api.file.ConfigurableFileCollection
import org.gradle.api.file.DirectoryProperty
import org.gradle.api.file.FileCollection
import org.gradle.api.file.RegularFileProperty
import org.gradle.api.tasks.CacheableTask
import org.gradle.api.tasks.InputDirectory
import org.gradle.api.tasks.InputFiles
import org.gradle.api.tasks.OutputFile
import org.gradle.api.tasks.PathSensitive
import org.gradle.api.tasks.PathSensitivity
import org.gradle.api.tasks.TaskAction

/**
 * The licence rules for the library list the apps show under Settings, *About and help*, *Third-party
 * notices*. The AboutLibraries Gradle plugin writes the list from the resolved runtime dependencies
 * of `:app` (Android), `:ios:shared` (the iOS framework) and `:web` at build time, and its strict mode fails
 * the build for a dependency with no licence or with one outside these lists
 * (docs/build-and-release.md, "Third-party notices").
 */
object LibraryNotices {
    /** SPDX ids any runtime dependency may use. `config/aboutlibraries/licenses/` holds their texts. */
    val ALLOWED: List<String> = listOf("Apache-2.0", "MIT", "BSD-2-Clause", "BSD-3-Clause")

    /**
     * Licences allowed only for the groups that use them today. The two Google ones are not open source
     * and serve the Play services code scanner and its ML Kit parts. ISC is as permissive as MIT and
     * covers one small library that MapLibre Compose brings.
     */
    val ALLOWED_FOR: Map<String, List<String>> = mapOf(
        "ASDKL" to listOf("com.google.android.gms", "com.google.android.odml"),
        "ML Kit Terms of Service" to listOf("com.google.android.gms", "com.google.mlkit"),
        "ISC" to listOf("dev.sargunv.regional-preferences"),
    )

    /**
     * Licences whose copyright notice names the project, so the generic text is not enough and a
     * binary must carry the project's own notice. Each library under one of them needs a line in
     * `files/notices/libraries/index.txt` of `:feature:settings`.
     */
    val NEEDS_OWN_NOTICE: Set<String> = setOf("MIT", "BSD-2-Clause", "BSD-3-Clause", "ISC")

    /**
     * Groups or library ids that need an `index.txt` line whatever licence the list names, because
     * their binaries carry code under other licences: MapLibre Native FFI links MapLibre Native, its
     * Rust crates and the Rust standard library, Skiko links Skia and its third-party libraries
     * into the iOS app, and OkHttp's Android artifact ships the Public Suffix List (MPL-2.0) as an
     * asset. The list names that artifact by its root id, `com.squareup.okhttp3:okhttp`. In the web app
     * h3-js has a NOTICE file and Emscripten brings musl.
     */
    val ALWAYS_NEEDS_NOTICE: Set<String> = setOf("org.maplibre.nativeffi", "org.jetbrains.skiko", "com.squareup.okhttp3:okhttp", "h3-js", "emscripten")

    /** The folder of the per project notices, read by the apps and by [CheckLibraryNotices]. */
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
 * The archives (AAR, jar or klib) that resolve in [configuration] for the `index.txt` lines with a
 * `from=` list, so `checkLibraryNotices` can compare the shipped notices with the library's own.
 * [artifactTypes] are the `artifactType` values to ask for, `null` for the configuration's default.
 */
fun Project.noticeArchives(configuration: String, vararg artifactTypes: String?): FileCollection {
    val ids = NoticeIndex.read(rootProject.layout.projectDirectory.dir(LibraryNotices.NOTICES_DIR).asFile)
        .entries.filterValues { it.from.isNotEmpty() }.keys.toSet()
    val artifactType = Attribute.of("artifactType", String::class.java)
    // Looked up when the task's inputs are read, as AGP adds its variant configurations late.
    return files(
        artifactTypes.map { type ->
            provider {
                configurations.getByName(configuration).incoming.artifactView {
                    lenient(true)
                    componentFilter { id -> id is ModuleComponentIdentifier && (id.group in ids || "${id.group}:${id.module}" in ids) }
                    if (type != null) attributes { attribute(artifactType, type) }
                }.files
            }
        },
    )
}

/**
 * Registers `checkLibraryNotices` for the generated library lists [lists] (the tasks that write
 * them are their producers) and the library [archives] of [noticeArchives], and adds it to [gate], `verify`,
 * `verifyIos` or `verifyWeb`.
 */
fun Project.checkLibraryNotices(lists: Any, archives: FileCollection, gate: String) {
    val check = tasks.register("checkLibraryNotices", CheckLibraryNotices::class.java) {
        group = "verification"
        description = "Checks that every library of the generated third-party lists has a licence and its own notice"
        libraries.from(lists)
        this.archives.from(archives)
        notices.set(rootProject.layout.projectDirectory.dir(LibraryNotices.NOTICES_DIR))
        report.set(layout.buildDirectory.file("reports/libraryNotices/checkLibraryNotices.txt"))
    }
    addToGate(gate, check.name)
}

/**
 * Fails when a library of the generated lists has no licence, names a licence the list does not
 * define, uses one of [LibraryNotices.ALLOWED] without its text, or another licence with neither
 * its text nor its address. A library under a licence of [LibraryNotices.NEEDS_OWN_NOTICE], or in
 * [LibraryNotices.ALWAYS_NEEDS_NOTICE], also needs an `index.txt` line for its group or id, and any
 * line that matches a listed library must be at the version it resolves to, with files that exist.
 * A line with `from=` folders must ship every file the library's archives hold directly in them,
 * byte for byte, so a notice the library adds or changes fails the check. Two archives may each hold
 * their own file of one name, shipped in two folders. Every file in the folder
 * must be listed.
 */
@CacheableTask
abstract class CheckLibraryNotices : DefaultTask() {
    @get:InputFiles
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val libraries: ConfigurableFileCollection

    @get:InputDirectory
    @get:PathSensitive(PathSensitivity.RELATIVE)
    abstract val notices: DirectoryProperty

    @get:InputFiles
    @get:PathSensitive(PathSensitivity.NAME_ONLY)
    abstract val archives: ConfigurableFileCollection

    @get:OutputFile
    abstract val report: RegularFileProperty

    @TaskAction
    fun check() {
        val index = NoticeIndex.read(notices.get().asFile)
        val problems = index.problems.toMutableList()
        var count = 0
        val matched = mutableSetOf<String>()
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
            for (lib in libs) problems += checkLibrary(lib, licences, index, matched).map { "$name: $it" }
        }
        val dir = notices.get().asFile
        for (id in matched) problems += checkArchives(id, index.entries.getValue(id), dir)
        report.get().asFile.writeText(
            if (problems.isEmpty()) "$count library entries, all with a licence and their notices\n" else problems.joinToString("\n", postfix = "\n"),
        )
        if (problems.isNotEmpty()) {
            throw GradleException("Third-party notices are incomplete:\n" + problems.joinToString("\n") { "  $it" })
        }
    }

    private fun checkLibrary(lib: Map<String, Any?>, licences: Map<String, Map<String, Any?>>, index: NoticeIndex, matched: MutableSet<String>): List<String> {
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
        val group = id.substringBeforeLast(':')
        val key = listOf(id, group).firstOrNull { it in index.entries }
        val required = spdx.any { it in LibraryNotices.NEEDS_OWN_NOTICE } ||
            id in LibraryNotices.ALWAYS_NEEDS_NOTICE || group in LibraryNotices.ALWAYS_NEEDS_NOTICE
        when {
            key == null -> if (required) problems += "$id (${spdx.joinToString().ifEmpty { "no SPDX id" }}) has no line in ${LibraryNotices.NOTICES_DIR}/index.txt"
            index.entries.getValue(key).version != version -> problems += "$id is $version but its notices in index.txt are from ${index.entries.getValue(key).version}"
            else -> matched += key
        }
        return problems
    }

    /** Compares the files of [entry] with those its library's archives hold in the `from=` folders. */
    private fun checkArchives(id: String, entry: NoticeIndex.Entry, dir: java.io.File): List<String> {
        if (entry.from.isEmpty()) return emptyList()
        val problems = mutableListOf<String>()
        val shipped = entry.files.groupBy { it.substringAfterLast('/') }
        var found = 0
        for (archive in archives.files.filter { it.isFile }.sortedBy { it.name }) {
            java.util.zip.ZipFile(archive).use { zip ->
                for (zipEntry in zip.entries().asSequence().filterNot { it.isDirectory }) {
                    val folder = entry.from.firstOrNull { zipEntry.name.startsWith(it) && '/' !in zipEntry.name.removePrefix(it) } ?: continue
                    found++
                    val name = zipEntry.name.removePrefix(folder)
                    val paths = shipped[name]
                    val bytes = zip.getInputStream(zipEntry).use { it.readBytes() }
                    when {
                        paths == null -> problems += "$id: ${archive.name} has $folder$name, which index.txt does not ship"
                        paths.none { bytes.contentEquals(java.io.File(dir, it).readBytes()) } ->
                            problems += "$id: ${paths.joinToString(" or ")} differs from $folder$name of ${archive.name}"
                    }
                }
            }
        }
        if (found == 0) problems += "$id: no resolved archive holds ${entry.from.joinToString(" or ")}, so its notices cannot be compared"
        return problems
    }
}

/**
 * `index.txt` of the per project notices. Each line is
 * `<group or library id> <version> [from=<folder>,<folder>] <file>...`, with `#` comments. The files
 * are paths under the folder. The `from=` folders, each ending in `/`, are where the library's own
 * archives (AAR, jar or klib) hold the notices the files copy.
 */
internal class NoticeIndex(val entries: Map<String, Entry>, val problems: List<String>) {
    class Entry(val version: String, val files: List<String>, val from: List<String>)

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
                val tokens = line.split(Regex("\\s+"))
                val from = tokens.filter { it.startsWith("from=") }.flatMap { it.removePrefix("from=").split(',') }.filter(String::isNotEmpty)
                val parts = tokens.filterNot { it.startsWith("from=") }
                if (parts.size < 3) {
                    problems += "index.txt line needs an id, a version and a file: $line"
                    continue
                }
                from.filterNot { it.endsWith("/") }.forEach { problems += "index.txt from= folder $it must end in /" }
                val files = parts.drop(2)
                files.filterNot { java.io.File(dir, it).let { f -> f.isFile && f.length() > 0 } }
                    .forEach { problems += "index.txt lists $it, which is missing or empty" }
                listed += files
                entries[parts[0]] = Entry(parts[1], files, from)
            }
            dir.walkTopDown().filter { it.isFile }.map { it.relativeTo(dir).invariantSeparatorsPath }
                .filterNot { it in listed }
                .forEach { problems += "$it is in the notices folder but not in index.txt" }
            return NoticeIndex(entries, problems)
        }
    }
}
