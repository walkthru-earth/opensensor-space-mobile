package space.opensensor.settings

import kotlinx.serialization.json.Json
import kotlinx.serialization.json.JsonArray
import kotlinx.serialization.json.JsonObject
import kotlinx.serialization.json.JsonPrimitive
import kotlinx.serialization.json.contentOrNull
import kotlinx.serialization.json.jsonObject

/** One library of an app, with the names of its licences. */
internal data class BundledLibrary(val id: String, val name: String, val version: String?, val licences: List<String>)

/** A licence of the list, with its text when the list carries one and its address otherwise. */
internal data class LibraryLicence(val key: String, val name: String, val spdxId: String?, val url: String?, val text: String?)

/**
 * The libraries an app ships, read from the list the AboutLibraries Gradle plugin generates from the
 * app's resolved runtime dependencies (build-logic LibraryNotices.kt). Android reads its variant's
 * `R.raw.aboutlibraries`, iOS `files/aboutlibraries.json` of `:ios:shared`. The build fails when a
 * library has no licence, so every entry here names at least one.
 */
internal class LibraryList(val libraries: List<BundledLibrary>, val licences: List<LibraryLicence>) {
    /** True when the list names [id], a library id (`group:artifact`) or a group. */
    fun has(id: String): Boolean = libraries.any { it.id == id || it.id.substringBeforeLast(':') == id }

    companion object {
        private val json = Json { ignoreUnknownKeys = true }

        /** Parses the generated JSON. Libraries are sorted by name, licences by name too. */
        fun parse(text: String): LibraryList {
            val root = json.parseToJsonElement(text).jsonObject
            val licenceObjects = (root["licenses"] as? JsonObject).orEmpty()
            val licences = licenceObjects.map { (key, value) ->
                val o = value.jsonObject
                LibraryLicence(
                    key = key,
                    name = o.string("name") ?: key,
                    spdxId = o.string("spdxId"),
                    url = o.string("url"),
                    text = o.string("content")?.takeIf { it.isNotBlank() },
                )
            }
            val names = licences.associate { it.key to it.name }
            val libraries = (root["libraries"] as? JsonArray).orEmpty().map { element ->
                val o = element.jsonObject
                val id = o.string("uniqueId").orEmpty()
                BundledLibrary(
                    id = id,
                    name = o.string("name")?.takeIf { it.isNotBlank() } ?: id,
                    version = o.string("artifactVersion"),
                    licences = (o["licenses"] as? JsonArray).orEmpty().mapNotNull { (it as? JsonPrimitive)?.contentOrNull }.map { names[it] ?: it },
                )
            }
            return LibraryList(
                libraries.sortedWith(compareBy(String.CASE_INSENSITIVE_ORDER, BundledLibrary::name).thenBy(BundledLibrary::id)),
                licences.sortedBy(LibraryLicence::name),
            )
        }

        private fun JsonObject.string(key: String): String? = (this[key] as? JsonPrimitive)?.contentOrNull
    }
}

/** One line per library: name, version, the id when it differs from the name, and the licences. */
internal fun LibraryList.summary(): String = libraries.joinToString("\n") { lib ->
    buildString {
        append(lib.name)
        lib.version?.let { append(' ').append(it) }
        if (lib.id != lib.name) append(" (").append(lib.id).append(')')
        append(", ").append(lib.licences.joinToString(" and "))
    }
}

/** The text of [licence], or its name and address when the list carries no text. */
internal fun LibraryLicence.document(): String = text ?: listOfNotNull(name, url).joinToString("\n")

/**
 * `files/notices/libraries/index.txt`, the own notices of the MIT and BSD libraries, whose
 * copyright lines name the project. Each line is the library id or group, the version the texts come
 * from, then the files. `checkLibraryNotices` keeps it in step with the generated lists.
 */
internal data class LibraryNotice(val id: String, val version: String, val files: List<String>)

internal fun parseNoticeIndex(text: String): List<LibraryNotice> = text.lineSequence()
    .map(String::trim)
    .filter { it.isNotEmpty() && !it.startsWith("#") }
    .map { it.split(Regex("\\s+")) }
    .filter { it.size >= 3 }
    .map { LibraryNotice(it[0], it[1], it.drop(2)) }
    .toList()
