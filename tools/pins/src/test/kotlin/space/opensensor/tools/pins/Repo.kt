package space.opensensor.tools.pins

import java.io.File

/** The repository checkout, which the Gradle test task passes as `opensensor.repoDir`. */
internal object Repo {
    private val root: File = File(checkNotNull(System.getProperty("opensensor.repoDir")) { "opensensor.repoDir is not set" })

    fun file(path: String): File = File(root, path)

    fun text(path: String): String = file(path).readText()

    /** The files under [path] that [match], build output left out. */
    fun files(path: String, match: (File) -> Boolean): List<File> =
        File(root, path).walk().onEnter { it.name != "build" }.filter { it.isFile && match(it) }.toList()

    /** The value of `name = "..."` in the `[versions]` table of `gradle/libs.versions.toml`. */
    fun catalogVersion(name: String): String {
        val versions = text("gradle/libs.versions.toml").substringAfter("[versions]").substringBefore("\n[")
        val match = Regex("""(?m)^$name\s*=\s*"([^"]+)"""").find(versions)
        return checkNotNull(match) { "no $name in the [versions] table" }.groupValues[1]
    }
}
