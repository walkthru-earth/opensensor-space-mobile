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
 * `files/notices/libraries/index.txt`, the own notices of the libraries whose binaries need more
 * than the generic licence text. Each line is the library id or group, the version the texts come
 * from, an optional `from=` list of the folders in the library's own archive the files were copied
 * from, then the files. `checkLibraryNotices` keeps it in step with the generated lists and with
 * those archives.
 */
internal data class LibraryNotice(val id: String, val version: String, val files: List<String>)

internal fun parseNoticeIndex(text: String): List<LibraryNotice> = text.lineSequence()
    .map(String::trim)
    .filter { it.isNotEmpty() && !it.startsWith("#") }
    .map { line -> line.split(Regex("\\s+")).filterNot { it.startsWith("from=") } }
    .filter { it.size >= 3 }
    .map { LibraryNotice(it[0], it[1], it.drop(2)) }
    .toList()

/**
 * A notice file as plain text. An `.html` notice, such as the Rust standard library notices MapLibre
 * Native ships, loses its markup: block ends become blank lines, the `head` and the tags go, and
 * the character references are decoded. Other files are returned as they are.
 */
internal fun noticeAsText(path: String, text: String): String {
    if (!path.endsWith(".html", ignoreCase = true)) return text
    val plain = text.replace(Regex("<head>[\\s\\S]*?</head>", RegexOption.IGNORE_CASE), "")
        .replace(Regex("</(p|h[1-6]|li|pre|summary|details|div|ul|table|tr)>|<br\\s*/?>", RegexOption.IGNORE_CASE), "\n\n")
        .replace(Regex("<[^>]*>"), "")
    val body = decodeNumericReferences(plain)
        .replace("&lt;", "<").replace("&gt;", ">").replace("&quot;", "\"").replace("&apos;", "'").replace("&nbsp;", " ").replace("&amp;", "&")
    return body.lines().joinToString("\n") { if (it.isBlank()) "" else it.trimEnd() }
        .replace(Regex("\n{3,}"), "\n\n")
        .trim()
}

/**
 * `&#34;` and `&#x22;` as the characters they stand for, in one pass. A regex replace with a function
 * starts a new matcher for every match, and on Android each one copies the whole text. The Rust notices
 * are 1.5 MB with 5,438 references, so the sheet took 20 seconds to open.
 */
private fun decodeNumericReferences(text: String): String = buildString(text.length) {
    var from = 0
    while (true) {
        val start = text.indexOf("&#", from)
        if (start < 0) break
        val end = text.indexOf(';', start)
        if (end < 0) break
        val digits = text.substring(start + 2, minOf(end, start + 2 + MAX_REFERENCE_DIGITS))
        val code = if (digits.startsWith('x', ignoreCase = true)) digits.drop(1).toIntOrNull(16) else digits.toIntOrNull()
        val char = code?.takeIf { it in 1..0xFFFF && end - start - 2 <= MAX_REFERENCE_DIGITS }?.toChar()
        append(text, from, start)
        if (char != null) append(char) else append("&#")
        from = if (char != null) end + 1 else start + 2
    }
    append(text, from, text.length)
}

/** The longest number read as a reference, leading zeros included. */
private const val MAX_REFERENCE_DIGITS = 8
