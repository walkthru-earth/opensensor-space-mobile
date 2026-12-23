package space.opensensor.tools.pins

import kotlin.test.Test
import kotlin.test.assertEquals
import kotlin.test.assertTrue

/**
 * Ties the hosts in `docs/privacy-policy.md` to the code. The policy must name exactly [REQUESTED], and
 * every host written in shipped code must be one of them or stand in a list below that says why the app
 * does not request it. A new host fails until someone puts it in one place or the other.
 */
class PolicyHostsTest {
    private val host = Regex("""https?://([A-Za-z0-9{}.-]+)""")

    private fun hosts(text: String): Set<String> = host.findAll(text.replace("\\\\.", ".")).map { it.groupValues[1].trimEnd('.') }.filter { '.' in it }.toSet()

    private val basemaps = Repo.files("ui/map/src/commonMain/composeResources/files/basemap") { it.extension == "json" }.map { it.readText() }

    @Test
    fun thePolicyNamesEveryRequestedHostAndNoOther() {
        val section = Repo.text("docs/privacy-policy.md").substringAfter("\n## Internet requests\n").substringBefore("\nYour sensor makes its own requests")
        val named = Regex("""\b[a-z0-9-]+(?:\.[a-z0-9-]+)+\b""").findAll(section).map { it.value }.toSet()
        assertEquals(REQUESTED, named)
    }

    /** The places that hold the addresses the app downloads from. */
    @Test
    fun theDownloadAddressesUseOnlyRequestedHosts() {
        assertEquals(2, basemaps.size)
        val feed = Repo.text("core/publicfeed/src/commonMain/kotlin/space/opensensor/publicfeed/OpenAqAggregatesFeed.kt").lines().single { "DEFAULT_ROOT: String" in it }
        val template = Repo.text("core/history/src/commonMain/kotlin/space/opensensor/data/history/TemplateLink.kt").substringAfter("FIRMWARE_TEMPLATE = Regex(")
        val found = listOf(basemaps.flatMap(::hosts).toSet(), hosts(feed), hosts(template))
        assertTrue(found.none { it.isEmpty() }, "an address moved, point this test at it. $found")
        assertEquals(REQUESTED, found.flatten().toSet())
    }

    @Test
    fun everyHostInShippedCodeIsAccountedFor() {
        val sources = SOURCE_ROOTS.flatMap { root -> Repo.files(root) { it.extension in setOf("kt", "swift") && SHIPPED.containsMatchIn(it.path) } }
        assertTrue(sources.size > 300, "only ${sources.size} source files found")
        val code = sources.map { file -> file.readLines().filterNot { COMMENT.containsMatchIn(it) }.joinToString("\n") }
        val unknown = (code + basemaps).flatMap(::hosts).toSet() - REQUESTED - OPENED_IN_BROWSER - NAMES_ONLY
        assertEquals(emptySet(), unknown.filterNot { h -> SENSOR_UPLOADS_TO.any(h::endsWith) || h.endsWith(".invalid") }.toSet())
    }

    private companion object {
        /** Hosts the app itself requests, all under Show public sensors. */
        val REQUESTED = setOf("data.source.coop", "protomaps.github.io", "raw.githubusercontent.com")

        /** Links that open in the browser when tapped. */
        val OPENED_IN_BROWSER = setOf("docs.openaq.org", "doi.org", "github.com", "www.who.int")

        /** Identifiers written into metadata, never fetched. */
        val NAMES_ONLY = setOf(
            "creativecommons.org",
            "proj.org",
            "schemas.portolan-sdi.org",
            "stac-extensions.github.io",
            "vocab.nerc.ac.uk",
            "walkthru-earth.github.io",
        )

        /** Endings of the storage hosts offered for the sensor's own upload. The phone never contacts them. */
        val SENSOR_UPLOADS_TO = listOf(
            ".amazonaws.com",
            ".backblazeb2.com",
            ".blob.core.windows.net",
            ".digitaloceanspaces.com",
            ".example.org",
            ".r2.cloudflarestorage.com",
            ".wasabisys.com",
            ".your-objectstorage.com",
        )

        val SOURCE_ROOTS = listOf("app/src/main", "core", "family", "feature", "ios", "ui")
        val SHIPPED = Regex("""/src/(main|[a-zA-Z]+Main)/|/ios/App/""")
        val COMMENT = Regex("""^\s*(\*|//|/\*)""")
    }
}
